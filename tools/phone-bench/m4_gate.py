#!/usr/bin/env python3
"""Recompute M4 step percentiles on complete instrumented Settings plans. Never issue ADB commands."""
from argparse import ArgumentParser
from hashlib import sha256
from pathlib import Path
from math import ceil
import json

PLAN = ("open_app scroll scroll scroll scroll tap scroll back tap back "
        "tap scroll scroll back tap back scroll scroll tap back").split()


def stats(samples):
    ordered = sorted(samples)
    at = lambda pct: ordered[ceil(len(ordered) * pct / 100) - 1]
    return dict(n=len(ordered), p50=at(50), p95=at(95), p99=at(99), maxMs=ordered[-1])


def require(ok, label):
    if not ok:
        raise ValueError(label)


def assess(report, build):
    require(report["app"]["version_code"] == build, "versionCode mismatch")
    require(report["app"]["package"] in ("dev.hoshino.app","dev.hoshino.app.m4"), "Unknown application")
    case = report["hoshino"]["settings_20"]
    require(not case.get("error"), "Settings sequence incomplete")
    require(case["steps_in_plan"] == len(PLAN), "Changed plan")
    rounds = case["rounds"]
    require(len(rounds) >= 3, "Need at least three full Settings rounds")
    require(all(r.get("completed") is True and r["timed_steps"] == 20 for r in rounds), "Missed round")
    measurements = case["measurements"]
    require(len(measurements) == len(rounds)*20, "Missing measurements")
    for i, row in enumerate(measurements):
        require(row["index"] == i % 20 and row["kind"] == PLAN[i % 20], "Action sequence mismatch")
        require(row["ok"] is True, "Failed step")
        require(type(row["total"]) is int and row["total"] >= 0, "Invalid time")
    allsteps = stats([r["total"] for r in measurements])
    claimed = case["per_step"]["total"]
    require(all(claimed[k] == allsteps[k] for k in ("n", "p50", "p95")), "Digest differs from samples")
    passed = allsteps["p50"] <= 180 and allsteps["p95"] <= 276
    return dict(status="PASS" if passed else "FAIL", versionCode=build, unit="ms",
                scope="Instrumented Settings plan. Includes launches. StepRunner phase counters only.",
                limits=dict(p50=180,p95=276), steps=allsteps, rounds=len(rounds),
                byKind={k: stats([r["total"] for r in measurements if r["kind"] == k]) for k in sorted(set(PLAN))})


if __name__ == "__main__":
    parser=ArgumentParser(description=__doc__)
    parser.add_argument("report", type=Path)
    parser.add_argument("--build", type=int, default=297)
    args=parser.parse_args()
    raw=args.report.read_bytes()
    try:
        verdict=assess(json.loads(raw), args.build)
    except (TypeError, KeyError, IndexError, ValueError) as err:
        verdict=dict(status="INVALID", reason=str(err))
    verdict["inputSha256"]=sha256(raw).hexdigest()
    print(json.dumps(verdict, indent=2, ensure_ascii=False))
    raise SystemExit(0 if verdict['status']=="PASS" else 1)
