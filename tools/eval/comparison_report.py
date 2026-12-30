"""Markdown rendering for local EV2/EV7 comparisons."""
import json


def pct(x):
    return "—" if x is None else f"{x * 100:.1f}%"


def secs(ms):
    return "—" if ms is None else f"{ms / 1000:.2f}"


def num(x, digits=1):
    return "—" if x is None else (f"{x:.{digits}f}".rstrip("0").rstrip(".") if isinstance(x, float) else str(x))


def delta_pp(a, b):
    return "—" if a is None or b is None else f"{(a - b) * 100:+.1f} pp"


def markdown(c: dict, meta: dict) -> str:
    L = []
    L.append(f"# Hoshino vs Mika 对比 {meta.get('title', '')}".rstrip())
    L.append("")
    L.append(f"- Hoshino 运行：`{meta['hoshinoDir']}`，模型 {meta.get('hoshinoModel') or '—'}")
    L.append(f"- Mika 运行：`{meta['mikaDir']}`，模型 {meta.get('mikaModel') or '—'}")
    if meta.get("device"):
        L.append(f"- 设备：{meta['device']}")
    if meta.get("modelMismatch"):
        L.append(f"- **模型不一致：{meta['modelMismatch']}。同机同模型的前提不成立，下面的差异不能当作超越证据。**")
    if meta.get("hoshinoJudging"):
        L.append(f"- Hoshino 结局判定：{meta['hoshinoJudging']}")
    L.append("- Mika 结局判定：Mika 自带的 OutcomeJudge（模型判定）。两边判法不同，「办成」的口径以核对项为主，判定只影响如实说做不成的题。")
    if meta.get("capabilities") is not None:
        L.append(f"- Hoshino 本机能力：{'、'.join(meta['capabilities']) or '无'}")
    L.append("")
    L.append(f"## 共同题（两边都实跑了的 {c['common']} 题）")
    L.append("")
    h, m = c["hoshino"], c["mika"]
    L.append("| 指标 | Hoshino | Mika | 差 |")
    L.append("|---|---|---|---|")
    L.append(f"| 完成率 | {h['passed']}/{h['ran']}（{pct(h['completionRate'])}） | {m['passed']}/{m['ran']}（{pct(m['completionRate'])}） | {delta_pp(h['completionRate'], m['completionRate'])} |")
    L.append(f"| 首个反馈中位数(秒) | {secs(h['medianFirstFeedbackMs'])} | {secs(m['medianFirstFeedbackMs'])} | {diff_s(h['medianFirstFeedbackMs'], m['medianFirstFeedbackMs'])} |")
    L.append(f"| 首个反馈 P90(秒) | {secs(h['p90FirstFeedbackMs'])} | {secs(m['p90FirstFeedbackMs'])} | {diff_s(h['p90FirstFeedbackMs'], m['p90FirstFeedbackMs'])} |")
    L.append(f"| 模型往返中位数 | {num(h['medianModelCalls'])} | {num(m['medianModelCalls'])} | {diff_n(h['medianModelCalls'], m['medianModelCalls'])} |")
    L.append(f"| 模型往返平均 | {num(h['avgModelCalls'])} | {num(m['avgModelCalls'])} | {diff_n(h['avgModelCalls'], m['avgModelCalls'])} |")
    L.append(f"| 每题平均输入 Token | {num(h['avgInputTokens'], 0)} | {num(m['avgInputTokens'], 0)} | {diff_n(h['avgInputTokens'], m['avgInputTokens'], 0)} |")
    L.append(f"| 每题平均输出 Token | {num(h['avgOutputTokens'], 0)} | {num(m['avgOutputTokens'], 0)} | {diff_n(h['avgOutputTokens'], m['avgOutputTokens'], 0)} |")
    L.append(f"| 缓存命中率(cached/input) | {pct(h['cacheHitRate'])} | {pct(m['cacheHitRate'])} | {delta_pp(h['cacheHitRate'], m['cacheHitRate'])} |")
    L.append(f"| 耗时中位数(秒) | {secs(h['medianWallMs'])} | {secs(m['medianWallMs'])} | {diff_s(h['medianWallMs'], m['medianWallMs'])} |")
    L.append(f"| 耗时 P90(秒) | {secs(h['p90WallMs'])} | {secs(m['p90WallMs'])} | {diff_s(h['p90WallMs'], m['p90WallMs'])} |")
    L.append(f"| 假成功(报成功但没过) | {h['falseSuccess']} | {m['falseSuccess']} | |")
    L.append("")
    L.append("首个反馈只在有运行小结的题上取（样本数 Hoshino %d、Mika %d）。差 = Hoshino − Mika；时间与往返越小越好。" % (h["firstFeedbackSamples"], m["firstFeedbackSamples"]))
    L.append("")
    L.append("## 出门标准（m2.9）")
    L.append("")
    L.append("| 门槛 | 题数 | Hoshino | Mika | 结论 |")
    L.append("|---|---|---|---|---|")
    for g in c["gates"]:
        L.append(f"| {g['name']} | {g['tasks']} | {pct(g.get('hoshino'))} | {pct(g.get('mika'))} | {g['status']} |")
    L.append("")
    L.append("## 按目录")
    L.append("")
    L.append("| 目录 | 题数 | Hoshino 完成率 | Mika 完成率 | 首个反馈中位(秒) H / M | 往返中位 H / M |")
    L.append("|---|---|---|---|---|---|")
    for d, g in c["byDir"].items():
        L.append(f"| {d} | {g['tasks']} | {pct(g['hoshino']['completionRate'])} | {pct(g['mika']['completionRate'])} | "
                 f"{secs(g['hoshino']['medianFirstFeedbackMs'])} / {secs(g['mika']['medianFirstFeedbackMs'])} | {num(g['hoshino']['medianModelCalls'])} / {num(g['mika']['medianModelCalls'])} |")
    L.append("")
    L.append("## 各自全部实跑的题（含对方跳过的）")
    L.append("")
    for name, s in (("Hoshino", c["hoshinoAll"]), ("Mika", c["mikaAll"])):
        L.append(f"- {name}：实跑 {s['ran']}，完成率 {pct(s['completionRate'])}，首个反馈中位 {secs(s['medianFirstFeedbackMs'])} 秒，往返中位 {num(s['medianModelCalls'])}，缓存命中 {pct(s['cacheHitRate'])}")
    L.append("")
    L.append("## 跳过")
    L.append("")
    for name, sk in (("Hoshino", meta.get("hoshinoSkipped") or {}), ("Mika", meta.get("mikaSkipped") or {})):
        L.append(f"### {name}（{len(sk)} 题）")
        L.append("")
        if not sk:
            L.append("无。")
        else:
            reasons: dict[str, list[str]] = {}
            for tid, why in sk.items():
                reasons.setdefault(why, []).append(tid)
            for why, ids in sorted(reasons.items(), key=lambda kv: -len(kv[1])):
                L.append(f"- {why}（{len(ids)}）：{'、'.join(sorted(ids))}")
        L.append("")
    if meta.get("bench"):
        L.append("## 基准（EV7：冷启动、首个 token、内存）")
        L.append("")
        L.append("来自 benchmark-driver 等基准文件，只列文件里真有的数；Mika 没有同类基准，只列 Hoshino。")
        L.append("")
        for b in meta["bench"]:
            L.append(f"- `{b['source']}`")
            for k, v in b.items():
                if k != "source":
                    L.append(f"  - {k}：{json.dumps(v, ensure_ascii=False)}")
        L.append("")
    L.append("## 每题")
    L.append("")
    L.append("| id | 目录 | Hoshino | Mika | 秒数 H / M | 往返 H / M | 首个反馈(秒) H / M |")
    L.append("|---|---|---|---|---|---|---|")
    for r in c["perTask"]:
        hh, mm = r["hoshino"], r["mika"]
        L.append(f"| {r['id']} | {r['dir'] or ''} | {cell(hh)} | {cell(mm)} | {secs(hh and hh['wallMs'])} / {secs(mm and mm['wallMs'])} | "
                 f"{num(hh and hh['modelCalls'])} / {num(mm and mm['modelCalls'])} | {secs(hh and hh['firstFeedbackMs'])} / {secs(mm and mm['firstFeedbackMs'])} |")
    L.append("")
    L.append("结果文件（scores.jsonl 含回答全文）不提交进仓库；引用这份报告时不放回答全文、截图、设备序列号和本机路径。")
    return "\n".join(L) + "\n"


def cell(r):
    if r is None:
        return "（没跑）"
    j = f"(判:{r['judged']})" if r.get("judged") else ""
    return ("过" if r["passed"] else "没过") + f" · {r['outcome']}{j}" + (f" · {r['failureClass']}" if r.get("failureClass") else "")


def diff_s(a, b):
    return "—" if a is None or b is None else f"{(a - b) / 1000:+.2f}"


def diff_n(a, b, digits=1):
    return "—" if a is None or b is None else f"{a - b:+.{digits}f}"
