// Portions derived from Mika (https://github.com/wangzan101/mika), Copyright 2026 wangzan101, Apache-2.0. Modified by Hoshino Harness contributors.
package app.hoshino.harness.eval

import app.hoshino.harness.core.Hoshino
import dev.hoshino.bridge.eval.Check
import dev.hoshino.bridge.eval.Checks
import dev.hoshino.bridge.eval.DshRunFacts
import dev.hoshino.bridge.eval.EvalTask
import dev.hoshino.bridge.eval.Observed
import dev.hoshino.bridge.eval.Scoring
import dev.hoshino.bridge.metrics.DshEvent
import dev.hoshino.bridge.metrics.RunMetrics

/** 一题结束后：按这一轮的会话日志和结束后的探针整理出观察到的事实。打分只看它。 */
internal fun observeEvaluation(
    task: EvalTask, events: List<DshEvent>?, metrics: RunMetrics?, timedOut: Boolean, tookOver: Boolean, wallMs: Long, approvals: Int, probes: EvalProbes,
): Observed {
    if (events == null) return evaluationFailure("找不到这一轮的会话日志").copy(wallMs = wallMs, approvals = approvals)
    val reason = DshRunFacts.endReason(events)
    val kind = reason?.optString("kind")
    val answer = DshRunFacts.answer(events)
    val outcome = when {
        timedOut -> "timeout"
        tookOver -> "takeover"
        kind == "completed" -> "succeeded"
        kind == "aborted" || kind == "interrupted" -> "cancelled"
        else -> "failed"
    }
    val screenHas = mutableMapOf<String, Boolean>()
    val webHas = mutableMapOf<String, Boolean>()
    val after = mutableMapOf<String, String>()
    for (c in task.checks) when (c) {
        is Check.ScreenHas -> screenHas[Checks.screenKey(c)] = runCatching { probes.screenHas(c.packageName, c.text, c.deepLink) }.getOrDefault(false)
        is Check.WebHas -> webHas[Checks.webKey(c)] = runCatching { probes.webHas(c.url, c.text) }.getOrDefault(false)
        is Check.ProbeEquals -> after[c.probe] = runCatching { probes.run(c.probe) }.getOrDefault("")
        else -> Unit
    }
    val m = metrics
    return Observed(
        outcome = outcome,
        answer = answer,
        evidence = DshRunFacts.evidence(events),
        confirmation = null, // Hoshino 还没有确认卡片（AP5）
        screenHas = screenHas,
        probes = after,
        steps = events.filter { it.type == "tool/call" }.mapNotNull { it.step }.distinct().size,
        wallMs = wallMs,
        inputTokens = m?.inputTokens ?: 0,
        outputTokens = m?.outputTokens ?: 0,
        cachedTokens = m?.cachedTokens ?: 0,
        failReason = if (timedOut || tookOver) null else DshRunFacts.failReason(reason),
        goal = task.goal,
        modelCalls = m?.modelCalls ?: 0,
        modelMs = m?.modelMs ?: 0,
        toolMs = m?.toolMs ?: 0,
        webHas = webHas,
        takeoverBarrier = DshRunFacts.takeoverBarrier(events),
        askedUser = DshRunFacts.askedUser(events),
        today = java.time.LocalDate.now(),
        judged = if (outcome == "succeeded") DshRunFacts.judgeFromText(answer) else null,
        metrics = m?.copy(judged = if (outcome == "succeeded") DshRunFacts.judgeFromText(answer) else null),
        approvals = approvals,
    )
}

internal fun evaluationFailure(why: String) = Observed("failed", "", emptyList(), null, emptyMap(), emptyMap(), 0, 0, 0, 0, 0, Scoring.HARNESS_PREFIX + why)
