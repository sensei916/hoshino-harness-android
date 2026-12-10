import importlib.util
import unittest
from pathlib import Path

SPEC = importlib.util.spec_from_file_location(
    'verify_runtime_seed', Path(__file__).resolve().parents[1] / 'verify-runtime-seed.py')
seed = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(seed)


class RuntimeSeedTest(unittest.TestCase):
    def test_compares_archive_package_versions_and_both_locks(self):
        key = 'node_modules/example'
        name = seed.HOST + key
        locked = {'version': '1.2.3', 'resolved': 'https://example.invalid/pkg.tgz', 'integrity': 'sha512-fixture'}
        entries = {
            seed.SELECTION: {'packages': [name]},
            seed.HOST + 'package-lock.json': {'packages': {key: locked}},
            name + '/package.json': {'version': '1.2.3'},
        }
        current = {'packages': {'': {'dependencies': {'example': '1.2.3'}}, key: dict(locked)}}
        self.assertEqual(seed.verify_dependencies(entries, current), 1)
        current['packages'][key]['integrity'] = 'sha512-altered'
        with self.assertRaisesRegex(ValueError, 'differs from seed'):
            seed.verify_dependencies(entries, current)
        current['packages'][key] = locked
        entries[name + '/package.json']['version'] = '2.0.0'
        with self.assertRaisesRegex(ValueError, 'differs from seed'):
            seed.verify_dependencies(entries, current)

    def test_requires_all_current_production_roots(self):
        key = 'node_modules/example'
        name = seed.HOST + key
        locked = {'version': '1'}
        entries = {
            seed.SELECTION: {'packages': [name]},
            seed.HOST + 'package-lock.json': {'packages': {key: locked}},
            name + '/package.json': locked,
        }
        current = {'packages': {'': {'dependencies': {'example': '1', 'missing': '2'}}, key: locked}}
        with self.assertRaisesRegex(ValueError, 'production dependency is absent'):
            seed.verify_dependencies(entries, current)
