package app.hoshino.harness.ui.extensions

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.hoshino.harness.connectors.ConnectorOAuth
import app.hoshino.harness.connectors.ConnectorStore
import app.hoshino.harness.core.DshHarnessClient
import app.hoshino.harness.core.Hoshino
import app.hoshino.harness.ui.components.BtnStyle
import app.hoshino.harness.ui.components.GroupCard
import app.hoshino.harness.ui.components.HButton
import app.hoshino.harness.ui.components.HSheet
import app.hoshino.harness.ui.components.HTextField
import app.hoshino.harness.ui.components.Hairline
import app.hoshino.harness.ui.components.IconBtn
import app.hoshino.harness.ui.components.ListRow
import app.hoshino.harness.ui.components.PageScaffold
import app.hoshino.harness.ui.components.SectionLabel
import app.hoshino.harness.ui.components.Segmented
import app.hoshino.harness.ui.theme.HIcons
import app.hoshino.harness.ui.theme.HoshinoTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

private fun JSONArray?.connectorObjects(): List<JSONObject> = (0 until (this?.length() ?: 0)).mapNotNull { this?.optJSONObject(it) }

@Composable
internal fun ConnectorHubScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val store = remember(context) { ConnectorStore.of(context) }
    val scope = rememberCoroutineScope()
    var entries by remember { mutableStateOf(listOf<JSONObject>()) }
    var edit by remember { mutableStateOf(false) }
    var definition by remember { mutableStateOf("") }
    var format by remember { mutableStateOf("JSON") }
    var id by remember { mutableStateOf("") }
    var auth by remember { mutableStateOf("无") }
    var key by remember { mutableStateOf("") }
    var value by remember { mutableStateOf("") }
    var oauthAuthorize by remember { mutableStateOf("") }
    var oauthToken by remember { mutableStateOf("") }
    var oauthScope by remember { mutableStateOf("") }
    var selection by remember { mutableStateOf<JSONObject?>(null) }
    var endpoint by remember { mutableStateOf<JSONObject?>(null) }
    var input by remember { mutableStateOf("{}") }
    var message by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }

    suspend fun request(op: String, body: JSONObject = JSONObject()): JSONObject {
        val client = Hoshino.client as? DshHarnessClient ?: error("内核未连接")
        return client.m2Control("connectors", body.put("op", op))
    }
    suspend fun update() { entries = withContext(Dispatchers.IO) { store.list().connectorObjects() } }
    fun run(operation: suspend () -> Unit) {
        if (busy) return
        busy = true
        message = ""
        scope.launch {
            try { operation() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { message = "操作未完成。请检查格式、网络或鉴权设置，再试一次。" }
            finally { busy = false }
        }
    }
    fun openEditor(spec: JSONObject?) {
        definition = spec?.toString(2).orEmpty()
        format = "JSON"
        auth = if (spec == null) "无" else "保留"
        key = ""
        value = ""
        oauthAuthorize = ""; oauthToken = ""; oauthScope = ""
        message = ""
        edit = true
    }
    LaunchedEffect(store) { runCatching { update() }.onFailure { message = "读取连接器失败，请检查本机存储。" } }

    PageScaffold("自定义连接器", onBack, actions = { IconBtn(HIcons.Plus, "新建连接器", { openEditor(null) }) }) {
        GroupCard {
            ListRow("从 GitHub 模板开始", subtitle = "查看仓库、问题、PR 和工作流", showChevron = true, onClick = {
                run { openEditor(request("list").optJSONArray("templates").connectorObjects().firstOrNull()) }
            })
            Hairline()
            ListRow("导入自己的接口", subtitle = "连接器 JSON、OpenAPI 或一条 cURL 请求", showChevron = true, onClick = { openEditor(null) })
        }
        if (entries.isNotEmpty()) SectionLabel("已保存")
        entries.forEach { item ->
            ListRow(item.optString("title"), subtitle = item.optString("base"), showChevron = true,
                onClick = { selection = item; endpoint = null; message = "" })
        }
        if (message.isNotBlank() && !edit && selection == null) Text(message, Modifier.padding(20.dp), color = HoshinoTheme.colors.text2)
    }
    if (edit) HSheet({ if (!busy) edit = false }, title = "配置连接器") {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Segmented(listOf("JSON", "OpenAPI", "cURL"), format, { it }, { format = it }, Modifier.fillMaxWidth())
            if (format != "JSON") HTextField(id, { id = it.take(32) }, label = "连接器编号", placeholder = "my_service")
            HTextField(definition, { definition = it.take(98_000) }, label = "接口定义", singleLine = false, minLines = 5, mono = true)
            HTextField(auth, { auth = it.take(16) }, label = "鉴权方式", hint = "保留、无、Bearer、Basic、Header、Query、HMAC 或 OAuth")
            val useOAuth = auth.equals("OAuth", true)
            if (useOAuth) {
                HTextField(key, { key = it.take(512) }, label = "OAuth 客户端 ID")
                HTextField(oauthAuthorize, { oauthAuthorize = it.take(2048) }, label = "授权网址")
                HTextField(oauthToken, { oauthToken = it.take(2048) }, label = "令牌网址")
                HTextField(oauthScope, { oauthScope = it.take(512) }, label = "授权范围（可选）")
            } else if (auth !in setOf("无", "保留") && !auth.equals("Bearer", true)) {
                HTextField(key, { key = it.take(64) }, label = "请求字段名或用户名")
            }
            if (!useOAuth && auth !in setOf("无", "保留")) HTextField(value, { value = it.take(4096) }, label = "访问凭据", password = true)
            if (message.isNotBlank()) Text(message, color = HoshinoTheme.colors.danger)
            HButton("保存并启用", {
                run {
                    val parsed = request("parse", JSONObject().put("format", format.lowercase()).put("id", id).put("text", definition))
                    val secret = if (useOAuth) ConnectorOAuth.authorize(context, ConnectorOAuth.Options(oauthAuthorize, oauthToken, key, oauthScope))
                    else JSONObject().put("kind", if (auth in setOf("无", "保留")) "none" else auth.lowercase()).put("key", key).put("value", value)
                    withContext(Dispatchers.IO) {
                        val existing = store.list().connectorObjects().any { it.optString("id") == parsed.optString("id") }
                        store.save(parsed, if (auth == "保留" && existing) store.auth(parsed.getString("id")) else secret)
                    }
                    request("reload")
                    update()
                    value = ""
                    edit = false
                }
            }, Modifier.fillMaxWidth(), style = BtnStyle.Primary, enabled = definition.isNotBlank() && !busy)
        }
    }
    selection?.let { item ->
        HSheet({ if (!busy) selection = null }, title = item.optString("title")) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("选择一个读取端点来测试连接。修改和删除由会话审批策略控制。")
                item.optJSONArray("endpoints").connectorObjects().forEach { ep ->
                    val readable = ep.optString("method") in setOf("GET", "HEAD")
                    ListRow(ep.optString("title"), subtitle = ep.optString("method") + " " + ep.optString("path"),
                        showChevron = readable, onClick = if (readable) ({ endpoint = ep; input = "{}"; message = "" }) else null)
                }
                endpoint?.let { ep ->
                    HTextField(input, { input = it.take(8192) }, label = "测试参数", hint = """例如 {"path":{"owner":"…","repo":"…"}}""", singleLine = false)
                    HButton("测试读取", {
                        run {
                            val result = request("test", JSONObject().put("id", item.getString("id")).put("endpoint", ep.getString("id")).put("input", JSONObject(input)))
                            message = if (result.optBoolean("ok")) "连接成功（HTTP ${result.optInt("status")}）。" else "服务返回 HTTP ${result.optInt("status")}。"
                        }
                    }, enabled = !busy, style = BtnStyle.Primary)
                }
                if (message.isNotBlank()) Text(message)
                HButton("编辑配置", { selection = null; openEditor(item) }, enabled = !busy)
                HButton("移除连接器", {
                    run {
                        withContext(Dispatchers.IO) { store.remove(item.getString("id")) }
                        request("reload")
                        update()
                        selection = null
                    }
                }, enabled = !busy, style = BtnStyle.DangerSoft)
            }
        }
    }
}
