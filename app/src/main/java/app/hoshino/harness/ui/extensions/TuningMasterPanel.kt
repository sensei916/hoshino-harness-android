package app.hoshino.harness.ui.extensions

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.hoshino.harness.audio.*
import app.hoshino.harness.ui.ConfigViewModel
import app.hoshino.harness.ui.components.HButton
import app.hoshino.harness.ui.components.HDialog
import app.hoshino.harness.ui.components.HSwitch
import app.hoshino.harness.ui.components.HSlider
import app.hoshino.harness.ui.theme.HoshinoTheme
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

@Composable
internal fun TuningMasterPanel(vm: ConfigViewModel, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val engine = remember(context) { TuningMaster.of(context) }
    val state by engine.status.collectAsStateWithLifecycle()
    val curve by engine.curve.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val c = HoshinoTheme.colors
    val t = HoshinoTheme.type
    var confirmMix by remember { mutableStateOf(false) }
    var confirmAi by remember { mutableStateOf(false) }
    var restarting by remember { mutableStateOf(false) }
    val sessions by vm.client.sessions.collectAsStateWithLifecycle()
    val busy = sessions.any { it.running }
    var editBands by remember { mutableStateOf(false) }
    var volume by remember { mutableStateOf(.5f) }
    var which by remember(curve) { mutableStateOf(0) }
    var draft by remember(curve) { mutableStateOf(curve) }
    val point = draft.anchors[which]
    fun replace(next: TuningPoint) {
        draft = TuningCurve(draft.anchors.toMutableList().also { it[which] = next })
    }
    fun attempt(action: () -> Unit) {
        runCatching(action).onFailure { vm.toast(it.message ?: "没能保存调音设置") }
    }

    fun restart(exitSafe: Boolean = false) {
        if (restarting || busy) return
        restarting = true
        scope.launch {
            try {
                if (exitSafe) engine.exitSafeMode()
                vm.client.restartKernel()
                engine.kernelReconfigured()
                vm.toast("内核正在重新连接")
            } catch (canceled: kotlinx.coroutines.CancellationException) {
                throw canceled
            } catch (failure: Exception) {
                vm.toast(failure.message ?: "没能重启内核，请稍后再试")
            } finally {
                restarting = false
            }
        }
    }

    Column(modifier.verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("调音大师", color = c.text, style = t.title)
                Text("官方内置 · 随内核启用 · 不自动改变声音", color = c.text2, style = t.caption)
            }
            HSwitch(state.enabled, { enabled -> attempt { engine.setOfficial(enabled) } })
        }
        if (state.safeMode) {
            Text("当前处于安全模式。即使打开插件，也不会开始调音。", color = c.text, style = t.body)
            HButton("退出安全模式并重启内核", { restart(exitSafe = true) },
                enabled = !busy && !restarting, compact = true)
            if (busy) Text("等当前会话完成后再重启。", color = c.text2, style = t.caption)
        } else if (state.restartNeeded) {
            Text("插件状态已保存；重启内核后更新 AI 工具列表。", color = c.text2, style = t.caption)
            HButton("重启内核", { restart() }, enabled = !busy && !restarting, compact = true)
            if (busy) Text("等当前会话完成后再重启。", color = c.text2, style = t.caption)
        }
        if (state.enabled && !state.safeMode) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("允许 AI 自主调音", color = c.text, style = t.body)
                    Text("只授权调音设置，不改系统音量，也不会替你启用系统混音。", color = c.text2, style = t.caption)
                }
                HSwitch(state.aiAllowed, { allowed ->
                    if (allowed) confirmAi = true else attempt { engine.setAiAllowed(false) }
                })
            }
            Text(if (state.aiAllowed) "AI 可以直接保存和调整方案，不再逐项确认。"
                else "关闭时每次修改都需要你的确认。", color = c.text2, style = t.caption)
            Text(state.notice, color = c.text, style = t.body)
            Text("当前档案：${state.profile}", color = c.text2, style = t.caption)
            if (state.mode != TuningMode.Off) {
                Text("媒体音量 ${(state.volume * 100).roundToInt()}% · 可用输出 ${state.outputs.joinToString(" / ").ifBlank { "未知" }}",
                    color = c.text2, style = t.caption)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    HButton("停止调音", { engine.stop() }, Modifier.weight(1f), compact = true)
                    HButton(if (state.bypass) "恢复调音" else "对比原声", { engine.bypass(!state.bypass) },
                        Modifier.weight(1f), enabled = state.attached, compact = true)
                }
            } else {
                HButton("对应用内音频启用", { attempt { engine.start(TuningMode.Own) } }, Modifier.fillMaxWidth())
                HButton("试用系统混音", { confirmMix = true }, Modifier.fillMaxWidth())
            }
            Text("应用内调音用于交付文件的音频预览。系统混音为可选尝试，不保证其他应用或外设都生效。",
                color = c.text2, style = t.caption)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                for ((key, label) in listOf("flat" to "平直", "quiet" to "小音量补偿", "soft" to "柔和高音")) {
                    HButton(label, { attempt { engine.nativeSave(TuningCurve.preset(key)) } },
                        Modifier.weight(1f), compact = true)
                }
            }
            Text("模拟音量 ${(volume * 100).roundToInt()}% · 不改系统音量", color = c.text, style = t.body)
            TuningSlider(value = volume, onChange = { volume = it })
            val values = draft.at(volume).eq
            val accent = c.accent
            val grid = c.text3
            Canvas(Modifier.fillMaxWidth().height(100.dp)) {
                fun y(db: Float) = size.height * ((4f - db) / 14f)
                drawLine(grid.copy(alpha = .45f), Offset(0f, y(0f)), Offset(size.width, y(0f)), 1.dp.toPx())
                val points = values.mapIndexed { i, db -> Offset(size.width * i / (values.size - 1), y(db)) }
                points.zipWithNext().forEach { (a, b) -> drawLine(accent, a, b, 2.dp.toPx()) }
                points.forEach { drawCircle(accent, 3.dp.toPx(), it) }
            }
            Text("这里显示频段增益，不是对扬声器或耳机的声学测量。", color = c.text2, style = t.caption)
            HButton(if (editBands) "收起细调" else "编辑音量锚点", { editBands = !editBands }, compact = true)
            if (editBands) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    HButton("上一个", { which-- }, Modifier.weight(1f), enabled = which > 0, compact = true)
                    HButton("下一个", { which++ }, Modifier.weight(1f), enabled = which + 1 < draft.anchors.size, compact = true)
                }
                Text("锚点 ${which + 1}/${draft.anchors.size} · ${(point.volume * 100).roundToInt()}%", color = c.text, style = t.body)
                val low = draft.anchors.getOrNull(which - 1)?.volume?.plus(.001f) ?: 0f
                val high = draft.anchors.getOrNull(which + 1)?.volume?.minus(.001f) ?: 1f
                if (low < high && point.volume in low..high) Knob("锚点音量", point.volume, low..high) { replace(point.copy(volume = it)) }
                val gap = draft.anchors.zipWithNext().maxByOrNull { (a, b) -> b.volume - a.volume }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    HButton("增添锚点", {
                        gap?.let { (a, b) ->
                            val middle = a.mix(b, .5f)
                            val anchors = (draft.anchors + middle).sortedBy { it.volume }
                            draft = TuningCurve(anchors)
                            which = anchors.indexOf(middle)
                        }
                    }, Modifier.weight(1f), enabled = draft.anchors.size < 8 && gap?.let { it.second.volume - it.first.volume > .002f } == true, compact = true)
                    HButton("移除锚点", {
                        draft = TuningCurve(draft.anchors.filterIndexed { i, _ -> i != which })
                        which = which.coerceAtMost(draft.anchors.lastIndex)
                    }, Modifier.weight(1f), enabled = draft.anchors.size > 2, compact = true)
                }
                tuningFrequencies.forEachIndexed { i, hz ->
                    Knob("${hz.roundToInt()} Hz", point.eq[i], -10f..4f) { db ->
                        replace(point.copy(eq = point.eq.toMutableList().also { it[i] = db }))
                    }
                }
                Knob("预留余量", point.preamp, -24f..0f) { replace(point.copy(preamp = it)) }
                Knob("压缩力度", point.ratio, 1f..4f) { replace(point.copy(ratio = it)) }
                Knob("压缩起点", point.threshold, -36f..-6f) { replace(point.copy(threshold = it)) }
                Knob("峰值上限", point.ceiling, -12f..-1f) { replace(point.copy(ceiling = it)) }
                Knob("左右平衡", point.balance, -6f..6f) { replace(point.copy(balance = it)) }
                HButton("保存调音方案", { attempt { engine.nativeSave(draft) } }, enabled = draft != curve)
            }
            HButton("恢复上一份方案", { attempt { engine.rollback() } }, compact = true)
        }
    }
    if (confirmAi && state.enabled && !state.safeMode) {
        HDialog("允许 AI 自主调音？", onDismiss = { confirmAi = false }, confirmText = "允许调音",
            onConfirm = { confirmAi = false; attempt { engine.setAiAllowed(true) } }) {
            Text("开启后，AI 可以修改均衡器、音量曲线、动态处理和平衡，也能切换预设或恢复上一份方案。你随时可以关掉；还没启用音效时只保存方案。",
                color = c.text, style = t.body)
        }
    }
    if (confirmMix && state.enabled && !state.safeMode) {
        HDialog("试用系统混音？", onDismiss = { confirmMix = false }, confirmText = "开始试用",
            onConfirm = { confirmMix = false; attempt { engine.start(TuningMode.Mix) } }) {
            Text("设备支持时可能改变其他应用的媒体声音。请先把播放音量调低。你可以随时停止；本插件不会调整系统音量。",
                color = c.text, style = t.body)
        }
    }
}

@Composable
private fun Knob(name: String, value: Float, range: ClosedFloatingPointRange<Float>, change: (Float) -> Unit) {
    Text("$name · ${(value * 10).roundToInt() / 10f}", color = HoshinoTheme.colors.text, style = HoshinoTheme.type.caption)
    TuningSlider(value, change, range)
}

@Composable
private fun TuningSlider(value: Float, onChange: (Float) -> Unit, range: ClosedFloatingPointRange<Float> = 0f..1f) {
    if (!HoshinoTheme.ambientGlass) {
        Slider(value, onChange, valueRange = range)
        return
    }
    HSlider(value, onChange, range)
}
