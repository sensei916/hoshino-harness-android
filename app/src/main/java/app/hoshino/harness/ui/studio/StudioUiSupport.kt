package app.hoshino.harness.ui.studio

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.hoshino.harness.core.ModelRef
import app.hoshino.harness.core.StudioGateway
import app.hoshino.harness.ui.components.*
import app.hoshino.harness.ui.theme.*
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject
import java.io.InputStream

/** All operations here use the existing authenticated, on-device control channel. */
internal interface StudioService {
    suspend fun call(op: String, args: JSONObject = JSONObject()): JSONObject
    suspend fun trial(profile: JSONObject, input: String): JSONObject
}

internal object DeviceStudioService : StudioService {
    override suspend fun call(op: String, args: JSONObject) = StudioGateway.call(op, args)
    override suspend fun trial(profile: JSONObject, input: String) = StudioGateway.trial(profile, input)
}

internal fun obj(vararg values: Pair<String, Any?>) = JSONObject().apply {
    values.forEach { (k, v) -> put(k, v ?: JSONObject.NULL) }
}
internal fun JSONObject.copyObject() = JSONObject(toString())
internal fun JSONObject.objects(k: String): List<JSONObject> = optJSONArray(k)?.let { a ->
    (0 until a.length()).mapNotNull(a::optJSONObject)
}.orEmpty()
internal fun JSONObject.strings(k: String): List<String> = optJSONArray(k)?.let { a ->
    (0 until a.length()).map { a.optString(it) }
}.orEmpty()
internal fun JSONObject.ref(): ModelRef = ModelRef(optString("providerId"), optString("modelId"))
internal fun ModelRef.toObj(): JSONObject = obj("providerId" to providerId, "modelId" to modelId)
internal fun JSONObject.radar(): List<Int> = List(6) { optJSONArray("radar")?.optInt(it, 50)?.coerceIn(0,100) ?: 50 }
internal fun List<String>.toggle(key: String) = if (contains(key)) filterNot { it == key } else this + key
internal typealias Change = (JSONObject.() -> Unit) -> Unit
internal fun bypassCancellation(e: Exception) { if (e is CancellationException) throw e }
internal const val CAPSULE_MAX = 256 * 1024
internal fun readCapsule(stream: InputStream): ByteArray = stream.use {
    val out = java.io.ByteArrayOutputStream(); val buf=ByteArray(8192)
    while (true) { val n=it.read(buf); if(n==-1)break; require(n>0 && out.size()+n<=CAPSULE_MAX) { "胶囊超过 256 KiB" }; out.write(buf,0,n) }
    out.toByteArray()
}

@Composable internal fun StudioTitle(overline: String, title: String, hint: String) {
    val c=HoshinoTheme.colors; val t=HoshinoTheme.type
    Column(verticalArrangement=Arrangement.spacedBy(4.dp)) {
        Text(overline, color=c.accent, style=t.eyebrow)
        Text(title, color=c.text, style=t.headline, modifier=Modifier.semantics{heading()})
        Text(hint, color=c.text2, style=t.caption)
    }
}
@Composable internal fun StudioHint(label: String, warn: Boolean = false) =
    Text(label, color=if(warn) HoshinoTheme.colors.warning else HoshinoTheme.colors.text2, style=HoshinoTheme.type.caption)
@Composable internal fun StudioLabel(label: String) =
    Text(label, color=HoshinoTheme.colors.text,style=HoshinoTheme.type.bodyMedium,modifier=Modifier.semantics { heading() })
@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun OptionRow(items: List<Pair<String,String>>, selected: (String)->Boolean, pick: (String)->Unit) {
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement=Arrangement.spacedBy(6.dp),verticalArrangement=Arrangement.spacedBy(5.dp)) {
        items.forEach { (key,title)->Pill(title,selected=selected(key),onClick={pick(key)}) }
    }
}
@Composable internal fun ToggleRow(label:String, state:Boolean, update:(Boolean)->Unit, hint:String?=null) {
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)) {
        Column(Modifier.weight(1f)){StudioLabel(label);if(hint!=null) StudioHint(hint)}
        HSwitch(state,update)
    }
}
internal val layerNames=linkedMapOf("identity" to "身份与使命","persona" to "性格编译层","skills" to "技能与工作流","knowledge" to "知识索引","memory" to "记忆范围","output" to "输出契约")
internal val layerColors=listOf(Color(0xFF4B7CCB),Color(0xFF59A499),Color(0xFFBC785B),Color(0xFF987AB8),Color(0xFF7C9761),Color(0xFFC38B45))
