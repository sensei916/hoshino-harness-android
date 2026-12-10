import gzip
import hashlib
import importlib.util
import io
import json
import lzma
from pathlib import Path
import struct
import tarfile
import tempfile
import unittest
from zipfile import ZipFile

SPEC = importlib.util.spec_from_file_location(
    'verify_kernel_assets', Path(__file__).resolve().parents[1] / 'verify-kernel-assets.py')
gate = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(gate)


class SelectedAbiTest(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        self.root = Path(self.temporary.name)
        self.abi = 'arm64-v8a'
        self.elf = b'\x7fELF\x02\x01\x01' + b'\x00' * 11 + struct.pack('<H', 183)
        tar_stream = io.BytesIO()
        with tarfile.open(fileobj=tar_stream, mode='w') as tar:
            for name in ('usr/bin/node', 'opt/hoshino/libandroid-compat.so'):
                m = tarfile.TarInfo(name)
                m.size = len(self.elf)
                tar.addfile(m, io.BytesIO(self.elf))
        self.raw = tar_stream.getvalue()
        self.txz = 'app/src/main/assets/kernel/arm64-v8a.txz'
        self.benchmark = '.research/runtime/arm64-v8a.tgz'
        self.manifest = 'app/src/main/assets/kernel/manifest.json'
        self.write(self.txz, lzma.compress(self.raw))
        self.write(self.benchmark, gzip.compress(self.raw))
        self.write(self.manifest, json.dumps({self.abi: hashlib.sha256(self.raw).hexdigest()}).encode())
        for name in gate.NATIVE:
            self.write(f'app/src/main/jniLibs/{self.abi}/{name}', self.elf)
        for p in ('app/src/main/assets/licenses/arm64-v8a/proot-COPYING',
                  'THIRD_PARTY.md', 'app/src/main/assets/codex-models.json', 'app/src/main/assets/mcp-directory.json'):
            self.write(p, b'fixture')
        with ZipFile(self.root / 'app/src/main/assets/harness-source.zip', 'w') as z:
            required = ['app/build.gradle.kts', 'node-host/package-lock.json']
            for path in required:
                z.writestr(path, 'fixture')
            z.writestr('.hoshino-source-manifest.json', json.dumps(required))

    def write(self, path, data):
        p = self.root / path
        p.parent.mkdir(parents=True, exist_ok=True)
        p.write_bytes(data)

    def test_real_selected_layout_only_requires_selected_abi(self):
        self.assertEqual(gate.verify(self.root, self.abi), hashlib.sha256(self.raw).hexdigest())
        with self.assertRaisesRegex(ValueError, 'x86_64.txz'):
            gate.verify(self.root, 'x86_64')

    def test_mismatched_benchmark_and_manifest_are_rejected(self):
        self.write(self.benchmark, gzip.compress(b'other tar'))
        with self.assertRaisesRegex(ValueError, 'different decoded contents'):
            gate.verify(self.root, self.abi)
        self.write(self.benchmark, gzip.compress(self.raw))
        self.write(self.manifest, json.dumps({self.abi: '0' * 64}).encode())
        with self.assertRaisesRegex(ValueError, 'manifest fingerprint'):
            gate.verify(self.root, self.abi)

    def test_wrong_native_architecture_and_missing_source_fail(self):
        lib = f'app/src/main/jniLibs/{self.abi}/libproot.so'
        self.write(lib, self.elf[:18] + struct.pack('<H', 62))
        with self.assertRaisesRegex(ValueError, 'not an ELF64.*arm64'):
            gate.verify(self.root, self.abi)
        self.write(lib, self.elf)
        (self.root / 'app/src/main/assets/harness-source.zip').unlink()
        with self.assertRaisesRegex(ValueError, 'harness-source'):
            gate.verify(self.root, self.abi)
