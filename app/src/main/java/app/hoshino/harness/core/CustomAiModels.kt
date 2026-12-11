package app.hoshino.harness.core

import org.json.JSONObject
import kotlin.math.roundToInt

internal enum class StudioAxis(val low: String, val high: String) {
    Length("极简短答","深度长文"), Tone("温和安抚","直接直率"), Scope("严守事实","提出发散假设"),
    Clarity("直接给答案","先反问澄清"), Voice("学术严谨","轻松口语"), Craft("快速原型","严谨工程")
}

internal data class StudioRadar(val values: List<Int>) {
    init { require(values.size == StudioAxis.entries.size && values.all { it in 0..100 }) }
    /** Both touch projection and accessibility range use this same finite percentage. */
    fun moved(axis: Int, fraction: Float): StudioRadar {
        require(axis in values.indices && fraction.isFinite())
        return StudioRadar(values.toMutableList().also { it[axis] = (fraction.coerceIn(0f,1f) * 100).roundToInt() })
    }
}

/** Typed identity/catalog summary at the native/kernel boundary. Provider credentials are never requested. */
internal data class StudioProfileSummary(
    val id: String, val version: Int, val name: String, val radar: StudioRadar,
    val primary: ModelRef?, val selectedEffort: String,
) {
    companion object {
        fun parse(p: JSONObject): StudioProfileSummary {
            val id=p.getString("id"); require(id.matches(Regex("[a-z][a-z0-9_-]{0,39}")))
            val version=p.getInt("version"); require(version >= 0)
            val name=p.getString("name"); require(name.isNotBlank() && name.length <= 64)
            val axes=p.getJSONArray("radar"); val radar=StudioRadar((0 until axes.length()).map { axes.getInt(it) })
            val model=p.optJSONObject("primary")?.let { ModelRef(it.getString("providerId"),it.getString("modelId")) }
            val effort=p.getString("reasoning"); require(effort in setOf("off","low","medium","high","xhigh","max","ultra"))
            return StudioProfileSummary(id,version,name,radar,model,effort)
        }
    }
}

internal object StudioGateway {
    private fun connected() = Hoshino.client as? DshHarnessClient ?: error("内核未连接")
    /** Owner-only authenticated route. Do not expose deck operations or approval decisions as model tools. */
    suspend fun call(op: String, fields: JSONObject = JSONObject()): JSONObject {
        val result = connected().control("custom-ai", JSONObject(fields.toString()).put("op",op))
        result.optJSONObject("profile")?.let { StudioProfileSummary.parse(it) }
        return result
    }
    suspend fun trial(profile: JSONObject, input: String): JSONObject {
        require(input.isNotBlank() && input.length <= 8000) { "请输入 1 至 8000 字的试跑内容" }
        StudioProfileSummary.parse(profile)
        return connected().runStudioTrial(profile,input)
    }
}
