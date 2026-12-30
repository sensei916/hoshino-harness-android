#!/usr/bin/env python3
"""Verify maintained source lengths and separately identify untouched upstream inputs."""
from __future__ import annotations

import argparse
import hashlib
import json
import subprocess
from pathlib import Path, PurePosixPath

ROOT = Path(__file__).resolve().parents[1]
PINS = Path(__file__).with_name("original-long-vendor.json")
LIMIT = 350
EXTENSIONS = frozenset(
    ".mjs .cjs .js .ts .jsx .tsx .kt .kts .java .cpp .cc .c .h .hpp "
    ".py .rb .sh .bash .ps1 .gradle .rs .go .css .html .aidl".split()
)


def paths(root):
    if (root / ".git").exists():
        rows = subprocess.check_output(["git", "ls-files", "-z"], cwd=root).decode().split("\0")
        return sorted(r for r in rows if r)
    manifest = root / ".hoshino-source-manifest.json"
    if not manifest.is_file():
        raise ValueError("Expected a checkout or a packaged source manifest")
    return json.loads(manifest.read_text(encoding="utf-8"))


def inspect(root, files, pins):
    if not files or len(files) != len(set(files)):
        raise ValueError("Missing or duplicate input paths")
    checked = 0
    original = []
    oversize = []
    changed = []
    for name in sorted(files):
        rel = PurePosixPath(name)
        if rel.is_absolute() or ".." in rel.parts or "\\" in name or str(rel) != name:
            raise ValueError("Invalid manifest path")
        if rel.suffix.lower() not in EXTENSIONS:
            continue
        target = root.joinpath(*rel.parts)
        if target.resolve() != target or not target.is_file():
            raise ValueError(f"Not an ordinary tracked file: {name}")
        raw = target.read_bytes()
        if b"\0" in raw:
            raise ValueError(f"Binary content at a source path: {name}")
        count = len(raw.splitlines())
        checked += 1
        if name in pins:
            fingerprint = hashlib.sha256(raw).hexdigest()
            if fingerprint == pins[name]:
                original.append(dict(path=name, lines=count, sha256=fingerprint))
                continue
            changed.append(name)
        if count > LIMIT:
            oversize.append(dict(path=name, lines=count))
    if not checked:
        raise ValueError("No source files found")
    missing = sorted(set(pins) - set(files))
    all_within_limit = not oversize and not any(x["lines"] > LIMIT for x in original)
    return dict(limit=LIMIT, scanned=checked, maintained=checked-len(original),
                maintainedOverLimit=oversize, originalOverLimit=original,
                alteredUpstream=changed, missingUpstream=missing,
                allSourcesWithinLimit=all_within_limit,
                maintainedAndPinnedPass=not (oversize or changed or missing))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--strict-all", action="store_true",
                        help="Also fail on unchanged third-party sources above the limit.")
    args = parser.parse_args()
    report = inspect(ROOT, paths(ROOT), json.loads(PINS.read_text())["files"])
    print(json.dumps(report, ensure_ascii=False, indent=2))
    passed = report["maintainedAndPinnedPass"] and (
        not args.strict_all or report["allSourcesWithinLimit"])
    return 0 if passed else 1


if __name__ == "__main__":
    raise SystemExit(main())
