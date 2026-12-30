#!/usr/bin/env python3
"""Exact comparisons for native screenshots. Missing or different files fail the comparison."""
import argparse
import hashlib
import json
from pathlib import Path

from PIL import Image, ImageChops


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def inventory(base):
    if not base.is_dir() or base.is_symlink():
        raise ValueError("Expected a screenshot directory")
    result = {}
    for image in sorted(base.rglob("*.png")):
        if image.resolve() != image.absolute() or not image.is_file():
            raise ValueError("Unexpected linked screenshot")
        result[image.relative_to(base).as_posix()] = image
    if not result:
        raise ValueError("No screenshots found")
    return result


def compare(a, b):
    before, after = digest(a), digest(b)
    with Image.open(a) as left, Image.open(b) as right:
        if left.format != "PNG" or right.format != "PNG":
            raise ValueError("Expected PNG images")
        row = dict(before=before, after=after, size=left.size)
        if left.size != right.size:
            return dict(row, result="RESIZED", newSize=right.size)
        left.load()
        if before == after:
            return dict(row, result="IDENTICAL", changed=0)
        diff = ImageChops.difference(left.convert("RGBA"), right.convert("RGBA"))
        red, green, blue, alpha = diff.split()
        changes = ImageChops.lighter(ImageChops.lighter(red, green), ImageChops.lighter(blue, alpha))
        count = sum(changes.histogram()[1:])
        return dict(row, result="DIFFERENT" if count else "SAME_PIXELS",
                    changed=count, bounds=changes.getbbox(), maxChannelDelta=changes.getextrema()[1])


def report(before, after):
    previous, current = inventory(before), inventory(after)
    matches = {}
    for name in sorted(previous.keys() & current.keys()):
        matches[name] = compare(previous[name], current[name])
    missing = sorted(previous.keys() - current.keys())
    extra = sorted(current.keys() - previous.keys())
    changed = [key for key, row in matches.items() if row.get("changed") != 0]
    return dict(before=len(previous), after=len(current), compared=len(matches), missing=missing,
                extra=extra, changed=changed, samePixels=len(matches)-len(changed), results=matches,
                status="DIFFERENT" if missing or extra or changed else "IDENTICAL")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("before", type=Path)
    parser.add_argument("after", type=Path)
    parser.add_argument("report", type=Path)
    args = parser.parse_args()
    data = report(args.before.resolve(), args.after.resolve())
    args.report.write_text(json.dumps(data, ensure_ascii=False, indent=2)+"\n")
    print({k: len(v) if isinstance(v, list) else v for k, v in data.items() if k != "results"})
    return int(data["status"] != "IDENTICAL")


if __name__ == "__main__":
    raise SystemExit(main())
