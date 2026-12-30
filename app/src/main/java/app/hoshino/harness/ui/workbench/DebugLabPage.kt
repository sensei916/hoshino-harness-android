package app.hoshino.harness.ui.workbench

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.hoshino.harness.ui.components.HTextField
import app.hoshino.harness.ui.iui.SchemaRelationExplorer
import app.hoshino.harness.ui.theme.HIcons
import app.hoshino.harness.ui.theme.HoshinoTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONObject

@Composable
internal fun DebugLabPage(sid: String, revision: Int) {
    var area by remember(sid) { mutableIntStateOf(0) }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        M4Action("数据库", Modifier.weight(1f).testTag("lab-db"), HIcons.Database, active = area == 0) { area = 0 }
        M4Action("接口调试", Modifier.weight(1f).testTag("lab-net"), HIcons.Terminal, active = area == 1) { area = 1 }
    }
    if (area == 0) DatabaseStudio(sid, revision) else NetworkStudio(sid, revision)
}

@Composable
internal fun LabChoices(options: List<String>, selected: Int, enabled: Boolean = true, select: (Int) -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        options.forEachIndexed { i, label -> M4Action(label, active = i == selected, enabled = enabled) { select(i) } }
    }
}

@Composable
internal fun LabCode(text: String) {
    SelectionContainer {
        Text(text, Modifier.fillMaxWidth(), style = HoshinoTheme.type.codeSmall, color = HoshinoTheme.colors.text)
    }
}

@Composable
private fun DatabaseStudio(sid: String, revision: Int) {
    val scope = rememberCoroutineScope()
    val c = HoshinoTheme.colors
    var dialect by remember(sid) { mutableIntStateOf(0) }
    var path by remember(sid) { mutableStateOf("") }
    var port by remember(sid) { mutableStateOf("") }
    var role by remember(sid) { mutableStateOf("") }
    var database by remember(sid) { mutableStateOf("") }
    var source by remember(sid) { mutableStateOf(JSONObject()) }
    var schema by remember(sid) { mutableStateOf(JSONObject()) }
    var active by remember(sid) { mutableStateOf("") }
    var field by remember(sid) { mutableStateOf("") }
    var result by remember(sid) { mutableStateOf(JSONObject()) }
    var busy by remember(sid) { mutableStateOf(false) }
    var error by remember(sid) { mutableStateOf("") }
    var channels by remember(sid) { mutableStateOf(emptyList<JSONObject>()) }

    fun navigate(name: String) {
        active = name
        field = schema.items("tables").find { it.optString("name") == name }
            ?.items("columns")?.firstOrNull()?.optString("name").orEmpty()
        result = JSONObject()
    }
    fun open(data: JSONObject, origin: JSONObject) {
        source = origin
        schema = data
        navigate(data.items("tables").firstOrNull()?.optString("name").orEmpty())
    }
    fun run(action: String, fields: JSONObject = JSONObject()) {
        if (busy) return
        busy = true
        error = ""
        if (action == "plan" || action == "explain") result = JSONObject()
        scope.launch {
            try {
                val reply = controlM4(sid, "db", JSONObject(fields.toString()).put("action", action))
                when (action) {
                    "status" -> channels = reply.items("tunnels")
                    "inspect" -> open(reply, fields)
                    "attach" -> open(reply.getJSONObject("schema"), JSONObject().put("tunnel", reply.getString("tunnel")))
                    "detach" -> if (fields.optString("tunnel") == source.optString("tunnel")) open(JSONObject(), JSONObject())
                    else -> result = reply
                }
                if (action == "attach" || action == "detach")
                    channels = controlM4(sid, "db", JSONObject().put("action", "status")).items("tunnels")
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                error = when (action) {
                    "inspect" -> "读取失败。检查工作区相对路径、文件和隧道状态。"
                    "attach" -> "未连通。请先建立已认证的本地转发并核对只读权限。"
                    "plan" -> "未生成迁移。请检查同名索引、表定义和可用空间。"
                    "explain" -> "未取得执行计划。请检查字段类型和只读权限。"
                    else -> "请检查会话连接后刷新。"
                }
            } finally { busy = false }
        }
    }
    LaunchedEffect(sid, revision) { run("status") }
    M4Card {
        M4Heading("数据库工作台", HIcons.Database, "只读检查")
        LabChoices(listOf("SQLite", "PostgreSQL", "Redis"), dialect, !busy) {
            dialect = it
            port = ""
            open(JSONObject(), JSONObject())
            error = ""
        }
        if (dialect == 0) {
            HTextField(path, { path = it.take(512) }, Modifier.testTag("db-file"), label = "项目内的数据库文件",
                placeholder = "例如 data/project.db", mono = true)
            M4Action("读取结构", Modifier.fillMaxWidth().testTag("db-open"), HIcons.Folder, active = true,
                enabled = !busy && path.isNotBlank()) { run("inspect", JSONObject().put("path", path.trim())) }
        } else {
            val kind = if (dialect == 1) "postgres" else "redis"
            M4Note("仅连接你在 127.0.0.1 建立的开发隧道。请先在转发端完成认证。通道只对本会话可见，30 分钟后失效。")
            HTextField(port, { port = it.filter(Char::isDigit).take(5) }, label = "转发端口", keyboardType = KeyboardType.Number)
            if (dialect == 1) {
                HTextField(database, { database = it.take(63) }, label = "数据库名")
                HTextField(role, { role = it.take(63) }, label = "只读角色")
            } else M4Note("只看键数量、过期数量与平均剩余时间。")
            M4Action("连接并检查", Modifier.fillMaxWidth(), HIcons.Link, active = true,
                enabled = !busy && (port.toIntOrNull() ?: 0) in 1024..65535 &&
                    (dialect == 2 || (role.isNotBlank() && database.isNotBlank()))) {
                val e = JSONObject().put("dialect", kind).put("port", port.toInt())
                if (dialect == 1) e.put("user", role).put("database", database)
                run("attach", e)
            }
            channels.filter { it.optString("dialect") == kind }.forEach { channel ->
                val key = channel.optString("tunnel")
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    M4Action("端口 " + channel.optInt("port"), Modifier.weight(1f), active = source.optString("tunnel") == key,
                        enabled = !busy) { run("inspect", JSONObject().put("tunnel", key)) }
                    M4Action("断开", enabled = !busy) { run("detach", JSONObject().put("tunnel", key)) }
                }
            }
        }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth(), color = M4Mint)
        if (error.isNotBlank()) M4Note(error, tint = c.danger)
    }
    if (schema.optString("dialect") == "redis") M4Card {
        M4Heading("键空间", HIcons.Chart, schema.optLong("total").toString() + " 个键")
        schema.items("keyspaces").forEach {
            M4Label(it.optString("name"))
            M4Note("键 " + it.optLong("keys") + " · 设置过期 " + it.optLong("expiring") +
                " · 平均剩余 " + it.optLong("avgTtlMs")/1000 + " 秒")
        }
        if (schema.optBoolean("partial")) M4Note("展示前 128 个键空间。")
    }
    if (schema.has("tables")) M4Card {
        M4Heading("数据结构", HIcons.Layers, schema.items("tables").size.toString() + " 张表")
        M4Note(source.optString("path").ifBlank { "本地隧道 · " + source.optString("tunnel").take(8) })
        if (active.isBlank()) M4Note("没有可见表，请核对文件或授权。")
        else key(schema) {
            SchemaRelationExplorer(schema, active, field, {
                if (!busy) navigate(it)
            }, { if (!busy) { field = it; result = JSONObject() } })
        }
    }
    if (field.isNotEmpty()) M4Card {
        M4Heading("查询诊断", HIcons.Search)
        M4Note("按 " + active + "." + field + " 筛选。使用示例值查看计划，不提取业务行。")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            M4Action("查看执行计划", Modifier.weight(1f).testTag("db-explain"), active = true, enabled = !busy) {
                val filter = JSONObject().put("column", field).put("op", "eq")
                run("explain", JSONObject(source.toString()).put("query", JSONObject().put("table", active).put("filter", filter)))
            }
            M4Action("索引迁移草案", Modifier.weight(1f).testTag("db-plan"), enabled = !busy) {
                val change = JSONObject().put("kind", "create_index").put("table", active).put("column", field)
                run("plan", JSONObject(source.toString()).put("change", change))
            }
        }
        if (result.has("steps")) {
            if (result.optBoolean("fullScan")) M4Label("包含全表扫描", c.warning) else M4Label("执行计划已生成")
            LabCode(result.optString("sql") + "\n\n" + result.optJSONArray("steps").strings().joinToString("\n"))
        }
        if (result.has("up")) {
            M4Label(if (result.optBoolean("verified")) "副本正反向预演通过" else "草案 · 未执行")
            LabCode("-- up\n" + result.optString("up") + "\n\n-- down\n" + result.optString("down"))
            M4Note("源数据库未改动。执行脚本前请在开发副本验证。")
        }
        if (error.isNotEmpty() && schema.has("tables")) M4Note(error, tint = c.danger)
    }
}
