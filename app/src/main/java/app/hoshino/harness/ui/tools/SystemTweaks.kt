package app.hoshino.harness.ui.tools

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.hoshino.harness.phone.AppTweaks
import app.hoshino.harness.phone.RomFamily
import kotlin.math.roundToInt
import app.hoshino.harness.phone.TweaksRunner
import app.hoshino.harness.ui.components.BtnStyle
import app.hoshino.harness.ui.components.GroupCard
import app.hoshino.harness.ui.components.HButton
import app.hoshino.harness.ui.components.HSwitch
import app.hoshino.harness.ui.components.HTextField
import app.hoshino.harness.ui.components.Hairline
import app.hoshino.harness.ui.components.ListRow
import app.hoshino.harness.ui.components.SectionLabel
import app.hoshino.harness.ui.components.Segmented
import app.hoshino.harness.ui.theme.HoshinoTheme
import kotlinx.coroutines.launch

@Composable
internal fun SystemTweaks(ready: Boolean, onMessage: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    fun run(label: String, cmd: String) = scope.launch { val r = TweaksRunner.run(context, cmd); onMessage(if (r.ok) "$label：已生效" else "$label：失败 ${r.output.take(80)}") }
    val rom = remember { RomFamily.current() }
    val romVersion by androidx.compose.runtime.produceState<String?>(null, rom, ready) {
        value = if (ready && rom.versionProperties.isNotEmpty()) rom.version(context) else null
    }
    val rates = remember {
        context.getSystemService(android.hardware.display.DisplayManager::class.java).getDisplay(android.view.Display.DEFAULT_DISPLAY)
            ?.supportedModes?.map { it.refreshRate.roundToInt() }?.filter { it in 30..240 }?.distinct()?.sorted().orEmpty()
    }
    var dpi by remember { mutableStateOf("") }
    var resolution by remember { mutableStateOf("") }
    val pending by app.hoshino.harness.phone.DisplayTrial.pending.collectAsState()
    var seconds by remember { mutableStateOf(0) }
    LaunchedEffect(pending) {
        while (true) {
            val deadline = pending?.expires ?: 0L
            val remaining = (deadline - android.os.SystemClock.elapsedRealtime()).coerceAtLeast(0)
            seconds = ((remaining + 999) / 1000).toInt()
            if (seconds == 0) break
            kotlinx.coroutines.delay(250)
        }
    }
    fun tryDisplay(setting: app.hoshino.harness.phone.DisplaySetting, value: String) {
        scope.launch {
            val result = app.hoshino.harness.phone.DisplayTrial.start(context, setting, value)
            onMessage(result.output)
        }
    }
    Column(Modifier.verticalScroll(rememberScrollState())) {
        SectionLabel("场景调优")
        GroupCard(Modifier.padding(horizontal = 16.dp)) {
            var applying by remember { mutableStateOf(false) }
            fun tune(action: String, name: String = "") {
                if (applying) return
                applying = true
                scope.launch {
                    try {
                        val choice = org.json.JSONObject().put("action", action).put("profile", name)
                        val result = app.hoshino.harness.phone.SceneTuning.call(context, choice)
                        onMessage(result.optString(if (result.optBoolean("ok")) "state" else "error"))
                    } finally { applying = false }
                }
            }
            app.hoshino.harness.phone.SceneTuning.Profile.entries.forEach { profile ->
                ListRow(profile.label, showChevron = !applying, onClick = if (applying) null else ({ tune("apply", profile.name) }))
            }
            ListRow("恢复调优前的设置", showChevron = !applying, onClick = if (applying) null else ({ tune("restore") }))
        }
        SectionLabel("系统与通道")
        GroupCard(Modifier.padding(horizontal = 16.dp)) {
            ListRow(listOfNotNull(rom.label, romVersion).joinToString(" "),
                subtitle = "Android ${android.os.Build.VERSION.RELEASE} · ${rom.batterySettings}")
            ListRow("打开系统电池设置", showChevron = true, onClick = {
                runCatching { context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
                    .onFailure { onMessage("设备未提供此设置入口") }
            })
        }
        GroupCard(Modifier.padding(horizontal = 16.dp)) {
            val rootAvailable = remember { app.hoshino.harness.phone.RootShell.available() }
            var useRoot by remember { mutableStateOf(app.hoshino.harness.phone.RootShell.enabled(context)) }
            ListRow("已 root 时用 root 执行", subtitle = if (rootAvailable) "检测到 su：打开后玩机命令（含 AI 调用）以 root 运行，失败自动退回 shell 权限" else "没检测到 su，当前用 Shizuku / 内置无线调试助手的 shell 权限（免 root 已覆盖绝大多数玩法）",
                trailing = { HSwitch(useRoot, { useRoot = it; app.hoshino.harness.phone.RootShell.setEnabled(context, it) }, enabled = rootAvailable) })
            Hairline()
            ListRow("让 AI 直接玩机", subtitle = "在对话里说「把抖音冻了」「关掉蓝牙打开勿扰」「哪些应用在后台偷跑」，AI 会调用同一套工具执行；清数据、卸载每次都会先问你。")
        }
        SectionLabel("冻结方式")
        GroupCard(Modifier.padding(horizontal = 16.dp)) {
            var mode by remember { mutableStateOf(TweaksRunner.freezeMode(context)) }
            Column(Modifier.padding(12.dp)) {
                Segmented(AppTweaks.FreezeMode.entries, mode, { it.label.substringBefore("（") }, { mode = it; TweaksRunner.setFreezeMode(context, it) }, Modifier.fillMaxWidth())
                Text(mode.hint + "。每次冻结后都会回读应用状态，没生效会如实告诉你。", style = HoshinoTheme.type.caption, color = HoshinoTheme.colors.text2, modifier = Modifier.padding(top = 6.dp))
                Text("小米 / 澎湃 OS：如果「禁用」总被拦，在 开发者选项 里打开「USB 调试（安全设置）」即可放开；不想开就用「挂起」。", style = HoshinoTheme.type.caption, color = HoshinoTheme.colors.text3, modifier = Modifier.padding(top = 4.dp))
            }
        }
        SectionLabel("动画速度")
        GroupCard(Modifier.padding(horizontal = 16.dp)) {
            Row(Modifier.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("关闭" to 0f, "0.5×" to 0.5f, "默认" to 1f, "1.5×" to 1.5f).forEach { (l, s) -> HButton(l, { run("动画 $l", AppTweaks.animationScale(s)) }, compact = true, enabled = ready) }
            }
        }
        if (rates.isNotEmpty()) {
            SectionLabel("刷新率")
            GroupCard(Modifier.padding(horizontal = 16.dp)) {
                Row(Modifier.horizontalScroll(rememberScrollState()).padding(12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    (listOf("自动" to "reset") + rates.map { "$it Hz" to it.toString() }).forEach { (label, value) ->
                        val plan = app.hoshino.harness.phone.SystemTweaks.plan("refresh_rate", value)
                        if (plan is app.hoshino.harness.phone.SystemTweaks.Plan.Shell) HButton(label, {
                            scope.launch {
                                val result = app.hoshino.harness.phone.AgentTweaks.handle(context,
                                    org.json.JSONObject().put("op", "setting").put("setting", "refresh_rate").put("value", value))
                                onMessage(if (result.optBoolean("ok")) "刷新率设置已回读"
                                    else result.optString("error", "设备未采用该刷新率设置"))
                            }
                        }, compact = true, enabled = ready)
                    }
                }
            }
        }
        SectionLabel("屏幕设置试用")
        GroupCard(Modifier.padding(horizontal = 16.dp)) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("更改后有 15 秒确认。看不清或离开页面时，设备会恢复原值。", style = HoshinoTheme.type.caption, color = HoshinoTheme.colors.text2)
                pending?.takeIf { seconds > 0 }?.let { trial ->
                    HButton("保留${trial.setting.label} · ${seconds} 秒", {
                        scope.launch {
                            onMessage(if (app.hoshino.harness.phone.DisplayTrial.confirm(context, trial.id)) "已保留" else "确认超时或失败，设备将恢复原值")
                        }
                    }, style = BtnStyle.Primary)
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    HTextField(dpi, { dpi = it.filter(Char::isDigit).take(3) }, Modifier.weight(1f), label = "屏幕密度", placeholder = "400")
                    val setting = app.hoshino.harness.phone.DisplaySetting.Density
                    HButton("试用", { tryDisplay(setting, dpi) }, compact = true, enabled = ready && seconds == 0 && setting.accepts(dpi))
                    HButton("恢复默认", { tryDisplay(setting, "reset") }, compact = true, enabled = ready && seconds == 0)
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    HTextField(resolution, { resolution = it.filter { ch -> ch.isDigit() || ch == 'x' }.take(9) }, Modifier.weight(1f), label = "分辨率", placeholder = "1080x2400")
                    val setting = app.hoshino.harness.phone.DisplaySetting.Size
                    HButton("试用", { tryDisplay(setting, resolution) }, compact = true, enabled = ready && seconds == 0 && setting.accepts(resolution))
                    HButton("恢复默认", { tryDisplay(setting, "reset") }, compact = true, enabled = ready && seconds == 0)
                }
            }
        }
        SectionLabel("开发与显示")
        GroupCard(Modifier.padding(horizontal = 16.dp)) {
            ListRow("显示触摸点", onClick = null, trailing = {
                Row { HButton("开", { run("显示触摸点", AppTweaks.showTouches(true)) }, compact = true, enabled = ready); HButton("关", { run("显示触摸点", AppTweaks.showTouches(false)) }, style = BtnStyle.Ghost, compact = true, enabled = ready) }
            })
            Hairline()
            ListRow("充电时保持亮屏", onClick = null, trailing = {
                Row { HButton("开", { run("充电亮屏", AppTweaks.stayAwakeCharging(true)) }, compact = true, enabled = ready); HButton("关", { run("充电亮屏", AppTweaks.stayAwakeCharging(false)) }, style = BtnStyle.Ghost, compact = true, enabled = ready) }
            })
        }
        Text("所有改动都记在本机审计日志里；需要恢复时点对应的「默认 / 关 / 恢复」。", style = HoshinoTheme.type.caption, color = HoshinoTheme.colors.text3, modifier = Modifier.padding(16.dp))
    }
}
