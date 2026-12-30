#!/usr/bin/env python3
"""Hoshino PC companion: a foreground, owner-paired synthetic surface, not OS access."""
import argparse
import contextlib
import hashlib
import hmac
import ipaddress
import math
import re
import secrets
import socket
import ssl
import subprocess
import sys
import tempfile
import threading
import time
from collections import deque
from http.server import HTTPServer
from pathlib import Path
from socketserver import ThreadingMixIn
from urllib.parse import urlencode

from surface import DemoSurface, dirty_rectangle
from surface_http import BODY_LIMIT, Handler, Problem, no_duplicates, no_special_number

ALLOWED_NETS = tuple(map(ipaddress.ip_network, (
    '127.0.0.0/8', '10.0.0.0/8', '172.16.0.0/12', '192.168.0.0/16', '100.64.0.0/10')))
SECRET = re.compile(r'[A-Za-z0-9_-]{43}\Z', re.ASCII)
PAIR_SECONDS, LEASE_SECONDS = 120, 600


def private_ip(text):
    ip = ipaddress.IPv4Address(text)
    if str(ip) != text or not any(ip in net for net in ALLOWED_NETS):
        raise ValueError('use one literal loopback, private LAN, or existing private tailnet IPv4 address')
    return text


def tls_context(host):
    """Generate one fresh leaf locally. Remove the temporary private key before accepting."""
    with tempfile.TemporaryDirectory(prefix='hoshino-pc-tls-') as directory:
        crt, key = Path(directory)/'cert.pem', Path(directory)/'key.pem'
        subprocess.run([
            'openssl', 'req', '-x509', '-newkey', 'ec', '-pkeyopt', 'ec_paramgen_curve:P-256',
            '-nodes', '-sha256', '-days', '1', '-subj', '/CN=Hoshino local demo',
            '-addext', f'subjectAltName=IP:{host}', '-addext', 'basicConstraints=critical,CA:FALSE',
            '-addext', 'keyUsage=critical,digitalSignature', '-addext', 'extendedKeyUsage=serverAuth',
            '-out', str(crt), '-keyout', str(key)
        ], check=True, stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
           timeout=15)
        certificate = crt.read_text('ascii')
        pin = hashlib.sha256(ssl.PEM_cert_to_DER_cert(certificate)).hexdigest()
        context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        context.minimum_version = ssl.TLSVersion.TLSv1_2
        context.options |= ssl.OP_NO_COMPRESSION | ssl.OP_NO_TICKET
        context.load_cert_chain(crt, key)
        context.set_alpn_protocols(['http/1.1'])
    return context, pin


def secret_digest(value):
    return hashlib.sha256(value.encode('ascii')).digest()


def exact_secret(value):
    return type(value) is str and SECRET.fullmatch(value) is not None


class Session:
    def __init__(self, code, allow_input, clock, notify):
        self._lock = threading.Lock()
        self._now, self._notify = clock, notify
        self._code = secret_digest(code)
        self._code_deadline = clock() + PAIR_SECONDS
        self._token = None
        self._lease_deadline = 0.0
        self._misses = deque(maxlen=6)
        self._last_frame = self._last_tap = float('-inf')
        self._allow_input = allow_input
        # No frame is rendered until a paired viewer actually asks for it.
        self._surface = None
        self._revision = 0
        self._previous = None
        self._stopped = False

    def _expire(self, now):
        if self._code is not None and now >= self._code_deadline:
            self._code = None
            self._notify('Pairing window expired. Restart locally to pair.')
        if self._token is not None and now >= self._lease_deadline:
            self._token = self._surface = self._previous = None
            self._notify('Lease expired; sharing stopped. Restart locally to pair.')

    def tick(self):
        with self._lock:
            self._expire(self._now())

    def pair(self, code):
        with self._lock:
            now = self._now()
            self._expire(now)
            if self._stopped or self._code is None:
                raise Problem(401)
            while self._misses and now-self._misses[0] >= 10:
                self._misses.popleft()
            if len(self._misses) >= self._misses.maxlen:
                raise Problem(429)
            if not exact_secret(code) or not hmac.compare_digest(self._code, secret_digest(code)):
                self._misses.append(now)
                raise Problem(401)
            token = secrets.token_urlsafe(32)
            self._code, self._token = None, secret_digest(token)
            self._lease_deadline = now + LEASE_SECONDS
            self._notify('One viewer paired; manual taps ' +
                         ('enabled.' if self._allow_input else 'disabled.'))
            return {'token': token, 'canInput': self._allow_input}

    def _authorized(self, token):
        now = self._now()
        self._expire(now)
        if (self._stopped or self._token is None or not exact_secret(token) or
                not hmac.compare_digest(self._token, secret_digest(token))):
            raise Problem(401)
        return now

    def check(self, token):
        with self._lock:
            self._authorized(token)

    def _canvas(self):
        if self._surface is None:
            self._surface = DemoSurface()
        return self._surface

    def frame(self, token):
        with self._lock:
            now = self._authorized(token)
            if now-self._last_frame < .25:
                raise Problem(429)
            self._last_frame = now
            return self._canvas().frame(self._allow_input)

    def frame_v2(self, token, since):
        with self._lock:
            now = self._authorized(token)
            if now-self._last_frame < .12:
                raise Problem(429)
            self._last_frame = now
            revision = str(self._revision)
            metadata = {'X-Frame-Id': revision}
            if since == self._revision:
                return 304, b'', metadata
            cv = self._canvas()
            full = cv.frame(self._allow_input)
            if since is not None and since == self._revision-1 and self._previous is not None:
                after = cv.render(self._allow_input)
                previous, current = self._previous.data, after.data
                rect = dirty_rectangle(previous, current)
                if rect is not None:
                    patch = after.png(rect)
                    if len(patch)+110 < len(full):
                        return 200, patch, {**metadata, 'X-Frame-Mode': 'patch',
                                            'X-Frame-Base': str(since),
                                            'X-Frame-Rect': ','.join(map(str, rect))}
            return 200, full, {**metadata, 'X-Frame-Mode': 'full'}

    def tap(self, token, payload):
        with self._lock:
            now = self._authorized(token)
            if not self._allow_input:
                raise Problem(403)
            if set(payload) != {'op','x','y'} or payload['op'] != 'tap':
                raise Problem(400)
            x, y = payload['x'], payload['y']
            if not all(type(n) in (int, float) and 0 <= n <= 1 and math.isfinite(n) for n in (x,y)):
                raise Problem(400)
            if now-self._last_tap < .125:
                raise Problem(429)
            self._last_tap = now
            cv = self._canvas()
            self._previous = cv.render(self._allow_input)
            cv.tap(x, y)
            self._revision += 1

    def revoke(self, token):
        with self._lock:
            self._authorized(token)
            self._token = self._surface = self._previous = None
            self._notify('Viewer disconnected; sharing stopped. Restart locally to pair.')

    def stop(self):
        with self._lock:
            self._stopped = True
            self._token = self._surface = self._code = self._previous = None


class Server(ThreadingMixIn, HTTPServer):
    daemon_threads = True
    request_queue_size = 8
    allow_reuse_address = False

    def __init__(self, addr, tls, session):
        # Avoid reverse DNS/hostname resolution from HTTPServer.server_bind.
        self.ssl_context, self.session = tls, session
        self._slots = threading.BoundedSemaphore(8)
        self._connections = set()
        self._socket_lock = threading.Lock()
        super().__init__(addr, Handler)
        host, port = self.server_address
        self.host_headers = {f'{host}:{port}'}
        if port == 443:
            self.host_headers.add(host)

    def server_bind(self):
        self.socket.bind(self.server_address)
        self.server_address = self.socket.getsockname()
        self.server_name, self.server_port = self.server_address

    def verify_request(self, request, address):
        try:
            peer = ipaddress.IPv4Address(private_ip(address[0]))
        except ValueError:
            return False
        # A public source is never expected, even if a router forwards to a private bind.
        return not ipaddress.IPv4Address(self.server_address[0]).is_loopback or peer.is_loopback

    def handle_error(self, *_):
        pass  # TLS disconnect and parse failures are expected; no request logging.

    def process_request(self, request, address):
        if not self._slots.acquire(blocking=False):
            self.shutdown_request(request)
            return
        try:
            super().process_request(request, address)
        except BaseException:
            self._slots.release()
            raise

    def process_request_thread(self, request, address):
        wrapped = None
        deadline = None
        try:
            request.settimeout(4)
            wrapped = self.ssl_context.wrap_socket(request, server_side=True, do_handshake_on_connect=False)
            with self._socket_lock:
                self._connections.add(wrapped)
            # An incomplete request cannot reserve a worker indefinitely, even if bytes trickle in.
            deadline = threading.Timer(6, self._drop, (wrapped,))
            deadline.daemon = True
            deadline.start()
            wrapped.do_handshake()
            self.finish_request(wrapped, address)
        except (OSError, ValueError):
            pass
        finally:
            if deadline is not None:
                deadline.cancel()
            if wrapped is not None:
                with self._socket_lock:
                    self._connections.discard(wrapped)
                self.shutdown_request(wrapped)
            else:
                self.shutdown_request(request)
            self._slots.release()

    @staticmethod
    def _drop(sock):
        with contextlib.suppress(OSError):
            sock.shutdown(socket.SHUT_RDWR)

    def service_actions(self):
        self.session.tick()

    def server_close(self):
        self.session.stop()
        with self._socket_lock:
            for sock in tuple(self._connections):
                self._drop(sock)
        super().server_close()


@contextlib.contextmanager
def open_demo(*, host='127.0.0.1', port=0, share_demo=False, allow_manual_tap=False,
              clock=time.monotonic, notify=lambda _: None):
    """Explicitly start a single local lease. A test may consume the owner URI in memory."""
    if share_demo is not True or type(allow_manual_tap) is not bool:
        raise ValueError('sharing must be explicitly enabled')
    private_ip(host)
    if type(port) is not int or not 0 <= port <= 65535:
        raise ValueError('invalid port')
    tls, pin = tls_context(host)
    code = secrets.token_urlsafe(32)
    session = Session(code, allow_manual_tap, clock, notify)
    with Server((host, port), tls, session) as server:
        uri = 'hoshino-pc://pair?' + urlencode({
            'v':'1','host':host,'port':server.server_port,'pin':pin,'code':code})
        yield server, uri


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--host', default='127.0.0.1', help='one local IPv4 (default: same PC only)')
    parser.add_argument('--port', type=int, default=8742, help='HTTPS port; 0 picks an available port')
    parser.add_argument('--share-demo', action='store_true', help='share only the built-in test canvas')
    parser.add_argument('--allow-manual-tap', action='store_true', help='let this phone tap the canvas')
    args = parser.parse_args(argv)
    if not args.share_demo:
        parser.error('no listener opened; --share-demo is required')
    if not sys.stdout.isatty():
        parser.error('use an interactive local terminal; do not redirect the private pairing string')
    try:
        with open_demo(host=args.host, port=args.port, share_demo=True,
                       allow_manual_tap=args.allow_manual_tap,
                       notify=lambda msg: print(msg, file=sys.stderr, flush=True)) as (server, uri):
            print('Only the demo canvas is shared. Ctrl+C immediately stops sharing.\n'
                  'Enter the following private pairing string in your own Hoshino app within 120 seconds:',
                  flush=True)
            print(uri, flush=True)
            server.serve_forever(poll_interval=.2)
    except KeyboardInterrupt:
        print('\nSharing stopped.', file=sys.stderr)
    except (OSError, ValueError, subprocess.SubprocessError):
        parser.exit(1, 'Could not start the local companion. Check the selected local address, port and OpenSSL.\n')
    return 0


if __name__ == '__main__':
    raise SystemExit(main())
