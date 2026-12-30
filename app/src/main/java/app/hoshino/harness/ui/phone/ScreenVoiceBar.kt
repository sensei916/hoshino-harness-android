package app.hoshino.harness.ui.phone

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import app.hoshino.harness.phone.*
import app.hoshino.harness.ui.components.*
import app.hoshino.harness.ui.theme.HIcons
import app.hoshino.harness.ui.theme.HoshinoTheme
import app.hoshino.harness.ui.workbench.M4Mint
import app.hoshino.harness.voice.DisplayRecording
import app.hoshino.harness.voice.DisplayVoice
import dev.hoshino.bridge.voice.ScreenCommand
import dev.hoshino.bridge.voice.ScreenCommand.Kind
import kotlinx.coroutines.*

@Composable
internal fun ScreenVoiceBar(controller: PhoneController, display: AgentDisplay, lanes: Set<Int>, switch: (Int) -> Unit,
    stop: () -> Unit, resize: (String) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val life = LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val generation = display.generation
    val take = remember(controller) { InAppTakeover.forLane(controller) }
    val tick by controller.voiceStops.collectAsState()
    var job by remember(display) { mutableStateOf<Job?>(null) }
    var recording by remember(display) { mutableStateOf<DisplayRecording?>(null) }
    var bar by remember { mutableFloatStateOf(0f) }
    var title by remember { mutableStateOf("试说「向上滑动」") }
    var showGuide by remember { mutableStateOf(false) }
    var armedTick by remember(display) { mutableLongStateOf(-1L) }
    val active = job != null
    val listening = recording != null
    fun cancel() {
        job?.cancel()
        title = "已取消"
    }
    DisposableEffect(display, generation) { onDispose { job?.cancel() } }
    LaunchedEffect(life.value) {
        if (life.value != Lifecycle.State.RESUMED && job != null) cancel()
    }
    LaunchedEffect(tick) {
        if (job != null && armedTick >= 0L && controller.voiceStops.value != armedTick) cancel()
    }
    LaunchedEffect(display) {
        if (ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            try { DisplayVoice.warm(ctx) } catch (e: CancellationException) { throw e } catch (_: Exception) { }
        }
    }

    suspend fun execute(command: ScreenCommand, target: VoiceTarget, valid: () -> Boolean): String {
        if (!target.current() || !valid()) return "画面已变，未执行"
        val local = when (command.kind) {
            Kind.Cancel -> "已取消"
            Kind.Pause -> {
                if (take.mode.value == AutoTakeoverModel.Mode.Auto) take.button()
                "已接管，AI 暂停"
            }
            Kind.Resume -> { controller.endManualTakeover(); "已交还 AI" }
            Kind.Stop -> { stop(); "已停止操作" }
            Kind.Resize -> { resize(command.arg); "已调整预览" }
            Kind.Rotate -> {
                controller.setOrientationMode(when(command.arg) {
                    "横" -> OrientationMode.Landscape
                    "竖" -> OrientationMode.Portrait
                    else -> OrientationMode.FollowApp
                })
                "已调整方向"
            }
            Kind.Lane -> {
                if (command.count in lanes) { switch(command.count); "已切屏" } else "目标屏幕未启动"
            }
            else -> null
        }
        if (local != null) return local
        if (!target.apply(command) { !valid() }) return when(command.kind) {
            Kind.Tap, Kind.Hold -> "未找到唯一匹配项"
            Kind.Type -> "请先选中普通输入框"
            Kind.Open -> "未找到唯一匹配的应用"
            else -> "操作未送达"
        }
        return when (command.kind) {
            Kind.Back -> "已返回"
            Kind.Swipe -> "已向" + command.arg + "滑动 " + command.count + " 次"
            Kind.Type -> "已输入文字"
            Kind.Hold -> "已长按"
            Kind.Open -> "已打开应用"
            else -> "已点击"
        }
    }
    fun start() {
        if (job != null || life.value != Lifecycle.State.RESUMED || controller.display.value !== display) return
        if (PhoneTakeover.of(ctx).pending.value != null) { title = "请先处理交接"; return }
        val next = scope.launch(start = CoroutineStart.LAZY) {
            var pressed = false
            try {
                if (!take.voiceDown()) { title = "当前不能接管"; return@launch }
                pressed = true
                val target = controller.voiceTarget(display)
                val bound = controller.voiceStops.value
                armedTick = bound
                val owner = currentCoroutineContext().job
                val valid = { owner.isActive && life.value == Lifecycle.State.RESUMED && controller.voiceStops.value == bound }
                if (!target.bind() || !valid()) { title = "画面已变，未执行"; return@launch }
                val mic = DisplayRecording()
                recording = mic
                title = "请说话"
                val wave = mic.record { level, spoken ->
                    bar = level
                    if (spoken) title = "正在听，停顿后执行"
                }
                recording = null
                if (wave == null) { title = "没听清，请重试"; return@launch }
                val command = try {
                    title = "本机识别中"
                    DisplayVoice.recognize(ctx, wave)
                } finally { wave.fill(0) }
                ensureActive()
                title = if (command == null) "未识别指令，未执行" else execute(command, target, valid)
            } catch (e: CancellationException) { throw e }
            catch (_: IllegalArgumentException) { title = "麦克风被占用或音频异常" }
            catch (_: Exception) { title = "本机识别不可用，请重试" }
            finally {
                if (pressed) {
                    take.touchUp()
                    if (!life.value.isAtLeast(Lifecycle.State.STARTED)) take.leaving()
                }
                recording = null
                bar = 0f
                armedTick = -1L
                job = null
            }
        }
        job = next
        next.start()
    }
    val granted = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        title = if (ok) "已授权，点语音开始" else "需要麦克风权限"
        if (ok) scope.launch { try { DisplayVoice.warm(ctx) } catch (e: CancellationException) { throw e } catch (_: Exception) { } }
    }
    ScreenVoiceStrip(title, active, listening, bar, controller.laneId, lanes, {
        if (listening) recording?.finish()
        else if (ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) start()
        else granted.launch(Manifest.permission.RECORD_AUDIO)
    }, ::cancel, switch) { showGuide = !showGuide }
    if (showGuide) Text("点「语音」说一句，停顿后在当前虚拟屏执行。可说「返回上一级」「向右滑动」「点击搜索」「打开相机」「输入明天见」「切换到二号屏」「暂停」「继续」「停止操作」。录音不保存，不调用云端。再点问号收起。",
        Modifier.padding(horizontal = 18.dp, vertical = 4.dp), style = HoshinoTheme.type.caption, color = HoshinoTheme.colors.text2)
}

@Composable
internal fun ScreenVoiceStrip(hint: String, active: Boolean, listening: Boolean, level: Float, lane: Int, lanes: Set<Int>,
    onVoice: () -> Unit, onCancel: () -> Unit, switch: (Int) -> Unit, help: () -> Unit) {
    val c = HoshinoTheme.colors
    Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp).testTag("offline-voice")) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            HButton(if (listening) "说完" else "语音", onVoice, compact = true, icon = HIcons.Mic,
                enabled = !active || listening, modifier = Modifier.testTag("offline-voice-action"))
            Column(Modifier.weight(1f)) {
                Text(if (active) "屏 " + lane + " · 离线" else "屏 " + lane + " · 本地识别",
                    color = M4Mint, style = HoshinoTheme.type.footnote, maxLines = 1)
                Text(hint, color = c.text2, style = HoshinoTheme.type.caption, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            if (active) HButton("取消", onCancel, compact = true, style = BtnStyle.Ghost, modifier = Modifier.testTag("offline-voice-cancel"))
            else HButton("？", help, compact = true, style = BtnStyle.Ghost)
        }
        if (listening) LinearProgressIndicator(progress = { level }, modifier = Modifier.fillMaxWidth(), color = M4Mint)
        else if (!active && lanes.size > 1) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            lanes.sorted().forEach { i ->
                HButton("屏 " + i, { switch(i) }, modifier = Modifier.weight(1f), compact = true,
                    style = if (i == lane) BtnStyle.Primary else BtnStyle.Ghost)
            }
        }
    }
}
