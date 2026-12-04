package app.hoshino.harness.ui.tools

import android.app.Activity
import android.net.VpnService
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.hoshino.harness.phone.FirewallRule
import app.hoshino.harness.phone.LocalFirewall
import app.hoshino.harness.ui.components.BtnStyle
import app.hoshino.harness.ui.components.HButton
import app.hoshino.harness.ui.components.HSheet
import app.hoshino.harness.ui.components.HSwitch
import app.hoshino.harness.ui.components.HTextField
import app.hoshino.harness.ui.components.ListRow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun LocalFirewallSheet(close: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by LocalFirewall.state.collectAsState()
    var rules by remember { mutableStateOf(listOf<FirewallRule>()) }
    var pkg by remember { mutableStateOf("") }
    var wifi by remember { mutableStateOf(false) }
    var mobile by remember { mutableStateOf(false) }
    var dark by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    LaunchedEffect(context) { rules = withContext(Dispatchers.IO) { LocalFirewall.rules(context) } }
    fun start() { runCatching { LocalFirewall.start(context) }.onFailure { error = "无法启动本地 VPN，请检查系统 VPN 设置。" } }
    val approval = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (it.resultCode == Activity.RESULT_OK) start()
    }
    HSheet(close, title = "本地应用防火墙") {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("匹配规则的应用由本机 VPN 拦截。使用系统 VPN 插槽。")
            HButton(if (state.enabled) "关闭防火墙" else "启用防火墙", {
                if (state.enabled) LocalFirewall.stop(context)
                else {
                    val needed = VpnService.prepare(context)
                    if (needed == null) start() else approval.launch(needed)
                }
            }, style = BtnStyle.Primary)
            if (state.enabled) Text("正在拦截 ${state.blocked.size} 个应用。")
            state.problem?.let { Text(it) }
            HTextField(pkg, { pkg = it.take(255) }, label = "应用包名")
            ListRow("阻止 Wi-Fi", trailing = { HSwitch(wifi, { wifi = it }) })
            ListRow("阻止蜂窝数据", trailing = { HSwitch(mobile, { mobile = it }) })
            ListRow("息屏时阻止联网", trailing = { HSwitch(dark, { dark = it }) })
            HButton("保存规则", {
                val rule = FirewallRule(pkg.trim(), wifi, mobile, dark)
                scope.launch {
                    runCatching {
                        withContext(Dispatchers.IO) {
                            LocalFirewall.save(context, rule)
                            LocalFirewall.rules(context)
                        }
                    }.onSuccess { rules = it; error = "" }.onFailure { error = "无法保存。请核对包名，系统关键应用不能拦截。" }
                }
            }, enabled = pkg.isNotBlank())
            if (error.isNotBlank()) Text(error)
            rules.forEach { rule ->
                val labels = listOfNotNull("Wi-Fi".takeIf { rule.wifi }, "蜂窝".takeIf { rule.mobile }, "息屏".takeIf { rule.dark })
                ListRow(rule.packageName, subtitle = labels.joinToString(" · "), showChevron = true, onClick = {
                    pkg = rule.packageName
                    wifi = rule.wifi
                    mobile = rule.mobile
                    dark = rule.dark
                })
            }
        }
    }
}
