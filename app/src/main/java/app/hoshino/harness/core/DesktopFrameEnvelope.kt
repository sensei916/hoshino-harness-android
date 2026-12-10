package app.hoshino.harness.core

import java.io.IOException

internal sealed interface DesktopFramePacket {
    data class Full(val sequence: Long?, val png: ByteArray) : DesktopFramePacket
    data class Patch(val sequence: Long, val base: Long, val rect: FrameRect, val png: ByteArray) : DesktopFramePacket
    data class Idle(val sequence: Long) : DesktopFramePacket
    data object Resync : DesktopFramePacket
}

internal data class FrameRect(val x: Int, val y: Int, val width: Int, val height: Int) {
    fun fits(w: Int, h: Int) = x >= 0 && y >= 0 && width > 0 && height > 0 &&
        x <= w - width && y <= h - height
}

internal object DesktopFrameEnvelope {
    const val MaxSequence = 999_999_999_999_999_999L
    private val decimal = Regex("0|[1-9][0-9]{0,17}")
    private val rectText = Regex("(0|[1-9][0-9]{0,3})(,(0|[1-9][0-9]{0,3})){3}")
    private fun sequence(raw: String?) = raw?.takeIf { decimal.matches(it) }?.toLong()
        ?: throw IOException("Invalid frame sequence")

    fun read(
        since: Long?, id: String?, mode: String?, base: String?, rect: String?, bytes: ByteArray?,
    ): DesktopFramePacket {
        val current = sequence(id)
        if (bytes == null) {
            if (since != current || mode != null || base != null || rect != null)
                throw IOException("Invalid idle frame")
            return DesktopFramePacket.Idle(current)
        }
        if (since != null && current <= since) throw IOException("Stale frame")
        return when (mode) {
            "full" -> {
                if (base != null || rect != null) throw IOException("Unexpected patch metadata")
                DesktopFramePacket.Full(current, bytes)
            }
            "patch" -> {
                val prior = sequence(base)
                val coordinates = rect?.takeIf { rectText.matches(it) }?.split(',')?.map(String::toInt)
                    ?: throw IOException("Invalid patch coordinates")
                val area = FrameRect(coordinates[0], coordinates[1], coordinates[2], coordinates[3])
                if (!area.fits(DesktopRemoteProtocol.maxWidth, DesktopRemoteProtocol.maxHeight) ||
                    prior >= current || since == null) throw IOException("Invalid frame patch")
                if (prior != since) DesktopFramePacket.Resync
                else DesktopFramePacket.Patch(current, prior, area, bytes)
            }
            else -> throw IOException("Unknown frame encoding")
        }
    }

    fun idleDelay(streak: Int) = when {
        streak < 3 -> 160L
        streak < 8 -> 330L
        else -> 650L
    }
}
