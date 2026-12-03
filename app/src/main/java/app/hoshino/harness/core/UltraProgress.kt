package app.hoshino.harness.core

import org.json.JSONObject

/**
 * m2.32：内核 subagent_batch 经桥 subagent-progress 推来的子代理进度 → [HarnessEvent.SubagentsUpdated]。
 * 条目 id = "ultra:" + 父工具调用的本地步骤 id：步骤流据此把这一步换成「子代理组」（StepRules.entries 去掉重复的工具步）。
 */
object UltraProgress {
    const val PREFIX = "ultra:"
    fun event(sessionId: String, toolItemId: String, body: JSONObject): HarnessEvent.SubagentsUpdated {
        val rows = body.optJSONArray("tasks")
        val tasks = (0 until (rows?.length() ?: 0)).map { i -> task(rows!!.getJSONObject(i)) }
        return HarnessEvent.SubagentsUpdated(sessionId, PREFIX + toolItemId, body.optString("title", "Ultra · 子代理"), false, tasks)
    }

    fun status(v: String): TaskStatus = when (v) { "running" -> TaskStatus.Running; "done" -> TaskStatus.Done; "failed" -> TaskStatus.Failed; else -> TaskStatus.Pending }

    fun task(o: JSONObject): SubTask {
        val steps = o.optJSONArray("steps")
        val list = (0 until (steps?.length() ?: 0)).map { j ->
            val s = steps!!.getJSONObject(j)
            SubStep(s.optString("id"), s.optString("name"), s.optString("args"), status(s.optString("state")), s.optLong("startedAt"), s.optLong("ms"))
        }
        val st = status(o.optString("status"))
        val tokens = o.optJSONObject("tokens")
        val doneSteps = list.count { it.status != TaskStatus.Running }
        return SubTask(
            id = o.optString("id"), title = o.optString("name"), agent = "子代理", status = st,
            progress = when (st) { TaskStatus.Done, TaskStatus.Failed -> 1f; TaskStatus.Pending -> 0f; else -> if (list.isEmpty()) 0.1f else (doneSteps.toFloat() / (list.size + 1)).coerceIn(0.1f, 0.95f) },
            steps = list, durationMs = o.optLong("durationMs"), startedAt = o.optLong("startedAt"),
            tokensIn = tokens?.optInt("input") ?: 0, tokensOut = tokens?.optInt("output") ?: 0,
            effort = o.optString("effort"), error = o.optString("error"),
        )
    }
}
