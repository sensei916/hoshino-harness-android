package app.hoshino.harness.core

import org.json.JSONObject

/** Refresh only recorded reasoning capabilities. User overrides, limits and visual preferences survive. */
internal fun refreshedReasoning(current: ModelInfo, row: JSONObject): ModelInfo {
    val list = row.optJSONArray("reasoningLevels")
    val levels = list?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: current.reasoningLevels
    val native = when {
        !current.reasoningAuto -> current.reasoning
        row.opt("reasoning") is Boolean -> row.getBoolean("reasoning")
        list != null -> levels.isNotEmpty()
        else -> current.reasoning
    }
    return current.copy(reasoning = native, reasoningLevels = levels)
}

/** The user tapped refresh. Merge by id so an in-flight refresh does not undo unrelated edits. */
internal fun mergeRefreshedModels(current: List<ModelInfo>, fetched: List<ModelInfo>): List<ModelInfo> {
    val found = fetched.associateBy { it.id }
    val existing = current.mapTo(hashSetOf()) { it.id }
    return current.map { c ->
        found[c.id]?.let { c.copy(reasoning = if (c.reasoningAuto) it.reasoning else c.reasoning, reasoningLevels = it.reasoningLevels) } ?: c
    } + fetched.filter { it.id !in existing }
}
