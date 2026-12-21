package app.hoshino.harness.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.hoshino.harness.core.DshHarnessClient
import app.hoshino.harness.core.KernelKeepAlive
import app.hoshino.harness.core.KernelPrewarm
import app.hoshino.harness.ui.components.GroupCard
import app.hoshino.harness.ui.components.HSheet
import app.hoshino.harness.ui.components.HSettingsSwitch
import app.hoshino.harness.ui.components.Hairline
import app.hoshino.harness.ui.components.ListRow
import app.hoshino.harness.ui.components.SectionLabel
import app.hoshino.harness.ui.components.Segmented
import app.hoshino.harness.ui.components.Tag
import app.hoshino.harness.ui.theme.HIcons
import app.hoshino.harness.ui.theme.HoshinoTheme
import dev.hoshino.bridge.FastStartPolicy
import dev.hoshino.bridge.KernelStartLevel
import dev.hoshino.bridge.formatMs

/** m2.22 内核「秒连接」设置：最近一次冷启动分段耗时、启动加速、进程启动即预热、后台保活时长。只用 m2.21 设计系统组件。 */
@Composable
fun KernelStartupSection(client: DshHarnessClient?) {
    if (client == null) return
    val context = LocalContext.current
    val c = HoshinoTheme.colors
    val state by remember(client) { client.runtime.state }.collectAsStateWithLifecycle()
    var revision by remember { mutableIntStateOf(0) }
    val report = remember(revision, state.startupSummary, state.phase) { client.runtime.startupReport() }
    val fast = remember(revision, state.phase) { client.runtime.fastStart.load() }
    var prewarm by remember { mutableStateOf(KernelPrewarm.enabled(context)) }
    var keepAlive by remember { mutableStateOf(KernelKeepAlive.option(context)) }
    var details by remember { mutableStateOf(false) }
    val last = report?.optJSONObject("last")
    val total = last?.let { if (it.isNull("toConnectedMs")) null else it.optLong("toConnectedMs") }

    SectionLabel("启动与常驻")
    GroupCard {
        if (state.phase == "崩溃") {
            ListRow(
                "重新启动内核",
                icon = HIcons.Refresh,
                subtitle = when {
                    state.startupSummary.startsWith("本地握手") -> "本地连接未完成，点此重试"
                    state.startupSummary.startsWith("内核退出") -> "内核意外退出，点此重试"
                    else -> "内核启动失败，点此重试"
                },
                onClick = { client.startKernel() },
            )
            Hairline()
        }
        ListRow(
            "最近一次冷启动",
            icon = HIcons.Gauge,
            subtitle = last?.let { "${it.optString("levelLabel")}${if (it.optBoolean("rootfsExtracted")) " · 含首次解压" else ""}${if (it.optString("compileCache") == "on") " · 编译缓存" else ""}" } ?: "还没有记录，下次启动后显示",
            value = total?.let { formatMs(it) } ?: if (last?.optString("outcome") == "failed") "失败" else "—",
            showChevron = last != null,
            onClick = if (last != null) ({ details = true }) else null,
        )
        Hairline()
        ListRow(
            "启动加速",
            icon = HIcons.Bolt,
            subtitle = if (!fast.enabled) "已关闭：使用旧版启动参数" else when (fast.level) {
                KernelStartLevel.Fast -> "proot seccomp 加速 + Node 编译缓存；连续失败会自动回退"
                else -> "本机已自动回退到「${fast.level.label}」，可点右侧重试"
            },
            trailing = { HSettingsSwitch(fast.enabled, { on -> client.runtime.fastStart.update { if (on) FastStartPolicy.reset(it) else it.copy(enabled = false) }; revision++ }) },
        )
        if (fast.enabled && fast.level != KernelStartLevel.Fast) {
            Hairline()
            ListRow("重新尝试加速", icon = HIcons.Refresh, subtitle = "下次启动内核时生效", onClick = { client.runtime.fastStart.update(FastStartPolicy::reset); revision++ })
        }
        Hairline()
        ListRow(
            "打开应用即预热",
            icon = HIcons.Sparkle,
            subtitle = "进程一启动就在后台拉起内核，与界面加载并行；开机与更新后也预热",
            trailing = { HSettingsSwitch(prewarm, { v -> prewarm = v; KernelPrewarm.set(context, v) }) },
        )
    }
    Spacer(Modifier.height(12.dp))
    GroupCard {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
            Row { Text("后台保活", style = HoshinoTheme.type.body, color = c.text, modifier = Modifier.weight(1f)); Tag(keepAlive.label) }
            Spacer(Modifier.height(4.dp))
            Text(
                if (keepAlive == KernelKeepAlive.Option.Always) "退到后台内核一直留着，重新打开直接复用，不用等（有常驻通知）"
                else "退到后台且没有任务在跑，${keepAlive.label.removePrefix("退出即停").ifEmpty { "约 15 秒" }}后停掉内核省电；下次打开需重新启动内核",
                style = HoshinoTheme.type.caption, color = c.text2,
            )
            Spacer(Modifier.height(10.dp))
            Segmented(
                KernelKeepAlive.Option.entries, keepAlive,
                { when (it) { KernelKeepAlive.Option.Always -> "一直"; KernelKeepAlive.Option.TwoHours -> "2小时"; KernelKeepAlive.Option.HalfHour -> "30分"; KernelKeepAlive.Option.TenMinutes -> "10分"; KernelKeepAlive.Option.OnExit -> "退出即停" } },
                { keepAlive = it; KernelKeepAlive.set(context, it) },
                Modifier.fillMaxWidth(),
            )
        }
    }

    if (details && last != null) {
        HSheet(onDismiss = { details = false }, title = "冷启动分段耗时") {
            val segments = last.optJSONArray("segments")
            GroupCard {
                if (segments != null) for (i in 0 until segments.length()) {
                    val s = segments.getJSONObject(i)
                    if (i > 0) Hairline()
                    ListRow(s.optString("label"), value = formatMs(s.optLong("ms")))
                }
            }
            Text(
                "从请求启动内核算起。会话列表与历史不等内核：未连接时直接读本机缓存与会话日志，发出的消息排队、连上后自动发送。AI 可用 self_inspect 或读 /root/.hoshino/runtime/startup.json 查看同一份数据。",
                style = HoshinoTheme.type.caption, color = c.text3, modifier = Modifier.padding(16.dp),
            )
        }
    }
}
