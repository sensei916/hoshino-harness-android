package dev.hoshino.bridge

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * 0.2.2-alpha.2 dsh-llm-pi-ai rejects a reasoning table with no non-off level.
 * Preserve the conversation route as non-configurable instead of poisoning the
 * provider registration. Work only on the ephemeral public model metadata sent
 * to the local kernel; provider vault and unrelated fields are untouched.
 */
internal fun runtimeReasoningCatalog(metadata: JSONObject): JSONObject {
    val input = metadata.optJSONArray("models") ?: return metadata
    var copy: JSONObject? = null
    val positive = setOf("minimal", "low", "medium", "high", "xhigh", "max")
    for (index in 0 until input.length()) {
        val row = input.optJSONObject(index) ?: continue
        val advertised = row.optJSONArray("reasoningLevels") ?: continue
        val levels = (0 until advertised.length()).mapNotNull {
            (advertised.opt(it) as? String)?.trim()?.lowercase(Locale.ROOT)?.takeIf { key ->
                key in positive || key == "off" || key == "none"
            }
        }.distinct()
        val hasLevel = levels.any { it in positive }
        val enabled = hasLevel && row.optBoolean("reasoning", true)
        val current = (0 until advertised.length()).map { advertised.opt(it) }
        if (row.opt("reasoning") == enabled && current == levels) continue
        val out = copy ?: JSONObject(metadata.toString()).also { copy = it }
        out.getJSONArray("models").getJSONObject(index).put("reasoning", enabled)
            .put("reasoningLevels", JSONArray(levels))
    }
    return copy ?: metadata
}
