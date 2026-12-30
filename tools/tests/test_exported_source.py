import json
from pathlib import Path
import runpy
import sys
import tempfile
import unittest
from zipfile import ZipFile


TOOLS = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(TOOLS))
bundle = runpy.run_path(str(TOOLS / "package-source.py"))["bundle"]


class ExportedSourceTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name).resolve()
        self.manifest = self.root / ".hoshino-source-manifest.json"
        self.code = self.root / "demo.py"
        self.code.write_text("print(123)")
        self.manifest.write_text(json.dumps(["demo.py"]))

    def test_repack_without_git_and_ignore_unlisted_files(self):
        path = bundle(self.root)
        first = path.read_bytes()
        self.code.touch()
        (self.root / "note").write_text("private fixture")
        self.assertEqual(bundle(self.root).read_bytes(), first)
        with ZipFile(path) as archive:
            self.assertEqual(archive.namelist(), ["demo.py", self.manifest.name])
            self.assertEqual(archive.read("demo.py"), self.code.read_bytes())

    def test_reject_invalid_inventory_before_replacing_last_good(self):
        old = bundle(self.root).read_bytes()
        for names in ([], ["../demo.py"], ["demo.py", "demo.py"], ["./demo.py"],
                      ["/demo.py"], [".env"], ["local.properties"], ["other.jks"],
                      [".research/file"], ["missing"], ["a\\b"], ["a:b"]):
            with self.subTest(names=names):
                self.manifest.write_text(json.dumps(names))
                with self.assertRaises(ValueError):
                    bundle(self.root)
                self.assertEqual((self.root / "app/src/main/assets/harness-source.zip").read_bytes(), old)

    def test_reject_linked_parent(self):
        (self.root / "alias").symlink_to(self.root, target_is_directory=True)
        self.manifest.write_text(json.dumps(["alias/demo.py"]))
        with self.assertRaises(ValueError):
            bundle(self.root)


if __name__ == "__main__":
    unittest.main()
