#!/usr/bin/env python3
"""Compare declared JVM member descriptors for the principal Kotlin client entry points."""
import argparse
import json
from pathlib import Path
import re
import subprocess


APP = "app.hoshino.harness."
BRIDGE = "dev.hoshino.bridge."
TARGETS = [
    APP + k for k in ["core.DshHarnessClient", "core.FakeHarnessClient", "core.SessionStore",
                     "phone.AndroidPhoneScreen", "phone.PhoneController", "phone.PhoneCapsule",
                     "squad.SquadEngine", "ui.chat.ChatViewModel", "ui.chat.ChatScreenKt",
                     "audio.TuningMaster", "phone.StepRunner"]
] + [BRIDGE+k for k in ["eval.Grounding"]]


def root_classes(root):
    return [root / "app/build/tmp/kotlin-classes/arm64Debug", root / "core-bridge/build/tmp/kotlin-classes/debug"]


def members(root):
    classes = [(base / (q.replace(".", "/")+".class")) for q in TARGETS
               for base in root_classes(root) if (base / (q.replace(".", "/")+".class")).is_file()]
    model = root_classes(root)[0] / "app/hoshino/harness/ui/chat/ChatSessionModel.class"
    if model.is_file():
        classes.append(model)
    if len(classes) < len(TARGETS):
        missing = [q for q in TARGETS if not any((p / (q.replace(".", "/")+".class")).is_file() for p in root_classes(root))]
        raise ValueError("Missing classes: "+", ".join(missing))
    sigs = {}
    raw = subprocess.check_output(["javap", "-public", "-s", *classes], text=True)
    for line in raw.splitlines():
        if line.startswith("public "):
            m = re.search(r"\bclass\s+([.\w$]+)", line)
            if m:
                cls = m[1]
                sigs[cls] = set()
        elif line.startswith("  public "):
            item = line.partition("(")[0].rstrip("; ").split()[-1]
        elif "descriptor: " in line and not item.startswith(("access$", "lambda$")):
            sigs[cls].add(item+" "+line.split("descriptor: ")[1].strip())
    extra = sigs.pop(APP+"ui.chat.ChatSessionModel", None)
    if extra is not None:
        sigs[APP+"ui.chat.ChatViewModel"].update(extra)
    return sigs


def compare(left, right):
    a = members(left)
    b = members(right)
    if set(TARGETS) != set(a) or set(TARGETS) != set(b):
        raise ValueError("Incomplete descriptor data")
    rows = {}
    for key in TARGETS:
        if not a[key] or not b[key]:
            raise ValueError("Empty surface: "+key)
        rows[key] = dict(existing=len(a[key]), retained=len(a[key] & b[key]),
                         removed=sorted(a[key] - b[key]), added=sorted(b[key] - a[key]))
    return dict(status="DIFFERENT" if any(r["removed"] for r in rows.values()) else "COMPATIBLE",
                scope="JVM public descriptors, including inherited ChatSessionModel methods. Excludes compiler accessors and lambdas.",
                classes=rows)


if __name__ == "__main__":
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("baseline", type=Path)
    p.add_argument("candidate", type=Path)
    p.add_argument("report", type=Path)
    args = p.parse_args()
    data = compare(args.baseline, args.candidate)
    args.report.write_text(json.dumps(data, ensure_ascii=False, indent=2)+"\n")
    for cls, changes in data["classes"].items():
        print(cls.split(".")[-1], changes["retained"], "/", changes["existing"], [x.split(" ")[0] for x in changes["removed"]])
    raise SystemExit(int(data["status"]!="COMPATIBLE"))
