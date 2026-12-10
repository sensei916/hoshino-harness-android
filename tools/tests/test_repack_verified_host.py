import copy
import importlib.util
from pathlib import Path
import unittest

src = Path(__file__).resolve().parents[1] / "repack-verified-host.py"
spec = importlib.util.spec_from_file_location("verified_host", src)
module = importlib.util.module_from_spec(spec)
spec.loader.exec_module(module)

class VerifySeedLockTest(unittest.TestCase):
    def setUp(self):
        self.signed = {"name": "host", "packages": {
            "": {"dependencies": {"core": "1"}},
            "node_modules/core": {"version": "1", "integrity": "fixture-core"},
            "node_modules/yaml": {"version": "2.9.1", "integrity": "fixture-yaml"}
        }}
        self.local = copy.deepcopy(self.signed)
        self.local["packages"][""]["dependencies"]["yaml"] = "2.9.1"

    def test_exact_and_known_direct_metadata_difference_are_both_valid(self):
        self.assertTrue(module.compatible_lock(self.signed, self.signed))
        self.assertTrue(module.compatible_lock(self.signed, self.local))

    def test_no_lock_change_or_additional_dependency_allowed(self):
        local = copy.deepcopy(self.local)
        local["packages"]["node_modules/yaml"]["integrity"] = "unmatched"
        self.assertFalse(module.compatible_lock(self.signed, local))
        self.local["packages"][""]["dependencies"]["other"] = "1"
        self.assertFalse(module.compatible_lock(self.signed, self.local))
        self.signed["packages"].pop("node_modules/yaml")
        self.assertFalse(module.compatible_lock(self.signed, local))
