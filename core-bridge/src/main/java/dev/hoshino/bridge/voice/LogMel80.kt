package dev.hoshino.bridge.voice

import kotlin.math.*

/** Kaldi-compatible 16 kHz, 25 ms / 10 ms, non-snipping log-Mel features for offline commands. */
object LogMel80 {
    private const val Size = 512
    private const val Frame = 400
    private const val Hop = 160
    const val Bands = 80
    private val wave = FloatArray(Frame) { (.5 - .5 * cos(2 * PI * it / (Frame - 1))).pow(.85).toFloat() }
    private val reorder = IntArray(Size) { Integer.reverse(it) ushr 23 }
    private val cosines = FloatArray(Size / 2) { cos(2 * PI * it / Size).toFloat() }
    private val sines = FloatArray(Size / 2) { -sin(2 * PI * it / Size).toFloat() }
    private fun mel(freq: Float) = 1127f * ln(1f + freq / 700f)
    private data class Bank(val start: Int, val weight: FloatArray)
    private val filters = Array(Bands) { k ->
        val gap = (mel(7600f) - mel(20f)) / (Bands + 1)
        val left = mel(20f) + k * gap
        val center = mel(20f) + (k + 1) * gap
        val right = mel(20f) + (k + 2) * gap
        val full = FloatArray(Size / 2) { j ->
            val v = mel(j * 16000f / Size)
            when {
                v <= left || v >= right -> 0f
                v < center -> (v - left) / (center - left)
                else -> (right - v) / (right - center)
            }
        }
        val start = full.indexOfFirst { it > 0 }
        Bank(start, full.copyOfRange(start, full.indexOfLast { it > 0 } + 1))
    }

    private fun power(real: FloatArray, imag: FloatArray) {
        var step = 1
        while (step < Size) {
            val stride = Size / (step * 2)
            var group = 0
            while (group < Size) {
                for (j in 0 until step) {
                    val a = group + j
                    val b = a + step
                    val c = cosines[j * stride]
                    val s = sines[j * stride]
                    val x = real[b] * c - imag[b] * s
                    val y = real[b] * s + imag[b] * c
                    real[b] = real[a] - x
                    imag[b] = imag[a] - y
                    real[a] += x
                    imag[a] += y
                }
                group += step * 2
            }
            step *= 2
        }
        for (j in 0 until Size / 2) real[j] = real[j] * real[j] + imag[j] * imag[j]
    }

    /** Waveform stays in RAM. [padding] nudges the CTC boundaries away from very short utterances. */
    fun compute(pcm: ShortArray, padding: Int = 0, tail: Int = padding): FloatArray {
        require(pcm.size in 400..160000 && padding in 0..16000 && tail in 0..16000)
        val samples = pcm.size + padding + tail
        val frames = (samples + Hop / 2) / Hop
        val dest = FloatArray(frames * Bands)
        val x = FloatArray(Frame)
        val real = FloatArray(Size)
        val imag = FloatArray(Size)
        for (frame in 0 until frames) {
            val first = frame * Hop - (Frame - Hop) / 2
            var sum = 0f
            for (i in 0 until Frame) {
                val raw = first + i
                val idx = when {
                    raw < 0 -> -raw - 1
                    raw >= samples -> samples * 2 - 1 - raw
                    else -> raw
                } - padding
                val v = if (idx in pcm.indices) pcm[idx] / 32768f else 0f
                x[i] = v
                sum += v
            }
            val avg = sum / Frame
            real.fill(0f)
            imag.fill(0f)
            var prev = x[0] - avg
            for (i in x.indices) {
                val v = x[i] - avg
                real[reorder[i]] = (v - .97f * prev) * wave[i]
                prev = v
            }
            power(real, imag)
            for (k in filters.indices) {
                val bank = filters[k]
                var total = 0f
                for (i in bank.weight.indices) total += bank.weight[i] * real[bank.start + i]
                dest[frame * Bands + k] = ln(total.coerceAtLeast(1.1920929e-7f))
            }
        }
        real.fill(0f)
        x.fill(0f)
        imag.fill(0f)
        return dest
    }
}
