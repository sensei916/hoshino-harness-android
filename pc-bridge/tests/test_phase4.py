"""Exercise the actual authenticated wire, including unchanged and partial frames."""
import unittest

from test_companion import fixture, read_png
from surface import W, H


class AdaptiveDisplay(unittest.TestCase):
    def test_patch_is_exact_and_saves_wire_bytes(self):
        with fixture(manual=True) as wire:
            token, _ = wire.pair()
            get = lambda route: wire.request('GET', route, token=token)
            status, meta, first = get('/v2/frame')
            self.assertEqual((status, meta['X-Frame-Mode'], meta['X-Frame-Id']), (200, 'full', '0'))
            (w, h), original = read_png(first)
            self.assertEqual((w, h), (W, H))
            wire.clock.advance(.2)
            status, meta, none = get('/v2/frame?since=0')
            self.assertEqual((status, meta['X-Frame-Id'], none), (304, '0', b''))
            self.assertNotIn('Content-Length', meta)
            self.assertEqual(wire.request('POST', '/v1/input', token=token,
                                         data={'op':'tap', 'x':.82, 'y':.78})[0], 204)
            wire.clock.advance(.2)
            status, meta, update = get('/v2/frame?since=0')
            self.assertEqual((status, meta['X-Frame-Id'], meta['X-Frame-Mode'], meta['X-Frame-Base']),
                             (200, '1', 'patch', '0'))
            x, y, width, height = map(int, meta['X-Frame-Rect'].split(','))
            dims, patch = read_png(update)
            self.assertEqual(dims, (width, height))
            wire.clock.advance(.26)
            status, _, full = get('/v1/frame')
            self.assertEqual(status, 200)
            _, expected = read_png(full)
            self.assertLess(len(update), len(full))
            for j in range(h):
                for i in range(w):
                    pixel = patch(i-x,j-y) if x<=i<x+width and y<=j<y+height else original(i,j)
                    if pixel != expected(i,j):
                        self.fail('reconstructed canvas differs from a full frame')
            print(f'paired TLS demo: full PNG {len(full)} B; patch PNG {len(update)} B; idle body {len(none)} B')

    def test_old_future_and_invalid_clients_get_no_unbounded_state(self):
        with fixture(manual=True) as wire:
            token, _ = wire.pair()
            for p in ('/v2/frame?since=00','/v2/frame?since=-1','/v2/frame?else=0','/v2/frame?since=0&since=1','/v1/frame?since=0'):
                self.assertEqual(wire.request('GET',p,token=token)[0],400,p)
            self.assertEqual(wire.request('GET','/v2/frame')[0],401)
            for i in (1,2):
                wire.clock.advance(.2)
                self.assertEqual(wire.request('POST','/v1/input',token=token,data={'op':'tap','x':.76,'y':.77})[0],204)
            for s in (0,9):
                wire.clock.advance(.3)
                code, meta, data = wire.request('GET',f'/v2/frame?since={s}',token=token)
                self.assertEqual((code,meta['X-Frame-Mode'],meta['X-Frame-Id']),(200,'full','2'))
                self.assertEqual(read_png(data)[0],(W,H))
            self.assertEqual(wire.request('POST','/v1/revoke',token=token,data={})[0],204)
            self.assertEqual(wire.request('GET','/v2/frame?since=2',token=token)[0],401)
