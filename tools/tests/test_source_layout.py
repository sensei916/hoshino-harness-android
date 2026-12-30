import hashlib
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from source_layout import inspect


class LayoutTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name).resolve()

    def test_tsx_and_exact_boundary(self):
        (self.root / "a.tsx").write_bytes(b"line\r\n" * 350)
        exact = inspect(self.root, ["a.tsx"], {})
        self.assertTrue(exact["allSourcesWithinLimit"])
        (self.root / "a.tsx").write_bytes(b"line\r\n" * 350 + b"last")
        report = inspect(self.root, ["a.tsx"], {})
        self.assertFalse(report["maintainedAndPinnedPass"])
        self.assertEqual(report["maintainedOverLimit"], [{"path": "a.tsx", "lines": 351}])

    def test_exact_vendor_digest_separate_from_strict_limit(self):
        data = b"upstream\n" * 351
        name = "lib.js"
        (self.root / name).write_bytes(data)
        pins = {name: hashlib.sha256(data).hexdigest()}
        report = inspect(self.root, [name], pins)
        self.assertTrue(report["maintainedAndPinnedPass"])
        self.assertFalse(report["allSourcesWithinLimit"])
        (self.root / name).write_bytes(b"short")
        self.assertFalse(inspect(self.root, [name], pins)["maintainedAndPinnedPass"])
        (self.root / "ok.py").write_bytes(b"pass\n")
        self.assertEqual(inspect(self.root, ["ok.py"], pins)["missingUpstream"], [name])

    def test_no_empty_or_untrusted_manifests(self):
        for names in ([], ["README.md"], ["../other.py"], ["/file.kt"], ["x.ts", "x.ts"]):
            with self.assertRaises(ValueError):
                inspect(self.root, names, {})
