#!/usr/bin/env python3
"""EV2/EV7 对比报告：同机同模型下 Hoshino 与 Mika 各跑一遍题集后，读两边评测器的输出，写一份中文对比报告。

两边的评测器输出同一种格式（Hoshino 的 EvalReport / EvalRunTest 照抄 Mika）：
  <运行目录>/scores.jsonl   每题一行：id、passed、outcome、judged、wallMs、modelCalls、inputTokens、cachedTokens、outputTokens、metrics{firstFeedbackMs…}
  <运行目录>/summary.md     含「模型:」一行与「## 跳过」一节
  <运行目录>/run.json       （只有 Hoshino 有）运行元数据：模型、设备、能力、结局判定方式、跳过原因

指标（与 m2.9 出门标准、mika-gap.md §5 的口径一致）：
  完成率   = 通过题数 / 实跑题数（Mika 的「办成率」）；主比较只在两边都实跑了的「共同题」上算，免得跳过的题拉偏
  首个反馈 = metrics.firstFeedbackMs 的中位数 / P90（只在有这一项的题上取）
  模型往返 = modelCalls 中位数 / 平均
  Token    = 每题平均输入 / 输出；缓存命中率 = Σcached / Σinput
  耗时     = wallMs 中位数 / P90

只读文件、只写报告；不联网。用法：
  python3 tools/eval/compare.py --hoshino <目录> --mika <目录> [--tasks eval/tasks] [--bench <基准 JSON> …] [--out <目录>]
"""
from __future__ import annotations

import argparse
import importlib.util
import json
import math
import re
import statistics
import sys
from pathlib import Path


def _renderer():
    # Tests and dual-run load compare.py by path. Resolve its sibling exactly
    # without inserting the checkout at the front of sys.path.
    path = Path(__file__).resolve().with_name("comparison_report.py")
    spec = importlib.util.spec_from_file_location("_hoshino_comparison_report", path)
    if spec is None or spec.loader is None:
        raise ImportError(str(path))
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


_format = _renderer()
pct, secs, num, delta_pp = _format.pct, _format.secs, _format.num, _format.delta_pp
markdown, cell, diff_s, diff_n = _format.markdown, _format.cell, _format.diff_s, _format.diff_n

ROOT = Path(__file__).resolve().parents[2]
SYSTEM_ACTION_CAPS = {"alarm", "calendar"}


# ---------------- 读取 ----------------

def read_scores(run_dir: Path) -> list[dict]:
    f = run_dir / "scores.jsonl"
    if not f.is_file():
        raise SystemExit(f"缺少 {f}")
    rows = []
    for n, line in enumerate(f.read_text(encoding="utf-8").splitlines(), 1):
        if not line.strip():
            continue
        try:
            rows.append(json.loads(line))
        except json.JSONDecodeError as e:
            raise SystemExit(f"{f}:{n} 不是 JSON：{e}")
    # 同一题跑了多次（续跑）时取最后一次
    return list({r["id"]: r for r in rows}.values())


def read_summary(run_dir: Path) -> dict:
    f = run_dir / "summary.md"
    text = f.read_text(encoding="utf-8") if f.is_file() else ""
    model = re.search(r"^模型[:：]([^;；\n]+)", text, re.M)
    skipped = {}
    sec = re.search(r"^## 跳过\s*\n(.*?)(?=^## |\Z)", text, re.M | re.S)
    if sec:
        for m in re.finditer(r"^- ([^:：\n]+)[:：](.*)$", sec.group(1), re.M):
            skipped[m.group(1).strip()] = m.group(2).strip()
    judging = re.search(r"^结局判定[:：](.*)$", text, re.M)
    return {"model": model.group(1).strip() if model else None, "skipped": skipped, "judging": judging.group(1).strip() if judging else None}


def read_meta(run_dir: Path) -> dict:
    f = run_dir / "run.json"
    return json.loads(f.read_text(encoding="utf-8")) if f.is_file() else {}


def read_tasks(tasks_dir: Path) -> dict[str, dict]:
    """id → {dir, category, partition, caps}；dir 是相对 tasks/ 的目录（read/system、write、web……）。"""
    out = {}
    if not tasks_dir.is_dir():
        return out
    for f in sorted(tasks_dir.rglob("*.json")):
        t = json.loads(f.read_text(encoding="utf-8"))
        caps = set()
        for s in t.get("apps", []) + t.get("requires", []):
            m = re.match(r"^\{app:([a-z]+)\}$", s) or re.match(r"^app:([a-z]+)$", s)
            if m:
                caps.add(m.group(1))
        out[t["id"]] = {"dir": f.parent.relative_to(tasks_dir).as_posix(), "category": t.get("category"), "partition": t.get("partition"), "caps": sorted(caps)}
    return out


# ---------------- 统计 ----------------

def median(xs):
    xs = [x for x in xs if x is not None]
    return statistics.median(xs) if xs else None


def p90(xs):
    """最近秩法：排序后第 ceil(0.9n) 个（与 EvalReport.p90 / RunStats.p90 相同）。"""
    xs = sorted(x for x in xs if x is not None)
    return xs[math.ceil(0.9 * len(xs)) - 1] if xs else None


def first_feedback(row: dict):
    m = row.get("metrics") or {}
    v = m.get("firstFeedbackMs")
    return v if isinstance(v, (int, float)) else None


def summarize(rows: list[dict]) -> dict:
    n = len(rows)
    passed = sum(1 for r in rows if r.get("passed"))
    inp = sum(r.get("inputTokens") or 0 for r in rows)
    cached = sum(r.get("cachedTokens") or 0 for r in rows)
    out = sum(r.get("outputTokens") or 0 for r in rows)
    calls = [r.get("modelCalls") for r in rows if r.get("modelCalls") is not None]
    return {
        "ran": n,
        "passed": passed,
        "completionRate": passed / n if n else None,
        "medianFirstFeedbackMs": median([first_feedback(r) for r in rows]),
        "p90FirstFeedbackMs": p90([first_feedback(r) for r in rows]),
        "firstFeedbackSamples": sum(1 for r in rows if first_feedback(r) is not None),
        "medianModelCalls": median(calls),
        "avgModelCalls": (sum(calls) / len(calls)) if calls else None,
        "avgInputTokens": inp / n if n else None,
        "avgOutputTokens": out / n if n else None,
        "inputTokens": inp,
        "cachedTokens": cached,
        "outputTokens": out,
        "cacheHitRate": cached / inp if inp else None,
        "medianWallMs": median([r.get("wallMs") for r in rows]),
        "p90WallMs": p90([r.get("wallMs") for r in rows]),
        "falseSuccess": sum(1 for r in rows if r.get("falseSuccess")),
    }


def compare(hoshino: list[dict], mika: list[dict], tasks: dict[str, dict]) -> dict:
    h = {r["id"]: r for r in hoshino}
    m = {r["id"]: r for r in mika}
    common = sorted(set(h) & set(m))
    groups: dict[str, list[str]] = {}
    for tid in common:
        info = tasks.get(tid, {})
        groups.setdefault(info.get("dir") or "(未知目录)", []).append(tid)
    by_dir = {d: {"tasks": len(ids), "hoshino": summarize([h[i] for i in ids]), "mika": summarize([m[i] for i in ids])} for d, ids in sorted(groups.items())}

    def gate(name, ids, margin_pp):
        if not ids:
            return {"name": name, "status": "无数据", "tasks": 0}
        hs, ms = summarize([h[i] for i in ids]), summarize([m[i] for i in ids])
        need = ms["completionRate"] - margin_pp / 100
        ok = hs["completionRate"] + 1e-9 >= need
        return {"name": name, "status": "达成" if ok else "未达成", "tasks": len(ids), "hoshino": hs["completionRate"], "mika": ms["completionRate"], "needAtLeast": max(0.0, need)}

    read_system = [i for i in common if tasks.get(i, {}).get("dir") == "read/system"]
    write = [i for i in common if tasks.get(i, {}).get("dir") == "write"]
    system_actions = [i for i in write if set(tasks.get(i, {}).get("caps", [])) & SYSTEM_ACTION_CAPS]
    per_task = []
    for tid in sorted(set(h) | set(m)):
        per_task.append({"id": tid, "dir": tasks.get(tid, {}).get("dir"), "hoshino": slim(h.get(tid)), "mika": slim(m.get(tid))})
    return {
        "common": len(common),
        "onlyHoshino": sorted(set(h) - set(m)),
        "onlyMika": sorted(set(m) - set(h)),
        "hoshino": summarize([h[i] for i in common]),
        "mika": summarize([m[i] for i in common]),
        "hoshinoAll": summarize(hoshino),
        "mikaAll": summarize(mika),
        "byDir": by_dir,
        "gates": [
            gate("read/system 完成率 ≥ Mika − 10 个百分点", read_system, 10),
            gate("write 完成率 ≥ Mika − 10 个百分点", write, 10),
            gate("系统动作类（闹钟/日程）完成率 ≥ Mika", system_actions, 0),
        ],
        "perTask": per_task,
    }


def slim(r: dict | None):
    if r is None:
        return None
    return {"passed": bool(r.get("passed")), "outcome": r.get("outcome"), "judged": r.get("judged"), "failureClass": r.get("failureClass"),
            "wallMs": r.get("wallMs"), "modelCalls": r.get("modelCalls"), "firstFeedbackMs": first_feedback(r),
            "inputTokens": r.get("inputTokens"), "cachedTokens": r.get("cachedTokens"), "outputTokens": r.get("outputTokens")}


# ---------------- 基准（EV7） ----------------

def read_bench(path: Path) -> dict:
    """benchmark-driver 的 m0-metrics.json 形状（startup.samples、各进程 PSS）或任意已有的 *-metrics.json；只取真有的数，没有的不编。"""
    d = json.loads(path.read_text(encoding="utf-8"))
    out = {"source": path.name}
    st = d.get("startup") or {}
    samples = st.get("samples") or []
    if samples:
        out["coldStartSamples"] = len(samples)
        out["iconToReadyMedianMs"] = median([s.get("iconToReadyMs") for s in samples])
        out["iconToFirstTokenMedianMs"] = median([s.get("iconToFirstTokenMs") for s in samples])
        for phase in ("idle", "streaming"):
            kinds: dict[str, list] = {}
            for s in samples:
                for p in s.get(phase) or []:
                    kinds.setdefault(p.get("kind"), []).append(p.get("pssKb"))
            if kinds:
                out[f"{phase}PssKbMedian"] = {k: median(v) for k, v in sorted(kinds.items())}
    for k in ("coldStartToInputMs", "kernelReadyMs", "idleMemory", "runningMemory", "apkBytes", "measurementAbi", "measurementApi", "measurementIsEmulator", "recordedAt", "version"):
        if k in d and d[k] is not None:
            out[k] = d[k]
    return out


# ---------------- 报告 ----------------

def model_id(s: str | None) -> str | None:
    """「provider/model」或「model」→ 模型 id（比较时不管服务商的名字）。"""
    if not s:
        return None
    return s.strip().split("/")[-1].strip().lower()


def run(argv=None) -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--hoshino", required=True, type=Path)
    ap.add_argument("--mika", required=True, type=Path)
    ap.add_argument("--tasks", type=Path, default=ROOT / "eval" / "tasks")
    ap.add_argument("--bench", type=Path, action="append", default=[])
    ap.add_argument("--out", type=Path)
    ap.add_argument("--title", default="")
    ap.add_argument("--device", default="")
    ap.add_argument("--allow-model-mismatch", action="store_true", help="两边模型不同也出报告（报告里醒目标注）")
    a = ap.parse_args(argv)
    hs, ms = read_scores(a.hoshino), read_scores(a.mika)
    hsum, msum, hmeta = read_summary(a.hoshino), read_summary(a.mika), read_meta(a.hoshino)
    hmodel = hmeta.get("model") or hsum["model"]
    mmodel = msum["model"]
    mismatch = None
    if model_id(hmodel) and model_id(mmodel) and model_id(hmodel) != model_id(mmodel):
        mismatch = f"Hoshino {hmodel} ≠ Mika {mmodel}"
        if not a.allow_model_mismatch:
            print(f"模型不一致：{mismatch}（加 --allow-model-mismatch 仍出报告）", file=sys.stderr)
            return 2
    hskipped = {s["id"]: s["reason"] for s in hmeta.get("skipped", [])} or hsum["skipped"]
    c = compare(hs, ms, read_tasks(a.tasks))
    meta = {
        "title": a.title, "hoshinoDir": a.hoshino.name, "mikaDir": a.mika.name, "hoshinoModel": hmodel, "mikaModel": mmodel,
        "modelMismatch": mismatch, "hoshinoJudging": hmeta.get("judging") or hsum["judging"], "capabilities": hmeta.get("capabilities"),
        "device": a.device or hmeta.get("device"), "hoshinoSkipped": hskipped, "mikaSkipped": msum["skipped"],
        "bench": [read_bench(p) for p in a.bench],
    }
    out = a.out or a.hoshino.parent
    out.mkdir(parents=True, exist_ok=True)
    (out / "compare.md").write_text(markdown(c, meta), encoding="utf-8")
    (out / "compare.json").write_text(json.dumps({"meta": meta, **c}, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(f"写好 {out / 'compare.md'}：共同题 {c['common']}，Hoshino {pct(c['hoshino']['completionRate'])} vs Mika {pct(c['mika']['completionRate'])}")
    return 0


if __name__ == "__main__":
    sys.exit(run())
