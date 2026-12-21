package app.hoshino.harness.ui.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import app.hoshino.harness.core.ManagedPolicyStatus
import app.hoshino.harness.phone.PhoneAccessibilityService
import app.hoshino.harness.phone.FpsMath
import app.hoshino.harness.phone.PhoneConsent
import app.hoshino.harness.phone.PhoneDisplayFps
import app.hoshino.harness.phone.PhoneController
import app.hoshino.harness.phone.ocr.OcrModels
import app.hoshino.harness.ui.components.BtnStyle
import app.hoshino.harness.ui.components.GroupCard
import app.hoshino.harness.ui.components.HButton
import app.hoshino.harness.ui.components.HCheckbox
import app.hoshino.harness.ui.components.HSettingsSlider
import app.hoshino.harness.ui.components.Hairline
import app.hoshino.harness.ui.components.ListRow
import app.hoshino.harness.ui.components.PageScaffold
import app.hoshino.harness.ui.components.SectionLabel
import app.hoshino.harness.ui.components.Tag
import app.hoshino.harness.ui.components.ThinProgress
import app.hoshino.harness.ui.theme.HoshinoTheme
import dev.hoshino.bridge.phone.shell.PhoneChannel
import dev.hoshino.bridge.phone.shell.PhoneServices
import kotlinx.coroutines.launch
import org.json.JSONObject

/** This page can show settings or start a manually authorized external connection; it cannot pair ADB. */
@Composable
fun PhoneSetupScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val c = HoshinoTheme.colors
    val scope = rememberCoroutineScope()
    val services = remember { PhoneServices.of(context) }
    val channel by services.channel.collectAsState()
    val a11y by PhoneAccessibilityService.instance.collectAsState()
    val ocrState by remember { OcrModels.stateFlow(context) }.collectAsState()
    val ocrProgress by OcrModels.progress.collectAsState()
    var policyStatus by remember { mutableStateOf(ManagedPolicyStatus.unknown) }
    var message by remember { mutableStateOf<String?>(null) }
    var connecting by remember { mutableStateOf(false) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { policyStatus = ManagedPolicyStatus.read(context) }

    PageScaffold("设置手机操作", onBack, subtitle = "设备权限由你手动开启") {
        SectionLabel("外部手机操作")
        GroupCard {
            Column(Modifier.padding(vertical = 6.dp)) {
                Hint("已移除应用内的无线调试和自动修复。需要操作这台手机时，请先在系统中手动授权外部 Shizuku 和 Hoshino 无障碍服务。电脑演示配对不需要这两项。")
                Hint(if (channel == PhoneChannel.Shizuku) "外部服务已连接" else "外部服务未连接")
                Row(Modifier.padding(horizontal = 16.dp)) {
                    HButton(if (connecting) "连接中" else "检查外部连接", {
                        if (!connecting) scope.launch {
                            connecting = true
                            try { message = if (services.ensure() == null) "外部服务未就绪或未授权" else "已连接" }
                            finally { connecting = false }
                        }
                    }, compact = true)
                    HButton("无障碍设置", {
                        runCatching { context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
                    }, style = BtnStyle.Ghost, compact = true)
                }
                Hint(if (a11y == null) "无障碍未开启" else "无障碍已连接")
            }
        }
        SectionLabel("虚拟屏控制与光标")
        val phoneConsent = remember { app.hoshino.harness.phone.PhoneConsent.of(context) }
        val permissions by phoneConsent.state.collectAsState()
        GroupCard {
            Hint("286 默认自由放行：支持后台自动打开与跨 App 跳转、连续批处理与实时光标标注，不再强制停批或逐项弹窗；随时可在对话、小窗、全屏或悬浮球点击「停止」或「接管」。")
            HButton(if (permissions.visibleControl) "关闭虚拟屏小鼠标光标" else "开启虚拟屏小鼠标光标", {
                app.hoshino.harness.phone.PhoneController.of(context).clearGuide()
                phoneConsent.save(permissions.copy(confirmed = true, visibleControl = !permissions.visibleControl))
            }, compact = true, modifier = Modifier.padding(horizontal = 16.dp))
        }
        SectionLabel("文字识别")
        GroupCard {
            Hint("有的 App 自己画界面，无障碍读不到字时用开源 OCR（PaddleOCR PP-OCRv4 + ONNX Runtime）补读，完全在本机运行。模型约 15.6 MB，只在你点下载时联网一次并校验 SHA-256。")
            when (ocrState) {
                OcrModels.State.Ready -> Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) { Tag("已就绪", color = c.success); HButton("删除模型", { OcrModels.delete(context) }, style = BtnStyle.Ghost, compact = true) }
                OcrModels.State.Downloading -> ThinProgress(ocrProgress, Modifier.fillMaxWidth().padding(16.dp))
                else -> HButton("下载文字识别模型（15.6 MB）", { scope.launch { message = OcrModels.download(context)?.let { "下载失败：$it" } ?: "文字识别已就绪" } }, compact = true, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
            }

        }
        SectionLabel("Android 管理状态")
        GroupCard {
            Column(Modifier.padding(vertical = 6.dp)) {
                Hint("Hoshino：${policyStatus.hoshino.label}")
                Hint("Dhizuku：${policyStatus.dhizuku.label}")
                Hint("只读系统状态。Hoshino 不会接管设备、申请 Root 或自动继承外部管理权限。")
            }
        }

        SectionLabel("悬浮球")
        GroupCard { BallModeRow() }

        SectionLabel("虚拟屏帧率")
        GroupCard {
            Column(Modifier.padding(vertical = 6.dp)) {
                val fpsSetting = remember { PhoneDisplayFps.of(context) }
                val fps by fpsSetting.fps.collectAsState()
                var fpsDraft by remember(fps) { mutableStateOf(fps.toFloat()) }
                Hint("后台屏画面的采集与悬浮球预览每秒最多 ${FpsMath.snap(fpsDraft)} 帧（${FpsMath.MIN_FPS}–${FpsMath.MAX_FPS}，默认 ${FpsMath.DEFAULT_FPS}）。越高越流畅也越耗电；悬浮面板收起、没人看时自动降到最低（不画预览，采集最多 ${FpsMath.IDLE_CAPTURE_FPS} 帧）。")
                Column(Modifier.padding(horizontal = 16.dp)) {
                    HSettingsSlider(fpsDraft, { fpsDraft = it; fpsSetting.set(FpsMath.snap(it)) }, FpsMath.MIN_FPS.toFloat()..FpsMath.MAX_FPS.toFloat(), steps = FpsMath.SLIDER_STEPS)
                }
                val zeroCopy by fpsSetting.zeroCopy.collectAsState()
                ConsentRow("实验：零拷贝预览（GPU 直出）", "悬浮面板的画面不经过 CPU 拷贝，放大也清晰、更省电；个别机型可能不兼容，出问题关掉即可。下次任务开始时生效。", zeroCopy) { fpsSetting.setZeroCopy(it) }
            }
        }

        SectionLabel("任务期间")
        GroupCard {
            val keepAwake = remember { app.hoshino.harness.phone.PhoneKeepAwakeSetting.of(context) }
            val keepAwakeOn by keepAwake.on.collectAsState()
            ConsentRow("任务期间保持亮屏", "任务结束即释放；不会修改系统亮度。", keepAwakeOn) { keepAwake.set(it) }
        }
        BackgroundGuideSection()
        GroupCard {
            ListRow("诊断", subtitle = message, trailing = { HButton("复制诊断", { copyDiagnosis(context, scope) }, compact = true) })
        }
    }
}

@Composable
private fun Hint(text: String, warn: Boolean = false) {
    val c = HoshinoTheme.colors
    Text(text, style = HoshinoTheme.type.caption, color = if (warn) c.warning else c.text2, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
}

@Composable
private fun ConsentRow(title: String, detail: String, checked: Boolean, enabled: Boolean = true, danger: Boolean = false, onChange: (Boolean) -> Unit) {
    ListRow(title, subtitle = detail, trailing = { if (enabled) HCheckbox(checked, onChange, danger = danger) else Tag("先勾上一项") })
}

private fun copyDiagnosis(context: Context, scope: kotlinx.coroutines.CoroutineScope) {
    scope.launch {
        val report = runCatching { PhoneController.of(context).handle(JSONObject().put("action", "diagnose")) }.getOrElse { JSONObject().put("error", it.message) }
        val text = report.toString(2) + "\n" + PhoneConsent.of(context).auditLines(20).joinToString("\n")
        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Hoshino 手机诊断", text))
    }
}
