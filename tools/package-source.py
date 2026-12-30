"""Create the public, reproducible source archive from Git or an exported inventory."""
import json
import os
from pathlib import Path, PurePosixPath
import stat
import tempfile
from zipfile import ZipFile, ZipInfo, ZIP_DEFLATED

from delivery.evidence import UNSAFE
from source_layout import paths

ROOT = Path(__file__).resolve().parents[1]
INVENTORY = ".hoshino-source-manifest.json"
BLOCKED = {".git", ".research", ".gradle", "node_modules", ".ssh", ".android",
           ".codex", ".codex-attachments", ".idea", "__pycache__"}


def entry(name, executable=False):
    info = ZipInfo(name, (2026, 12, 29, 0, 0, 0))
    info.create_system = 3
    info.external_attr = (stat.S_IFREG | (0o755 if executable else 0o644)) << 16
    info.compress_type = ZIP_DEFLATED
    return info


def members(root):
    inventory = paths(root)
    if not isinstance(inventory, list) or not inventory or len(set(inventory)) != len(inventory):
        raise ValueError("Missing or duplicate inventory")
    for name in sorted(inventory):
        rel = PurePosixPath(name)
        if (not rel.parts or rel.is_absolute() or str(rel) != name or ".." in rel.parts
                or any(c in name for c in ("\\", ":", "\0", "\n", "\r"))):
            raise ValueError("Invalid source path")
        if name == INVENTORY or name.startswith(("docs/m0-memory/", "docs/verification/")):
            continue
        if (BLOCKED.intersection(rel.parts) or UNSAFE.search(rel.name)
                or rel.suffix.lower() in {".apk", ".txz", ".tgz", ".zip"}):
            raise ValueError("Non-public source path")
        f = root / name
        if not f.is_file() or f.resolve() != f or f.stat().st_size > 1024**2:
            raise ValueError(f"Missing, linked or oversized source entry: {name}")
        yield name, f


def bundle(root=ROOT):
    target = root / "app/src/main/assets/harness-source.zip"
    if target.parent.resolve() != target.parent or target.is_symlink():
        raise ValueError("Linked output path")
    target.parent.mkdir(parents=True, exist_ok=True)
    included = []
    with tempfile.TemporaryDirectory(dir=target.parent) as d:
        temp = Path(d) / "source.zip"
        with ZipFile(temp, "w", ZIP_DEFLATED) as archive:
            for name, f in members(root):
                archive.writestr(entry(name, bool(f.stat().st_mode & 0o111)), f.read_bytes())
                included.append(name)
            if not included:
                raise ValueError("No public source files")
            archive.writestr(entry(INVENTORY), json.dumps(included))
        with ZipFile(temp) as archive:
            if archive.testzip() is not None:
                raise ValueError("Source ZIP CRC")
        os.replace(temp, target)
    return target


if __name__ == "__main__":
    print(f"Harness public source ZIP: {bundle().stat().st_size} bytes")
