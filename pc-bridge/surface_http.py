"""HTTP framing and strict input validation for the companion's synthetic surface."""
import json
import re
from http.server import BaseHTTPRequestHandler

BODY_LIMIT = 256


class Problem(Exception):
    """Only public, generic HTTP status; never carries user-provided data or secrets."""
    def __init__(self, status):
        self.status = status


def no_duplicates(pairs):
    result = {}
    for key, value in pairs:
        if key in result:
            raise ValueError('duplicate key')
        result[key] = value
    return result


def no_special_number(_):
    raise ValueError('invalid number')


class Handler(BaseHTTPRequestHandler):
    server_version = 'HoshinoCompanion'
    sys_version = ''
    protocol_version = 'HTTP/1.1'

    # BaseHTTPRequestHandler logs raw requests by default; never log request material.
    def log_message(self, *_):
        pass

    def handle_expect_100(self):
        self.send_error(417)
        return False

    def send_error(self, code, message=None, explain=None):
        self._reply(code)

    def _reply(self, code, data=b'', kind='application/json', metadata=None):
        self.close_connection = True
        if code >= 400:
            data = b'{"error":"request rejected"}'
            kind = 'application/json'
        self.send_response(code)
        self.send_header('Cache-Control', 'no-store, max-age=0')
        self.send_header('X-Content-Type-Options', 'nosniff')
        self.send_header('Referrer-Policy', 'no-referrer')
        self.send_header('Content-Security-Policy', "default-src 'none'; frame-ancestors 'none'")
        self.send_header('Connection', 'close')
        if code == 429:
            self.send_header('Retry-After', '1')
        for name, val in (metadata or {}).items():
            self.send_header(name, val)
        if code not in (204, 304):
            self.send_header('Content-Type', kind)
            self.send_header('Content-Length', str(len(data)))
        self.end_headers()
        if data and self.command != 'HEAD':
            self.wfile.write(data)

    def _one_header(self, name):
        values = self.headers.get_all(name, [])
        if len(values) > 1:
            raise Problem(400)
        return values[0] if values else None

    def _preamble(self):
        raw = self.requestline.split()
        if (len(raw) != 3 or self.request_version != 'HTTP/1.1' or
                raw[1] != self.path or '#' in self.path or
                ('?' in self.path and not (self.command == 'GET' and re.fullmatch(
                    r'/v2/frame\?since=(?:0|[1-9][0-9]{0,17})', self.path, re.ASCII)))):
            raise Problem(400)
        if self._one_header('Host') not in self.server.host_headers:
            raise Problem(400)
        forbidden = ('Transfer-Encoding', 'Expect', 'Cookie', 'Origin', 'Referer',
                     'Proxy-Authorization', 'Forwarded', 'X-Forwarded-For')
        if any(name in self.headers for name in forbidden):
            raise Problem(400)

    def _body(self):
        size = self._one_header('Content-Length')
        if size is None:
            raise Problem(411)
        if not re.fullmatch(r'(0|[1-9][0-9]{0,8})', size, re.ASCII):
            raise Problem(400)
        if int(size) > BODY_LIMIT:
            raise Problem(413)
        media = self._one_header('Content-Type') or ''
        if not re.fullmatch(r'application/json(?:\s*;\s*charset\s*=\s*(?:utf-8|"utf-8"))?', media,
                            re.IGNORECASE | re.ASCII) or 'Content-Encoding' in self.headers:
            raise Problem(415)
        data = self.rfile.read(int(size))
        if len(data) != int(size):
            raise Problem(400)
        try:
            result = json.loads(data.decode('utf-8'), object_pairs_hook=no_duplicates,
                                parse_constant=no_special_number)
        except (ValueError, RecursionError):
            raise Problem(400) from None
        if type(result) is not dict:
            raise Problem(400)
        return result

    def _bearer(self):
        auth = self._one_header('Authorization')
        if not auth or not auth.startswith('Bearer '):
            raise Problem(401)
        token = auth[7:]
        self.server.session.check(token)
        return token

    def _dispatch(self):
        self._preamble()
        path, _, query = self.path.partition('?')
        route = self.command, path
        session = self.server.session
        if route == ('POST','/v1/pair'):
            if 'Authorization' in self.headers:
                raise Problem(400)
            payload = self._body()
            if set(payload) != {'code'}:
                raise Problem(400)
            data = json.dumps(session.pair(payload['code']), separators=(',',':')).encode('ascii')
            self._reply(200, data)
        elif route == ('GET','/v1/frame'):
            token = self._bearer()
            if self._one_header('Content-Length') not in (None,'0'):
                raise Problem(400)
            self._reply(200, session.frame(token), 'image/png')
        elif route == ('GET','/v2/frame'):
            token = self._bearer()
            if self._one_header('Content-Length') not in (None, '0'):
                raise Problem(400)
            code, data, metadata = session.frame_v2(token, int(query[6:]) if query else None)
            self._reply(code, data, 'image/png', metadata)
        elif route == ('POST','/v1/input'):
            token = self._bearer()
            session.tap(token, self._body())  # Auth is held again at mutation time.
            self._reply(204)
        elif route == ('POST','/v1/revoke'):
            token = self._bearer()
            if self._body():
                raise Problem(400)
            session.revoke(token)
            self._reply(204)
        else:
            raise Problem(404)

    def do_GET(self):
        try:
            self._dispatch()
        except Problem as e:
            self._reply(e.status)

    do_POST = do_GET
