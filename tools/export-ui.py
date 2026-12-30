#!/usr/bin/env python3
"""Write the standalone, offline UI prototype to stdout or a requested file."""

import argparse
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
ENTRY = ROOT / "hoshino-harness-ui.html"


def bundle():
    page = ENTRY.read_text(encoding="utf8")
    for name in ("chat.css", "panels.css", "preview.js"):
        src = "brand/preview/" + name
        contents = (ROOT / src).read_text(encoding="utf8")
        if name.endswith(".css"):
            needle = f'<link rel="stylesheet" href="{src}">'
            tag = "style"
        else:
            needle = f'<script src="{src}"></script>'
            tag = "script"
        if page.count(needle) != 1 or "</" + tag in contents.lower():
            raise ValueError(f"Unexpected local dependency: {name}")
        page = page.replace(needle, f"<{tag}>\n{contents}</{tag}>")
    return page


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("output", nargs="?", type=Path)
    path = parser.parse_args().output
    data = bundle()
    if path is None:
        print(data, end="")
        return
    if path.resolve() == ENTRY.resolve():
        parser.error("Choose an output path apart from the source file.")
    with path.open("x", encoding="utf8") as target:
        target.write(data)


if __name__ == "__main__":
    main()
