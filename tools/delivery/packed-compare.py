#!/usr/bin/env python3
"""Compare every packed dist member to the actual Node build used for tests."""
import argparse
import hashlib
import json
from pathlib import Path
import runpy

ROOT = Path(__file__).resolve().parents[2]


def sha(raw):
    return hashlib.sha256(raw).hexdigest()


def compare(host, runtime):
    repacker = runpy.run_path(str(ROOT / "tools/repack-kernel.py"))
    prefix = repacker["PREFIX"]
    folder = runtime / prefix
    if not folder.is_dir() or folder.is_symlink():
        raise ValueError("Missing unpacked runtime")
    actual = {}
    for path in sorted(folder.rglob("*")):
        if path.is_symlink():
            raise ValueError("Unexpected link "+str(path))
        if path.is_file():
            actual[path.relative_to(runtime).as_posix()] = sha(path.read_bytes())
    expected = {k: sha(v) for k, v in repacker["collect"](host, whole=True).items()}
    a = set(actual)
    b = set(expected)
    return dict(status="PASS" if actual == expected else "DIFFERENT",
                expected=len(expected), actual=len(actual),
                missing=sorted(b-a), extra=sorted(a-b),
                changed=sorted(k for k in a & b if actual[k] != expected[k]),
                entries=actual)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("runtime", type=Path)
    parser.add_argument("output", type=Path)
    parser.add_argument("--host", type=Path, default=ROOT/"node-host/dist")
    args = parser.parse_args()
    report = compare(args.host, args.runtime)
    report["kernelTarSha256"] = json.loads(
        (ROOT/"app/src/main/assets/kernel/manifest.json").read_text())["arm64-v8a"]
    args.output.write_text(json.dumps(report, indent=2, sort_keys=True)+"\n")
    print({k: len(v) if isinstance(v, list) else v for k,v in report.items() if k != "entries"})
    raise SystemExit(int(report["status"] != "PASS"))
