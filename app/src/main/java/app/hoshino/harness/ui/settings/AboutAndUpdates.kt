package app.hoshino.harness.ui.settings

import app.hoshino.harness.about.AppUpdates
import app.hoshino.harness.about.HoshinoRepo
import app.hoshino.harness.about.ReleaseInfo
import app.hoshino.harness.about.UpdateUi
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.foundation.layout.size
import app.hoshino.harness.ui.components.BtnStyle
import app.hoshino.harness.ui.components.GroupCard
import app.hoshino.harness.ui.components.HButton
import app.hoshino.harness.ui.components.HSettingsSwitch
import app.hoshino.harness.ui.components.Hairline
import app.hoshino.harness.ui.components.HoshinoMark
import app.hoshino.harness.ui.components.ListRow
import app.hoshino.harness.ui.components.PageScaffold
import app.hoshino.harness.ui.components.Segmented
import app.hoshino.harness.ui.theme.HIcons
import app.hoshino.harness.ui.theme.HoshinoTheme

@Composable
fun AboutScreen(onBack: () -> Unit) {
    val c = HoshinoTheme.colors
    val t = HoshinoTheme.type
    val uri = LocalUriHandler.current
    val context = LocalContext.current
    val updates = remember { AppUpdates.get(context) }
    val version = remember { updates.installed }
    val update by updates.state.collectAsStateWithLifecycle()
    PageScaffold("关于", onBack) {
        Column(Modifier.fillMaxWidth().padding(vertical = 40.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            HoshinoMark(64.dp)
            Spacer(Modifier.height(16.dp))
            Text("Hoshino Harness", style = t.headline, color = c.text)
            Text("版本 ${version.label}", style = t.caption, color = c.text3)
        }
        GroupCard {
            UpdateRows(update, onCheck = updates::check, onInstall = updates::downloadAndInstall, onOpen = { uri.openUri(it) })
        }
        Spacer(Modifier.height(12.dp))
        GroupCard {
            ListRow("开源许可", value = "MIT")
            Hairline()
            ListRow("GitHub", icon = HIcons.Link, showChevron = true, onClick = { uri.openUri(HoshinoRepo.PAGE) })
            Hairline()
            ListRow("第三方许可", subtitle = "Jetpack Compose、Kotlin Coroutines、Shizuku API、Mika（Apache-2.0）等", showChevron = false)
        }
        RunStatsEntry()
        CrashLogEntry()
        Spacer(Modifier.heightIn(min = 24.dp))
    }
}

/** 关于页的检查更新区：检查 → 发现新版本（按 versionCode）→ 下载 → 核对 → 交给系统安装器。 */
@Composable
private fun UpdateRows(state: UpdateUi, onCheck: () -> Unit, onInstall: (ReleaseInfo) -> Unit, onOpen: (String) -> Unit) {
    val busy = state is UpdateUi.Checking || state is UpdateUi.Downloading || state is UpdateUi.Verifying
    val status = when (state) {
        UpdateUi.Idle -> null
        UpdateUi.Checking -> "正在读取 GitHub Releases…"
        is UpdateUi.UpToDate -> "已是最新版本"
        is UpdateUi.Available -> "发现新版本"
        is UpdateUi.Downloading -> "下载中 ${state.percent}%"
        is UpdateUi.Verifying -> "正在核对安装包…"
        is UpdateUi.HandedToInstaller -> "已核对通过，请在系统安装界面确认"
        is UpdateUi.Failed -> "未完成"
    }
    ListRow("检查更新", subtitle = "读取本仓库 GitHub Releases（含预发布）", value = status, onClick = if (busy) null else onCheck)
    val release = when (state) {
        is UpdateUi.Available -> state.release
        is UpdateUi.Downloading -> state.release
        is UpdateUi.Verifying -> state.release
        is UpdateUi.HandedToInstaller -> state.release
        is UpdateUi.Failed -> state.release
        else -> null
    }
    if (release != null) {
        Hairline()
        val size = "%.1f MB".format(release.apkSize / 1_000_000.0)
        val retry = state is UpdateUi.Failed
        val action: (@Composable RowScope.() -> Unit)? = if (state is UpdateUi.Available || retry) {
            { HButton(if (retry) "重试" else "下载并安装", { onInstall(release) }, style = BtnStyle.Primary, compact = true) }
        } else null
        ListRow(
            release.name,
            subtitle = "versionCode ${release.versionCode}${if (release.prerelease) " · 预发布" else ""} · ${release.apkName} · $size",
            onClick = { onOpen(release.pageUrl) },
            trailing = action,
        )
    }
    if (state is UpdateUi.Failed) {
        Hairline()
        Text(state.message, style = HoshinoTheme.type.caption, color = HoshinoTheme.colors.danger, modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp))
    }
}


/** m2.11：悬浮球 智能 / 常驻 / 关闭，一处切换即时生效（也可在下拉快捷开关里切）。 */
@Composable
fun BallModeRow() {
    val context = LocalContext.current
    val setting = remember { app.hoshino.harness.phone.PhoneBallMode.of(context) }
    val mode by setting.mode.collectAsStateWithLifecycle()
    Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
        Text("桌面悬浮球", style = app.hoshino.harness.ui.theme.HoshinoTheme.type.body, color = app.hoshino.harness.ui.theme.HoshinoTheme.colors.text)
        Text(mode.hint, style = app.hoshino.harness.ui.theme.HoshinoTheme.type.caption, color = app.hoshino.harness.ui.theme.HoshinoTheme.colors.text2, modifier = Modifier.padding(top = 2.dp, bottom = 8.dp))
        Segmented(app.hoshino.harness.phone.BallMode.entries, mode, { it.label }, { setting.set(it) }, Modifier.fillMaxWidth())
        // m2.12：淡出后缩进屏幕边只露半个球，不挡 App 的返回键/侧边按钮；需要你时自动完整弹出
        val tuck = remember { app.hoshino.harness.phone.PhoneBallTuck.of(context) }
        val tucked by tuck.on.collectAsStateWithLifecycle()
        Row(Modifier.fillMaxWidth().padding(top = 10.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("吸边半隐藏", style = app.hoshino.harness.ui.theme.HoshinoTheme.type.body, color = app.hoshino.harness.ui.theme.HoshinoTheme.colors.text)
                Text("不碰它 3 秒后缩进屏幕边，只露半个；球上显示已做步数", style = app.hoshino.harness.ui.theme.HoshinoTheme.type.caption, color = app.hoshino.harness.ui.theme.HoshinoTheme.colors.text2)
            }
            HSettingsSwitch(tucked, { tuck.set(it) }, enabled = mode != app.hoshino.harness.phone.BallMode.Off)
        }
    }
}

/**
 * m2.25：内核状态文字 + 色调（0 成功 / 1 进行中 / 2 出错 / 3 未运行）。m2.23 前不论内核是没启动还是在重启，一律显示「重启中…」。
 */
internal fun kernelStatusLabel(running: Boolean, phase: String): Pair<String, Int> = when {
    running -> "运行中" to 0
    phase == "启动中" -> "启动中…" to 1
    phase == "重新连接" -> "重新连接中…" to 1
    phase == "崩溃" -> "已退出，正在自动重启" to 2
    else -> "未运行" to 3
}
