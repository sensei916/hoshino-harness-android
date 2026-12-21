"""Summarise numeric host traces locally. Do not equate dispatch with a hit."""
import argparse
import json
import math
from pathlib import Path
from statistics import mean

def stats(ns):
    if not ns:
        return {"n": 0}
    ms = sorted(x / 1_000_000 for x in ns)
    return {"n": len(ms), "mean_ms": mean(ms), **{
        f"p{p}_ms": ms[math.ceil(p * len(ms) / 100) - 1] for p in (50, 90, 95)
    }}

def report(doc):
    if doc.get("source") == "frame_commit_proxy":
        values = doc["reaction_ns"]
        if doc["window_ms"] != 60000 or len(values) != doc["hit"] or any(x < 0 for x in values):
            raise ValueError("bad fixture round")
        return {"clock": "frame_commit_proxy", "reaction": stats(values),
                **{k: doc[k] for k in ("hit", "miss", "early", "unfinished")}}
    if doc["schema"] != "hoshino-phone-realtime/1" or doc["clock"] != "elapsedRealtimeNanos":
        raise ValueError("unknown trace")
    starts, pending, calls, elapsed = {}, {}, [], []
    previous = -1
    for batch, phase, stamp in doc["marks"]:
        if stamp < previous:
            raise ValueError("out of order")
        previous = stamp
        if phase == "START":
            starts[batch] = stamp
        elif phase == "RESULT" and batch in starts:
            elapsed.append(stamp - starts.pop(batch))
        elif phase == "DISPATCH":
            pending[batch] = stamp
        elif phase == "DRAINED" and batch in pending:
            calls.append(stamp - pending.pop(batch))
    return {"clock": doc["clock"], "completed_call_including_review": stats(elapsed),
            "node_call": stats(calls), "incomplete": len(starts), "in_flight": len(pending)}

if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("path", type=Path)
    print(json.dumps(report(json.loads(parser.parse_args().path.read_text())), indent=2))
