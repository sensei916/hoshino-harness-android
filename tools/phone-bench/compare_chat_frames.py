"""Compare paired, real Android HWUI framestats captures offline; never emits a release verdict."""
import argparse
import csv
import hashlib
import json
import re
from pathlib import Path
from statistics import median

from benchstats import percentile

PROFILE = "---PROFILEDATA---"
FIELDS = ("Flags", "IntendedVsync", "FrameDeadline", "FrameCompleted")
MAX_INT64 = (1 << 63) - 1
MIN_FRAMES = 30
MAX_CAPTURE = 4 * 1024 * 1024
WINDOW_SUFFIX = re.compile(r"/[A-Za-z0-9_.$]+@[0-9a-f]+ \(visibility=\d+\)$", re.I)


def blocks(text):
    """Yield (Window label, CSV lines) without guessing which app window was exercised."""
    window = None
    chunk = None
    for line in text.splitlines():
        line = line.strip()
        if line == PROFILE:
            if chunk is None:
                chunk = []
            else:
                yield window, chunk
                chunk = None
        elif chunk is not None:
            if line:
                chunk.append(line)
        elif line.startswith("Window:"):
            window = line.removeprefix("Window:").strip()
        elif title := WINDOW_SUFFIX.search(line):
            # AOSP WindowManagerGlobal prints a stable window title followed by a per-instance class/hash.
            window = line[:title.start()].strip()
    if chunk is not None:
        raise ValueError("Unclosed framestats profile block")


def frame_metrics(text, expected_window):
    matches = [lines for window, lines in blocks(text) if window == expected_window and lines]
    if len(matches) != 1:
        raise ValueError("Expected exactly one nonempty profile block for the specified chat window")
    rows = list(csv.reader(matches[0]))
    header = [x.strip() for x in rows[0]]
    if any(header.count(name) != 1 for name in FIELDS):
        raise ValueError("Capture lacks required per-frame deadline or timestamp columns")
    indexes = [header.index(name) for name in FIELDS]
    frames = []
    omitted = 0
    for row in rows[1:]:
        if len(row) != len(header):
            raise ValueError("Malformed or truncated frame row")
        try:
            flags, start, deadline, end = (int(row[i]) for i in indexes)
        except ValueError as exc:
            raise ValueError("Malformed frame timestamp") from exc
        # Flagged frames include special render modes; default and sentinel timestamps aren't samples.
        if flags or not 0 < start < deadline < MAX_INT64 or not start < end < MAX_INT64:
            omitted += 1
            continue
        frames.append((end - start, end > deadline))
    if len(frames) < MIN_FRAMES:
        raise ValueError(f"Need at least {MIN_FRAMES} normal frames per capture; found {len(frames)}")
    return {
        "frames": len(frames), "omitted": omitted,
        "p95_ms": round(percentile([duration for duration, _ in frames], 95) / 1_000_000, 3),
        "deadline_miss_percent": round(100 * sum(missed for _, missed in frames) / len(frames), 3),
    }


def environment(row):
    if not isinstance(row, dict):
        raise ValueError("Missing device/environment information")
    label, build, hz = row.get("device"), row.get("os_build"), row.get("refresh_hz")
    if any(not isinstance(v, str) or not v.strip() for v in (label, build)):
        raise ValueError("Device and OS build labels are required")
    if type(hz) not in (int, float) or not 30 <= hz <= 300:
        raise ValueError("Resolved display refresh rate is required")
    return (label, build, hz)


def compare(manifest, parent):
    if not isinstance(manifest, dict) or type(manifest.get("format")) is not int or manifest["format"] != 1:
        raise ValueError("Expected comparison manifest format 1")
    window = manifest.get("window")
    scenario = manifest.get("scenario")
    if not isinstance(window, str) or not window or not isinstance(scenario, str) or not scenario:
        raise ValueError("Specify a scenario and exact window label")
    before, after = (manifest.get(k) for k in ("baseline", "candidate"))
    if environment(before) != environment(after):
        raise ValueError("Device, OS build and refresh rate must match")
    old, new = (v.get("version_code") for v in (before, after))
    if type(old) is not int or type(new) is not int or not 0 < old < new:
        raise ValueError("Use a newer candidate version code")
    pairs = (before.get("captures"), after.get("captures"))
    if any(not isinstance(c, list) or not 3 <= len(c) <= 12 for c in pairs) or len(pairs[0]) != len(pairs[1]):
        raise ValueError("Use 3–12 equally paired captures per build")
    fingerprints = set()

    def read_group(paths):
        result = []
        for name in paths:
            if not isinstance(name, str) or not name.strip():
                raise ValueError("Each capture needs a file path")
            path = (parent / name).resolve()
            if not path.is_relative_to(parent.resolve()):
                raise ValueError("Capture must be stored beside or under the comparison manifest")
            with path.open("rb") as f:
                data = f.read(MAX_CAPTURE + 1)
            if len(data) > MAX_CAPTURE:
                raise ValueError("Framestats file exceeds capture size limit")
            digest = hashlib.sha256(data).digest()
            if digest in fingerprints:
                raise ValueError("A capture is reused; collect an independent run for each trial")
            fingerprints.add(digest)
            result.append(frame_metrics(data.decode("utf-8"), window))
        return result

    b, c = map(read_group, pairs)
    keys = ("p95_ms", "deadline_miss_percent")
    return {
        "scenario": scenario,
        "refresh_hz": environment(before)[2],
        "baseline_version_code": old, "candidate_version_code": new,
        "baseline": b, "candidate": c,
        "median_paired_delta_candidate_minus_baseline": {
            key: round(median(right[key] - left[key] for left, right in zip(b, c)), 3)
            for key in keys
        },
        "scope": "HWUI rendering only; not presentation, end-to-end input latency, or a release verdict",
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("manifest", type=Path)
    args = parser.parse_args()
    try:
        evidence = compare(json.loads(args.manifest.read_text()), args.manifest.parent)
    except (OSError, ValueError) as exc:
        parser.exit(1, f"Cannot compare chat frames: {exc}\n")
    print(json.dumps(evidence, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
