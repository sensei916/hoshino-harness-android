package app.hoshino.harness.phone

/** m2.36 纯函数：phone_media 的参数校验与归一，便于单测；真正执行在 AgentMedia。 */
object MediaSpec {
    val OPS = setOf("now_playing", "play", "pause", "toggle", "next", "prev", "stop", "seek", "volume_app", "torch", "vibrate", "speak", "sessions")
    const val MAX_VIBRATE_MS = 5000L
    const val MAX_SPEAK_CHARS = 600

    data class Seek(val absoluteMs: Long?, val deltaMs: Long?)

    fun op(raw: String): Result<String> {
        val o = raw.trim().lowercase()
        return if (o in OPS) Result.success(o) else Result.failure(IllegalArgumentException("op 可选：" + OPS.sorted().joinToString("、")))
    }

    /** 振动：总时长封顶 5 秒，pattern 为 [停,振,停,振…] 毫秒，最多 16 段，负数/超长截断。 */
    fun vibratePattern(ms: Long?, pattern: List<Long>?): LongArray {
        if (!pattern.isNullOrEmpty()) {
            var left = MAX_VIBRATE_MS
            val out = ArrayList<Long>()
            for (v in pattern.take(16)) { val c = v.coerceIn(0, left); out.add(c); left -= c; if (left <= 0) break }
            return out.toLongArray()
        }
        return longArrayOf(0, (ms ?: 300).coerceIn(10, MAX_VIBRATE_MS))
    }

    fun speakText(t: String): Result<String> {
        val s = t.trim()
        return when { s.isEmpty() -> Result.failure(IllegalArgumentException("text 不能为空")); else -> Result.success(s.take(MAX_SPEAK_CHARS)) }
    }

    /** seek：position_ms 为绝对位置；delta_ms 为相对（可负）。二者必居其一。 */
    fun seek(position: Long?, delta: Long?): Result<Seek> =
        if (position == null && delta == null) Result.failure(IllegalArgumentException("seek 需要 position_ms 或 delta_ms"))
        else Result.success(Seek(position?.coerceAtLeast(0), if (position == null) delta else null))

    fun clampSeek(s: Seek, current: Long, duration: Long): Long {
        val t = s.absoluteMs ?: (current + (s.deltaMs ?: 0))
        return if (duration > 0) t.coerceIn(0, duration) else t.coerceAtLeast(0)
    }

    fun fmt(ms: Long): String { val s = ms / 1000; return "%d:%02d".format(s / 60, s % 60) }
}
