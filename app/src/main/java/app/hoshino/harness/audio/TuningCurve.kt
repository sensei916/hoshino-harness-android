package app.hoshino.harness.audio

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.min

internal const val TUNING_EXPANDER_RATIO = 1f

internal val tuningFrequencies = listOf(31f, 63f, 125f, 250f, 500f, 1000f, 2000f, 4000f, 8000f, 16000f)

/** All gains are dB; normalized MEDIA volume is only observed, never changed. */
internal data class TuningPoint(
    val volume: Float,
    val eq: List<Float>,
    val preamp: Float = 0f,
    val ratio: Float = 1f,
    val threshold: Float = -18f,
    val ceiling: Float = -1f,
    val balance: Float = 0f,
) {
    init {
        require(volume in 0f..1f && eq.size == tuningFrequencies.size && eq.all { it in -10f..4f })
        require(preamp in -24f..0f && ratio in 1f..4f && threshold in -36f..-6f)
        require(ceiling in -12f..-1f && balance in -6f..6f)
    }

    fun mix(to: TuningPoint, fraction: Float): TuningPoint {
        val f = fraction.coerceIn(0f, 1f)
        if (f == 0f) return this
        if (f == 1f) return to
        fun mix(a: Float, b: Float) = a + (b - a) * f
        return TuningPoint(mix(volume, to.volume), eq.indices.map { mix(eq[it], to.eq[it]) },
            mix(preamp, to.preamp), mix(ratio, to.ratio), mix(threshold, to.threshold),
            mix(ceiling, to.ceiling), mix(balance, to.balance))
    }

    val eqActive: Boolean get() = eq.any { it != 0f }
    val compressorActive: Boolean get() = ratio > 1f
    val limiterActive: Boolean get() = eqActive || compressorActive || ceiling < -1f

    // Do not charge the entire signal for every EQ band. A small boost does not need a
    // permanent pad: the limiter catches peaks. Reserve up to 2 dB for a large boost.
    fun inputGain(channel: Int, channels: Int = 2): Float {
        val autoTrim = -(eq.maxOrNull()!! - 2f).coerceIn(0f, 2f)
        val balanceTrim = if (channels == 1) 0f else (if (channel == 0) balance else -balance).coerceAtLeast(0f)
        return min(preamp, autoTrim) - balanceTrim
    }

    fun shouldProcess(channels: Int): Boolean = limiterActive ||
        (0 until channels).any { inputGain(it, channels) != 0f }

    fun json(): JSONObject = JSONObject().put("volume", volume.toDouble()).put("eq", JSONArray(eq))
        .put("preamp", preamp.toDouble()).put("ratio", ratio.toDouble()).put("threshold", threshold.toDouble())
        .put("ceiling", ceiling.toDouble()).put("balance", balance.toDouble())

    companion object {
        fun number(value: Any?): Float {
            require(value is Number && value.toDouble().isFinite()) { "调音数值无效" }
            return value.toFloat().also { require(it.isFinite()) }
        }
        fun read(json: JSONObject): TuningPoint {
            val bands = json.getJSONArray("eq")
            require(bands.length() == tuningFrequencies.size) { "需要 10 个频段" }
            return TuningPoint(number(json.get("volume")), List(bands.length()) { number(bands.get(it)) },
                number(json.get("preamp")), number(json.get("ratio")), number(json.get("threshold")),
                number(json.get("ceiling")), number(json.get("balance")))
        }
    }
}

internal data class TuningCurve(val anchors: List<TuningPoint>) {
    init { require(anchors.size in 2..8 && anchors.zipWithNext().all { (a, b) -> a.volume < b.volume }) }
    fun at(volume: Float): TuningPoint {
        require(volume.isFinite())
        if (volume <= anchors.first().volume) return anchors.first()
        if (volume >= anchors.last().volume) return anchors.last()
        val right = anchors.indexOfFirst { volume <= it.volume }
        val a = anchors[right - 1]
        val b = anchors[right]
        return a.mix(b, (volume - a.volume) / (b.volume - a.volume))
    }
    fun adjusted(index: Int, transform: (TuningPoint) -> TuningPoint): TuningCurve {
        require(index in anchors.indices) { "调音锚点不存在" }
        return TuningCurve(anchors.mapIndexed { i, point -> if (i == index) transform(point) else point })
    }
    fun json() = JSONArray(anchors.map { it.json() })
    companion object {
        fun read(rows: JSONArray): TuningCurve {
            require(rows.length() in 2..8) { "需要 2 至 8 个音量锚点" }
            return TuningCurve(List(rows.length()) { TuningPoint.read(rows.getJSONObject(it)) })
        }
        private val flat = List(tuningFrequencies.size) { 0f }
        // These are the exact original factory curves. Upgrade those only; leave edited
        // schemes (including deliberate attenuation/limiting) and JSON encoding intact.
        fun refreshFactoryPreset(saved: TuningCurve): TuningCurve {
            val oldFlat = TuningPoint(0f, flat, preamp = -4f, ceiling = -2f)
            val oldQuiet = TuningPoint(0f, quietLow, preamp = -4f, ratio = 1.7f, ceiling = -2f)
            val oldSoft = TuningPoint(0f, softLow, preamp = -4f, ratio = 1.7f, ceiling = -2f)
            val originals = mapOf(
                "flat" to TuningCurve(listOf(oldFlat, oldFlat.copy(volume = 1f))),
                "quiet" to TuningCurve(listOf(oldQuiet, oldQuiet.copy(volume = 1f, eq = quietHighOld, preamp = -6f))),
                "soft" to TuningCurve(listOf(oldSoft, oldSoft.copy(volume = 1f, eq = softHigh,
                    preamp = -7f, ratio = 2.3f, ceiling = -3f))),
            )
            return originals.entries.firstOrNull { it.value == saved }?.let { preset(it.key) } ?: saved
        }

        private val quietLow = listOf(1f, 2f, 2f, 1f, 0f, 0f, 0f, 0f, 1f, 1f)
        private val quietHighOld = listOf(-2f, -1f, 0f, 0f, 0f, 0f, 0f, -1f, -2f, -2f)
        private val softLow = listOf(-4f, -2f, 0f, 0f, -1f, 0f, 0f, -1f, -1f, -1f)
        private val softHigh = listOf(-6f, -3f, -1f, 0f, -1f, 0f, 0f, -1f, -3f, -3f)

        fun preset(key: String): TuningCurve {
            val (low, high) = when (key) {
                "flat" -> flat to flat
                "quiet" -> quietLow to flat
                "soft" -> softLow to softHigh
                else -> error("未知调音预设")
            }
            return TuningCurve(listOf(TuningPoint(0f, low), TuningPoint(1f, high)))
        }
    }
}
