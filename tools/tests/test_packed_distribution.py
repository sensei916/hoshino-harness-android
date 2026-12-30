from pathlib import Path
import runpy
import shutil
import tempfile
import unittest


ROOT = Path(__file__).resolve().parents[2]
compare = runpy.run_path(str(ROOT/"tools/delivery/packed-compare.py"))["compare"]
PREFIX = "opt/hoshino/node-host/dist/"


class PackedDistributionTest(unittest.TestCase):
    def setUp(self):
        ctx = tempfile.TemporaryDirectory()
        self.addCleanup(ctx.cleanup)
        self.host = Path(ctx.name) / "host"
        self.runtime = Path(ctx.name) / "runtime"
        self.out = self.runtime / PREFIX
        self.files = ("node-host/src/main.js", "node-host/src/verify-runtime.js",
                      "self-input.json", "generated-self-root/self/manifest.json",
                      "generated-self-root/self/PLUGINS.md", "codex-native-mcp.js")
        for name in self.files:
            f = self.host / name
            f.parent.mkdir(parents=True, exist_ok=True)
            f.write_bytes(b"fixture")
        shutil.copytree(self.host, self.out)

    def test_match_includes_the_generated_manual(self):
        result = compare(self.host, self.runtime)
        self.assertEqual(result["status"], "PASS")
        self.assertEqual(result["actual"], len(self.files))
        self.assertIn(PREFIX + self.files[4], result["entries"])

    def test_wrong_copy_missing_entry_and_stale_file(self):
        (self.out / self.files[4]).write_text("changed")
        (self.out / self.files[0]).unlink()
        (self.out / "stale.js").write_text("extra")
        result = compare(self.host, self.runtime)
        self.assertEqual(result["status"], "DIFFERENT")
        self.assertEqual(result["missing"], [PREFIX + self.files[0]])
        self.assertEqual(result["changed"], [PREFIX + self.files[4]])
        self.assertEqual(result["extra"], [PREFIX + "stale.js"])

    def test_reject_links_without_following(self):
        target = self.out / self.files[1]
        target.unlink()
        target.symlink_to(self.host / self.files[1])
        with self.assertRaisesRegex(ValueError, "Unexpected link"):
            compare(self.host, self.runtime)

    def test_reject_incomplete_reference(self):
        (self.host / self.files[0]).unlink()
        with self.assertRaisesRegex(ValueError, "runtime entry point"):
            compare(self.host, self.runtime)


if __name__ == "__main__":
    unittest.main()
