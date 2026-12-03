package app.hoshino.harness.core

import java.util.Locale

internal fun elapsedSince(startedAt: Long, now: Long): Long = (now - startedAt).coerceAtLeast(0)

internal fun formatLiveElapsed(ms: Long): String {
    if (ms >= 60_000) return formatElapsed(ms)
    val tenths = ms.coerceAtLeast(0) / 100
    return "${tenths / 10}.${tenths % 10}s"
}

/** 整轮用时：12s、1m 23s、1h 02m。 */
fun formatElapsed(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    return when {
        s < 60 -> "${s}s"
        s < 3600 -> "${s / 60}m ${(s % 60).toString().padStart(2, '0')}s"
        else -> String.format(Locale.US, "%dh %02dm", s / 3600, (s % 3600) / 60)
    }
}
