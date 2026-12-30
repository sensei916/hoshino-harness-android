package app.hoshino.harness.audio

import org.json.JSONObject

internal enum class TuningMode { Off, Own, Mix }
internal data class TuningStatus(
    val enabled: Boolean,
    val safeMode: Boolean = false,
    val aiAllowed: Boolean = false,
    val mode: TuningMode = TuningMode.Off,
    val attached: Boolean = false,
    val bypass: Boolean = false,
    val volume: Float = 0f,
    val outputs: List<String> = emptyList(),
    val notice: String = "尚未开始调音",
    val restartNeeded: Boolean = false,
    val profile: String = "通用",
)
internal data class TuningChange(val revision: Long, val curve: TuningCurve)

internal fun prepareTuningEdit(
    body: JSONObject,
    curve: TuningCurve,
    revision: Long,
    previous: () -> TuningCurve?,
): TuningChange {
val values = body.optJSONArray("anchors")
    val next = when (body.getString("action")) {
        "set_curve" -> TuningCurve.read(requireNotNull(values))
        "set_eq" -> {
            val gains = body.getJSONArray("eq")
            require(gains.length() == tuningFrequencies.size) { "需要 10 个频段" }
            curve.adjusted(anchor(body)) { point ->
                point.copy(eq = List(gains.length()) { TuningPoint.number(gains.get(it)) },
                    preamp = if (body.has("preamp")) TuningPoint.number(body.get("preamp")) else point.preamp,
                    balance = if (body.has("balance")) TuningPoint.number(body.get("balance")) else point.balance)
            }
        }
        "set_dynamics" -> curve.adjusted(anchor(body)) { point ->
            point.copy(ratio = TuningPoint.number(body.get("ratio")),
                threshold = TuningPoint.number(body.get("threshold")), ceiling = TuningPoint.number(body.get("ceiling")))
        }
        "preset" -> TuningCurve.preset(body.getString("profile"))
        "rollback" -> requireNotNull(previous()) { "没有可恢复的方案" }
        else -> error("不支持该调音操作")
    }
    return TuningChange(revision, next)
}

private fun anchor(body: JSONObject): Int {
    val value = body.get("anchor")
    require(value is Number && value.toDouble() in 0.0..7.0 && value.toDouble() == value.toInt().toDouble()) {
        "锚点编号必须为 0 至 7 的整数"
    }
    return value.toInt()
}
