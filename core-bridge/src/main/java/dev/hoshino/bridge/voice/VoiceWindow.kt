package dev.hoshino.bridge.voice

import kotlin.math.sqrt

/** One explicit utterance only. Keeps 180 ms of pre-roll, at most 6 s of speech, then wipes its buffer. */
class VoiceWindow {
    enum class Phase { Waiting, Speaking, Complete, Quiet }
    private val ring = ShortArray(16000 * 7)
    private var received = 0
    private var start = -1
    private var first = -1
    private var end = -1
    private var loud = 0
    private var floor = 55.0
    @Volatile var state = Phase.Waiting
        private set
    @Volatile var level = 0f
        private set

    @Synchronized fun offer(pcm: ShortArray): Phase {
        if (state == Phase.Complete || state == Phase.Quiet || pcm.isEmpty()) return state
        var p = 0
        while (p < pcm.size && received < ring.size) {
            val count = minOf(320, pcm.size - p, ring.size - received)
            var energy = 0.0
            var mean = 0.0
            for (i in p until (p + count)) {
                val v = pcm[i].toDouble()
                energy += v * v
                mean += v
            }
            val rms = sqrt((energy/count - mean * mean / count / count).coerceAtLeast(0.0))
            level = (.68f * level + .32f * (rms.toFloat() / 3500).coerceIn(0f, 1f))
            pcm.copyInto(ring, received, p, p + count)
            p += count
            received += count
            val threshold = (floor * if (start < 0) 3.3 else 2.0).coerceIn(120.0, 1150.0)
            if (rms >= threshold) {
                if (first < 0) first = received - count
                loud += count
                end = received
                if (start < 0 && loud >= 960) {
                    start = (first - 2880).coerceAtLeast(0)
                    state = Phase.Speaking
                }
            } else if (start < 0) {
                floor = .92 * floor + .08 * rms
                if (received - end > 640) { loud = 0; first = -1 }
            }
            if (start < 0 && received >= 16000 * 3) state = Phase.Quiet
            if (start >= 0 && (received - end >= 7680 || received - start >= 16000 * 6)) state = Phase.Complete
            if (state == Phase.Quiet || state == Phase.Complete) return state
        }
        if (received == ring.size) state = if (start >= 0) Phase.Complete else Phase.Quiet
        return state
    }
    @Synchronized fun finish(): ShortArray? {
        val stop = minOf(received, end + 2400)
        val result = if (start < 0 || end - start < 2000 || loud < 1440 || state == Phase.Quiet) null
            else ring.copyOfRange(start, stop)
        clear()
        return result
    }
    @Synchronized fun clear() {
        ring.fill(0); level = 0f; state = Phase.Quiet; received = 0; start = -1; end = -1; loud = 0
    }
}
