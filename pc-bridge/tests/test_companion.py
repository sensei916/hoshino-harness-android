"""stdlib integration tests against a real loopback TLS socket and synthetic pixels."""
import contextlib
import hashlib
import hmac
import http.client
import json
import os
import select
import signal
import socket
import ssl
import struct
import subprocess
import sys
import threading
import time
import unittest
import zlib
from pathlib import Path
from unittest.mock import patch
from urllib.parse import parse_qs, urlsplit

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT))
import companion
from surface import W, H

UNSET = object()


class Clock:
    def __init__(self):
        self.t = 100.
    def __call__(self):
        return self.t
    def advance(self, seconds):
        self.t += seconds


class Wire:
    def __init__(self, server, uri, clock, events):
        self.server, self.clock, self.events = server, clock, events
        parsed = urlsplit(uri)
        assert (parsed.scheme, parsed.netloc) == ('hoshino-pc','pair')
        query = parse_qs(parsed.query, strict_parsing=True)
        assert set(query) == {'v','host','port','pin','code'} and all(len(v) == 1 for v in query.values())
        self.host, self.port = query['host'][0], int(query['port'][0])
        self.pin, self.code = query['pin'][0], query['code'][0]
        assert query['v'] == ['1'] and companion.exact_secret(self.code)
        # Fetch the candidate certificate without application bytes/credentials. Trust it
        # only after checking the owner-provided pin; insist on SAN through a verified
        # connection, and check the exact leaf again on each authenticated connection.
        pem = ssl.get_server_certificate((self.host,self.port),timeout=3)
        self.ctx = self.trust(pem, self.pin)
        self.pem = pem

    @staticmethod
    def trust(pem, pin):
        der = ssl.PEM_cert_to_DER_cert(pem)
        if not hmac.compare_digest(hashlib.sha256(der).hexdigest(),pin):
            raise ValueError('untrusted leaf')
        context = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
        context.minimum_version = ssl.TLSVersion.TLSv1_2
        context.hostname_checks_common_name = False
        context.load_verify_locations(cadata=pem)
        return context

    def request(self, verb, route, *, token=None, data=UNSET, raw=None, headers=None):
        conn = http.client.HTTPSConnection(self.host,self.port,timeout=3,context=self.ctx)
        try:
            conn.connect()
            if not hmac.compare_digest(hashlib.sha256(conn.sock.getpeercert(binary_form=True)).hexdigest(),self.pin):
                raise ValueError('wrong leaf, no request sent')
            heads = dict(headers or {})
            if token is not None:
                heads['Authorization'] = 'Bearer ' + token
            if data is not UNSET:
                raw = json.dumps(data).encode('utf-8')
            if raw is not None:
                heads.setdefault('Content-Type','application/json; charset=UTF-8')
            conn.request(verb, route, body=raw, headers=heads)
            result = conn.getresponse()
            return result.status, dict(result.getheaders()), result.read(2*1024*1024+1)
        finally:
            conn.close()

    def pair(self):
        status, headers, body = self.request('POST','/v1/pair',data={'code':self.code})
        assert status == 200 and 'no-store' in headers['Cache-Control']
        parsed = json.loads(body)
        assert set(parsed) == {'token','canInput'} and companion.exact_secret(parsed['token'])
        return parsed['token'],parsed['canInput']


@contextlib.contextmanager
def fixture(*, manual=False):
    clock, events = Clock(), []
    with companion.open_demo(share_demo=True, allow_manual_tap=manual,
                             clock=clock,notify=events.append) as (server, uri):
        t = threading.Thread(target=server.serve_forever,kwargs={'poll_interval':.015},daemon=True)
        t.start()
        try:
            yield Wire(server,uri,clock,events)
        finally:
            server.shutdown()
            t.join(2)


def read_png(blob):
    assert len(blob) <= 2*1024*1024 and blob[:8] == b'\x89PNG\r\n\x1a\n'
    pos, scan, dims = 8, b'', None
    chunks = []
    while pos < len(blob):
        length = struct.unpack('!I',blob[pos:pos+4])[0]
        kind = blob[pos+4:pos+8]
        data = blob[pos+8:pos+8+length]
        checksum = struct.unpack('!I',blob[pos+8+length:pos+12+length])[0]
        assert checksum == zlib.crc32(kind+data)
        chunks.append(kind)
        if kind == b'IHDR':
            width,height,depth,color,compression,filters,interlace = struct.unpack('!IIBBBBB',data)
            assert width<=1600 and height<=1000 and (depth,color,compression,filters,interlace)==(8,2,0,0,0)
            dims = (width,height)
        if kind == b'IDAT':
            scan += data
        pos += length+12
    assert chunks == [b'IHDR',b'IDAT',b'IEND'] and pos == len(blob)
    pixels = zlib.decompress(scan)
    width,height = dims
    stride = 1+width*3
    assert len(pixels)==stride*height and all(pixels[i]==0 for i in range(0,len(pixels),stride))
    def rgb(x,y):
        i = y*stride+1+3*x
        return tuple(pixels[i:i+3])
    return dims, rgb


class CompanionIntegration(unittest.TestCase):
    def test_local_opt_in_and_addresses(self):
        for addr in ('127.0.0.1','10.10.0.2','172.31.251.5','192.168.1.2','100.80.8.2'):
            self.assertEqual(companion.private_ip(addr),addr)
        for addr in ('0.0.0.0','::1','localhost','192.0.2.10','169.254.0.1','8.8.8.8','100.128.0.1','01.2.3.4'):
            with self.subTest(addr=addr), self.assertRaises(ValueError):
                companion.private_ip(addr)
        with self.assertRaises(ValueError), companion.open_demo(allow_manual_tap=True):
            self.fail('must refuse to start without explicit sharing')
        p = subprocess.run([sys.executable,str(ROOT/'companion.py'),'--share-demo'],capture_output=True,timeout=4)
        self.assertNotEqual(p.returncode,0)
        self.assertNotIn(b'hoshino-pc://',p.stdout+p.stderr)
        self.assertIn(b'interactive local terminal',p.stderr)

    @unittest.skipUnless(os.name == 'posix', 'POSIX terminal smoke test')
    def test_real_owner_terminal_start_pair_tap_and_ctrl_c(self):
        import pty
        master, slave = pty.openpty()
        child = None
        try:
            # Read the owner's temporary private string into memory only. Neither the
            # test report nor CLI logs expose it, even if verification fails.
            child = subprocess.Popen([sys.executable, str(ROOT/'companion.py'),
                                      '--share-demo','--allow-manual-tap','--port','0'],
                                     stdin=slave,stdout=slave,stderr=slave)
            os.close(slave)
            slave = None
            deadline, received, uri = time.monotonic()+4, b'', None
            while time.monotonic() < deadline and uri is None:
                if select.select([master],[],[],.1)[0]:
                    received += os.read(master,1024)
                    for line in received.split(b'\n')[:-1]:
                        if line.startswith(b'hoshino-pc://'):
                            uri = line.strip().decode('ascii')
            self.assertIsNotNone(uri,'owner terminal did not show a private pairing string')
            f = Wire(None,uri,None,[])
            t,manual = f.pair()
            self.assertTrue(manual)
            self.assertEqual(f.request('POST','/v1/input',token=t,data={'op':'tap','x':.42,'y':.83})[0],204)
            status,_,image = f.request('GET','/v1/frame',token=t)
            self.assertEqual((status,read_png(image)[1](270,365)),(200,(255,185,104)))
            child.send_signal(signal.SIGINT)
            self.assertEqual(child.wait(timeout=3),0)
            # The lease did not merely stop drawing: the operator's listener is gone.
            with self.assertRaises(OSError):
                socket.create_connection((f.host,f.port),timeout=.5)
        finally:
            if child is not None and child.poll() is None:
                child.kill()
                child.wait(timeout=3)
            os.close(master)
            if slave is not None:
                os.close(slave)

    def test_owner_pin_san_and_plaintext_rejection(self):
        with fixture() as f:
            with self.assertRaises(ValueError):
                f.trust(f.pem,'0'*64)
            with socket.create_connection((f.host,f.port),timeout=2) as sock:
                with self.assertRaises(ssl.SSLCertVerificationError):
                    f.ctx.wrap_socket(sock,server_hostname='127.0.0.2')
            with socket.create_connection((f.host,f.port),timeout=2) as sock:
                with f.ctx.wrap_socket(sock,server_hostname=f.host) as tls:
                    cert = tls.getpeercert()
                    self.assertIn(('IP Address','127.0.0.1'),cert['subjectAltName'])
                    self.assertIn(tls.version(),{'TLSv1.2','TLSv1.3'})
            plain = http.client.HTTPConnection(f.host,f.port,timeout=2)
            try:
                with self.assertRaises((http.client.HTTPException,OSError)):
                    plain.request('GET','/v1/frame')
                    plain.getresponse()
            finally:
                plain.close()

    def test_one_use_pair_read_only_lease_and_revoke(self):
        with fixture() as f, patch.object(companion,'DemoSurface',wraps=companion.DemoSurface) as new_surface:
            self.assertEqual(f.request('GET','/v1/frame')[0],401)
            self.assertEqual(f.request('POST','/v1/pair',data={'code':'a'*43})[0],401)
            token,manual = f.pair()
            self.assertFalse(manual)
            self.assertEqual(f.request('POST','/v1/pair',data={'code':f.code})[0],401)
            self.assertEqual(f.request('POST','/v1/input',token=token,data={'op':'tap','x':.5,'y':.5})[0],403)
            self.assertEqual(f.request('GET','/v1/frame',token='x'*43)[0],401)
            self.assertEqual(new_surface.call_count,0,'unpaired/denied requests must not sample a frame')
            status,h,b = f.request('GET','/v1/frame',token=token)
            self.assertEqual((status,h['Content-Type'],read_png(b)[0]),(200,'image/png',(W,H)))
            self.assertIn('no-store',h['Cache-Control'])
            self.assertEqual(new_surface.call_count,1)
            self.assertEqual(f.request('POST','/v1/revoke',token=token,data={}), (204,unittest.mock.ANY,b''))
            self.assertEqual(f.request('GET','/v1/frame',token=token)[0],401)
            self.assertEqual(f.request('POST','/v1/input',token=token,data={'op':'tap','x':0,'y':1})[0],401)
            self.assertFalse(any(f.code in event or token in event for event in f.events))

    def test_authorized_manual_tap_changes_real_frame_and_counter(self):
        with fixture(manual=True) as f:
            t,manual = f.pair()
            self.assertTrue(manual)
            _,_,initial = f.request('GET','/v1/frame',token=t)
            dims,before = read_png(initial)
            self.assertEqual(dims,(768,432))
            self.assertEqual(before(80,365),(110,235,204))
            self.assertEqual(f.request('POST','/v1/input',token=t,data={'op':'tap','x':.42,'y':.83})[0],204)
            f.clock.advance(.25)
            _,_,frame = f.request('GET','/v1/frame',token=t)
            _,after = read_png(frame)
            self.assertEqual(after(80,365),(20,34,51))        # Cool control no longer selected
            self.assertEqual(after(270,365),(255,185,104))    # Gold control now selected
            self.assertEqual(after(round(.42*(W-1)),round(.83*(H-1))),(255,185,104))  # Actual marker
            self.assertTrue(any(before(x,y)!=after(x,y) for y in range(344,365) for x in range(658,674)),
                            'event counter last digit must change')
            f.clock.advance(.25)
            self.assertTrue(f.request('GET','/v1/frame',token=t)[2]==frame)
            self.assertEqual(f.request('POST','/v1/input',token=t,data={'op':'tap','x':1,'y':0})[0],204)

    def test_real_socket_strict_fields_bounds_and_routes(self):
        with fixture(manual=True) as f:
            self.assertEqual(f.request('POST','/v1/pair',data={'code':f.code,'canInput':True})[0],400)
            self.assertEqual(f.request('POST','/v1/pair',data={'code':f.code},headers={'Origin':'null'})[0],400)
            self.assertEqual(f.request('GET','/v1/frame',headers={'Host':'localhost'})[0],400)
            t,_ = f.pair()
            for path in ('/v1/shell','/v1/file','/v1/capture','/v1/keys','/v1/tools'):
                self.assertEqual(f.request('POST',path,token=t,data={})[0],404)
            invalid = [b'{}',b'{"op":"key","x":0,"y":1}',b'{"op":"tap","x":true,"y":1}',
                       b'{"op":"tap","x":1,"y":-0.01}',b'{"op":"tap","x":0,"y":1.1}',
                       b'{"op":"tap","x":1e500,"y":1}',b'{"op":"tap","x":0,"y":NaN}',
                       b'{"op":"tap","x":0,"x":1,"y":1}',b'{"op":"tap","x":0,"y":1,"other":1}']
            for payload in invalid:
                self.assertEqual(f.request('POST','/v1/input',token=t,raw=payload)[0],400)
            self.assertEqual(f.request('POST','/v1/input',token=t,raw=b' '*257)[0],413)
            self.assertEqual(f.request('POST','/v1/input',token=t,data={},headers={'Content-Type':'text/plain'})[0],415)
            self.assertEqual(f.request('POST','/v1/revoke',token=t,data={'all':True})[0],400)
            self.assertEqual(f.request('GET','/v1/frame?debug=1',token=t)[0],400)

    def test_timeouts_rate_and_revoke_not_throttled(self):
        with fixture() as f:
            f.clock.advance(companion.PAIR_SECONDS)
            self.assertEqual(f.request('POST','/v1/pair',data={'code':f.code})[0],401)
        with fixture(manual=True) as f:
            t,_ = f.pair()
            self.assertEqual(f.request('GET','/v1/frame',token=t)[0],200)
            s,h,_ = f.request('GET','/v1/frame',token=t)
            self.assertEqual((s,h['Retry-After']),(429,'1'))
            action = {'op':'tap','x':0,'y':0}
            self.assertEqual(f.request('POST','/v1/input',token=t,data=action)[0],204)
            self.assertEqual(f.request('POST','/v1/input',token=t,data=action)[0],429)
            f.clock.advance(companion.LEASE_SECONDS)
            self.assertEqual(f.request('GET','/v1/frame',token=t)[0],401)
            self.assertEqual(f.request('POST','/v1/input',token=t,data=action)[0],401)
        with fixture() as f:
            for _ in range(6):
                self.assertEqual(f.request('POST','/v1/pair',data={'code':'a'*43})[0],401)
            self.assertEqual(f.request('POST','/v1/pair',data={'code':f.code})[0],429)
            f.clock.advance(10)
            t,_ = f.pair()
            self.assertEqual(f.request('GET','/v1/frame',token=t)[0],200)
            self.assertEqual(f.request('GET','/v1/frame',token=t)[0],429)
            self.assertEqual(f.request('POST','/v1/revoke',token=t,data={})[0],204)

    def test_concurrent_pair_has_one_winner_and_stop_invalidates(self):
        with fixture(manual=True) as f:
            statuses = []
            def try_pair():
                statuses.append(f.request('POST','/v1/pair',data={'code':f.code})[0])
            threads = [threading.Thread(target=try_pair) for _ in range(2)]
            for th in threads:
                th.start()
            for th in threads:
                th.join(4)
            self.assertEqual(sorted(statuses),[200,401])
        with fixture(manual=True) as f:
            t,_ = f.pair()
            server = f.server
            server.session.check(t)        # Check-act split: stale previous authorization is insufficient.
            self.assertEqual(f.request('POST','/v1/revoke',token=t,data={})[0],204)
            with self.assertRaises(companion.Problem) as e:
                server.session.tap(t,{'op':'tap','x':0,'y':1})
            self.assertEqual(e.exception.status,401)
        with fixture() as f:
            t,_ = f.pair()
            server = f.server
        with self.assertRaises(companion.Problem) as e:
            server.session.check(t)        # Context/owner stop always invalidates the lease.
        self.assertEqual(e.exception.status,401)

if __name__ == '__main__':
    unittest.main()
