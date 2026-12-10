import importlib.util
import io
import lzma
from pathlib import Path
import tarfile
import tempfile
import unittest

SPEC = importlib.util.spec_from_file_location(
    'repack_kernel', Path(__file__).resolve().parents[1] / 'repack-kernel.py')
pack = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(pack)


class KernelRepackTest(unittest.TestCase):
    def test_replacement_removes_stale_modules_and_overlay_preserves_them(self):
        old = io.BytesIO()
        with tarfile.open(fileobj=old, mode='w') as tar:
            for name, data in [('usr/bin/node', b'leave native alone'),
                               ('./' + pack.PREFIX + '/main.js', b'old'),
                               (pack.PREFIX + '/stale.js', b'stale')]:
                info = tarfile.TarInfo(name)
                info.mode = 0o755
                info.uid = 42
                info.size = len(data)
                tar.addfile(info, io.BytesIO(data))
        compiled = {f'{pack.PREFIX}/main.js': b'new', f'{pack.PREFIX}/extra.js': b'extra'}
        seed = lzma.compress(old.getvalue())
        for whole in (True, False):
            output = io.BytesIO()
            pack.rewrite(io.BytesIO(seed), output, compiled, whole=whole)
            output.seek(0)
            with tarfile.open(fileobj=output) as tar:
                data = {m.name.removeprefix('./'): tar.extractfile(m).read() for m in tar}
                self.assertEqual(data['usr/bin/node'], b'leave native alone')
                self.assertEqual(tar.getmember('usr/bin/node').uid, 42)
                self.assertEqual(tar.getmember('usr/bin/node').mode, 0o755)
                self.assertEqual({key: data[key] for key in compiled}, compiled)
                self.assertEqual(f'{pack.PREFIX}/stale.js' in data, not whole)

    def test_replacement_validation_rejects_partial_dist(self):
        with tempfile.TemporaryDirectory() as temp:
            dist = Path(temp)
            (dist / 'patch.js').write_text('partial')
            with self.assertRaisesRegex(ValueError, 'missing a runtime entry point'):
                pack.collect(dist, whole=True)
            self.assertEqual(pack.collect(dist), {f'{pack.PREFIX}/patch.js': b'partial'})

    def test_replacement_admits_only_expected_self_documents(self):
        with tempfile.TemporaryDirectory() as temp:
            dist = Path(temp)
            files = ['node-host/src/main.js', 'node-host/src/verify-runtime.js',
                     'self-input.json', 'generated-self-root/self/manifest.json',
                     'generated-self-root/runtime-process.json', 'generated-self-root/config/temp.json',
                     'generated-self-root/self/debug.log']
            for name in files:
                path = dist / name
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_text(name)
            self.assertEqual(set(pack.collect(dist, whole=True)), {
                f'{pack.PREFIX}/{name}' for name in files[:4]
            })
