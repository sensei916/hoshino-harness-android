package app.hoshino.harness.workbench

import android.content.Context
import dev.hoshino.bridge.metrics.DshEvent
import dev.hoshino.bridge.metrics.DshSessionLog
import org.json.JSONObject
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

internal data class UsageKey(val provider: String, val model: String)
internal data class LocalTokens(val input: Long = 0, val output: Long = 0, val cached: Long = 0, val cacheWrite: Long = 0) {
    val total: Long get() = input + output + cached + cacheWrite
    operator fun plus(other: LocalTokens) = LocalTokens(input + other.input, output + other.output, cached + other.cached, cacheWrite + other.cacheWrite)
}
internal data class UsageBucket(val day: LocalDate, val key: UsageKey, val tokens: LocalTokens)
internal data class UnitPrice(val input: Double, val output: Double, val read: Double, val write: Double) {
    init { require(listOf(input, output, read, write).all { it.isFinite() && it >= 0 }) { "每项单价须为非负数字" } }
    fun estimate(tokens: LocalTokens): Double =
        (input * tokens.input + output * tokens.output + read * tokens.cached + write * tokens.cacheWrite) / 1_000_000
}

/** Only durable assistant responses carrying reported usage contribute to these aggregates. */
internal fun usageBucket(event: DshEvent, zone: ZoneId): UsageBucket? {
    if (event.type != "assistant/message" || event.time <= 0) return null
    val usage = event.data.optJSONObject("usage") ?: return null
    val source = event.data.optJSONObject("message")?.optJSONObject("source")
    val provider = source?.optString("provider").orEmpty().removeSuffix("--responses").ifBlank { "未知供应商" }
    val model = source?.optString("model").orEmpty().ifBlank { "未知模型" }
    fun token(key: String): Long = usage.optLong(key).coerceIn(0L, Int.MAX_VALUE.toLong())
    return UsageBucket(
        Instant.ofEpochMilli(event.time).atZone(zone).toLocalDate(),
        UsageKey(provider, model),
        LocalTokens(token("inputTokens"), token("outputTokens"), token("cacheReadTokens"), token("cacheWriteTokens")),
    )
}

internal fun collectUsage(root: File, first: LocalDate, zone: ZoneId): List<UsageBucket> {
    val start = first.atStartOfDay(zone).toInstant().toEpochMilli()
    val buckets = mutableMapOf<Pair<LocalDate, UsageKey>, LocalTokens>()
    for (file in DshSessionLog.currentFiles(root)) {
        val seen = HashSet<Int>()
        file.bufferedReader().useLines { lines ->
            for (line in lines) {
                // Skip non-usage entries early to avoid materializing streamed traces on the reporting path.
                if (!line.contains("\"assistant/message\"") || !line.contains("\"usage\"")) continue
                val event = DshEvent.parse(line) ?: continue
                if (event.time < start || !seen.add(event.seq)) continue
                val bucket = usageBucket(event, zone) ?: continue
                val key = bucket.day to bucket.key
                buckets[key] = (buckets[key] ?: LocalTokens()) + bucket.tokens
            }
        }
    }
    return buckets.map { (key, tokens) -> UsageBucket(key.first, key.second, tokens) }
}

internal class UsagePrices(context: Context) {
    private val prefs = context.getSharedPreferences("token-usage-pricing", Context.MODE_PRIVATE)

    fun read(key: UsageKey): UnitPrice? = runCatching {
        val data = JSONObject(prefs.getString(storageKey(key), null) ?: return null)
        UnitPrice(data.getDouble("input"), data.getDouble("output"), data.getDouble("read"), data.getDouble("write"))
    }.getOrNull()

    fun save(key: UsageKey, price: UnitPrice?) {
        val edit = prefs.edit()
        if (price == null) edit.remove(storageKey(key)) else {
            val data = JSONObject().put("input", price.input).put("output", price.output).put("read", price.read).put("write", price.write)
            edit.putString(storageKey(key), data.toString())
        }
        check(edit.commit()) { "无法保存单价" }
    }

    private fun storageKey(key: UsageKey): String = org.json.JSONArray().put(key.provider).put(key.model).toString()
}
