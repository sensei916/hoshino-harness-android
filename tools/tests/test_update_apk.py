import hashlib
import importlib.util
import io
import json
import lzma
import tempfile
import unittest
from dataclasses import replace
from pathlib import Path
from unittest.mock import patch
from zipfile import ZipFile

SPEC = importlib.util.spec_from_file_location(
    'check_update_apk', Path(__file__).resolve().parents[1] / 'check-update-apk.py')
gate = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(gate)
ABI = 'arm64-v8a'
RUNTIME = f'assets/kernel/{ABI}.txz'


class RuntimePreflightTest(unittest.TestCase):
    def test_m4_coexist_same_package_and_signer_only(self):
        self.assertIn(gate.APP_ID + '.m4', gate.SUPPORTED_IDS)
        self.assertNotIn('other.app', gate.SUPPORTED_IDS)
        self.assertGreaterEqual(gate.MAX_TAR, 1024**3)
        old = gate.Apk(gate.APP_ID + '.m4', 297, 'm4', ('a' * 64,), 'b' * 64, 'tar', 'b' * 64)
        new = replace(old, version_code=298, fingerprint='c' * 64, tar_sha256='c' * 64)
        self.assertEqual(gate.violations(old, new), [])
        self.assertTrue(gate.violations(old, replace(new, package=gate.APP_ID)))
        self.assertTrue(gate.violations(old, replace(new, signers=('d' * 64,))))

    def test_use_newest_installed_stable_build_tools(self):
        with tempfile.TemporaryDirectory() as home:
            root = Path(home) / 'build-tools'
            for ver in ('9.1.2', '36.0.0', '37.0.0', '38.0.0-rc1'):
                target = root / ver
                target.mkdir(parents=True)
                for exe in ('aapt2', 'apksigner'):
                    (target / exe).touch()
            self.assertEqual(gate.find_build_tools(home), root / '37.0.0')

    def test_compression_changes_do_not_count_as_a_changed_runtime(self):
        raw = b'runtime tar payload' * 128
        buf = io.BytesIO()
        with ZipFile(buf, 'w') as z:
            z.writestr('fast.txz', lzma.compress(raw, preset=0))
            z.writestr('small.txz', lzma.compress(raw, preset=6))
        with ZipFile(buf) as z:
            txz_a, tar_a = gate.runtime_digests(z, 'fast.txz')
            txz_b, tar_b = gate.runtime_digests(z, 'small.txz')
        self.assertNotEqual(txz_a, txz_b)
        self.assertEqual(tar_a, tar_b)
        baseline = gate.Apk(gate.APP_ID, 255, 'baseline', ('a' * 64,), txz_a, 'txz', tar_a)
        candidate = replace(baseline, version_code=256, fingerprint=txz_b, tar_sha256=tar_b)
        self.assertEqual(gate.violations(baseline, candidate), [
            'candidate still contains the same runtime tar payload',
        ])

    def test_only_a_new_version_matching_identity_and_signers_with_new_runtime_passes(self):
        baseline = gate.Apk(gate.APP_ID, 255, 'baseline', ('a' * 64,), 'b' * 64, 'tar', 'b' * 64)
        candidate = replace(baseline, version_code=256, fingerprint='c' * 64, tar_sha256='d' * 64)
        self.assertEqual(gate.violations(baseline, candidate), [])
        wrong = replace(candidate, package='wrong.app', version_code=255, signers=('e' * 64,),
                        fingerprint=baseline.fingerprint)
        self.assertEqual(len(gate.violations(baseline, wrong)), 4)

    def test_inspect_recognizes_both_build_paths_and_rejects_unmatched_manifest(self):
        raw = b'fixture runtime data'
        xz = lzma.compress(raw)
        signer_result = 'Signer #1 certificate SHA-256 digest: ' + 'e' * 64
        pkg_result = "package: name='dev.hoshino.app' versionCode='255' versionName='fixture'\n"
        with tempfile.TemporaryDirectory() as d:
            path = Path(d) / 'fixture.apk'
            for mode, fingerprint in [('tar', hashlib.sha256(raw).hexdigest()),
                                      ('txz', hashlib.sha256(xz).hexdigest()),
                                      (None, '0' * 64)]:
                with ZipFile(path, 'w') as z:
                    z.writestr(RUNTIME, xz)
                    z.writestr('assets/kernel/manifest.json', json.dumps({ABI: fingerprint}))
                    z.writestr(f'lib/{ABI}/libproot.so', b'fixture')
                # Only the Android binary-tool outputs are mocked; ZIP/XZ reads are real.
                with patch.object(gate.subprocess, 'check_output', side_effect=[signer_result, pkg_result]):
                    if mode is None:
                        with self.assertRaisesRegex(ValueError, 'matches neither'):
                            gate.inspect(path, Path(d), ABI)
                    else:
                        self.assertEqual(gate.inspect(path, Path(d), ABI).fingerprint_mode, mode)
                if mode:
                    for signer in ('V2', 'V3.0', 'V3.1', 'V3.2'):
                        with patch.object(gate.subprocess, 'check_output', side_effect=[
                              signer + ' Signer: certificate SHA-256 digest: ' + '3' * 64,
                              pkg_result.replace(gate.APP_ID, gate.APP_ID + '.m4')]):
                            self.assertEqual(gate.inspect(path, Path(d), ABI).signers, ('3' * 64,))


if __name__ == '__main__':
    unittest.main()
