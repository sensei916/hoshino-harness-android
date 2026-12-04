package app.hoshino.harness.ui.tools

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.hoshino.harness.phone.ComponentControls
import app.hoshino.harness.ui.components.BtnStyle
import app.hoshino.harness.ui.components.HButton
import app.hoshino.harness.ui.components.HDialog
import app.hoshino.harness.ui.components.HSheet
import app.hoshino.harness.ui.components.HTextField
import app.hoshino.harness.ui.components.ListRow
import kotlinx.coroutines.launch
import org.json.JSONObject

@Composable
internal fun ComponentControlsSheet(pkg: String, close: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var rows by remember(pkg) { mutableStateOf(JSONObject()) }
    var inspection by remember(pkg) { mutableStateOf(JSONObject()) }
    var query by remember(pkg) { mutableStateOf("") }
    var reload by remember(pkg) { mutableIntStateOf(0) }
    var offset by remember(pkg) { mutableIntStateOf(0) }
    var message by remember(pkg) { mutableStateOf("") }
    var selected by remember(pkg) { mutableStateOf<JSONObject?>(null) }
    var busy by remember { mutableStateOf(false) }
    suspend fun call(action: String, component: String? = null) = ComponentControls.call(context,
        JSONObject().put("action", action).put("package", pkg).put("component", component).put("offset", offset))
    LaunchedEffect(pkg, reload, offset) {
        rows = call("list")
        inspection = call("inspect")
    }
    fun change(action: String, name: String? = null) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                val result = call(action, name)
                message = if (result.optBoolean("ok")) "已核对组件状态。" else result.optString("error").ifBlank {
                    "有 ${result.optInt("remaining")} 个组件仍待恢复。"
                }
                reload++
                selected = null
            } finally { busy = false }
        }
    }
    HSheet(close, title = "组件和安全检查") {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(pkg)
            if (inspection.optBoolean("ok")) {
                Text("导出的组件 ${inspection.optInt("exported_components")} 个")
                val permissions = inspection.optJSONArray("sensitive_permissions")
                if (permissions != null) for (index in 0 until permissions.length()) {
                    val permission = permissions.getJSONObject(index)
                    ListRow(permission.getString("permission"), value = if (permission.optBoolean("granted")) "已授权" else "已声明")
                }
            }
            if (message.isNotBlank()) Text(message)
            rows.optString("error").takeIf { it.isNotBlank() }?.let { Text(it) }
            if (rows.optBoolean("can_change")) HButton("ART 预编译", {
                scope.launch {
                    val result = app.hoshino.harness.phone.SceneTuning.call(context, JSONObject().put("action", "compile").put("package", pkg))
                    message = result.optString(if (result.optBoolean("ok")) "state" else "error")
                }
            }, enabled = !busy)
            HTextField(query, { query = it }, label = "筛选当前页组件")
            val components = rows.optJSONArray("components")
            if (components != null) for (index in 0 until components.length()) {
                val item = components.getJSONObject(index)
                val name = item.getString("name")
                if (!name.contains(query, true)) continue
                ListRow(name.substringAfterLast('.'), subtitle = name, value = item.getString("type"),
                    showChevron = rows.optBoolean("can_change"),
                    onClick = if (rows.optBoolean("can_change")) ({ selected = item }) else null)
            }
            if (offset > 0) HButton("上一页", { offset -= 120 })
            if (offset + 120 < rows.optInt("total")) HButton("下一页", { offset += 120 })
            HButton("还原组件改动", { change("restore") }, enabled = !busy)
        }
    }
    selected?.let { item ->
        val name = item.getString("name")
        val enabled = item.optInt("state") == 1 || item.optInt("state") == 0 && item.optBoolean("manifest_enabled")
        val label = if (enabled) "禁用" else "启用"
        HDialog("是否${label}组件", onDismiss = { selected = null }, confirmText = label, onConfirm = {
            change(if (enabled) "disable" else "enable", name)
        }) {
            Text("$name\n系统执行前会保存还原点。")
            HButton("恢复应用默认状态", { change("default", name) }, style = BtnStyle.Ghost, enabled = !busy)
        }
    }
}
