// Portions derived from Mika (https://github.com/wangzan101/mika), Copyright 2026 wangzan101, Apache-2.0. Modified by Hoshino Harness contributors.
package app.hoshino.harness.ui.chat

import app.hoshino.harness.appearance.LiquidSurface
import app.hoshino.harness.ui.theme.chromeGlass
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath

import android.content.Context
import android.content.res.Configuration
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import app.hoshino.harness.phone.InAppTakeover
import app.hoshino.harness.phone.PhoneCapsule
import app.hoshino.harness.phone.PhoneController
import app.hoshino.harness.phone.PhoneTaskState
import app.hoshino.harness.phone.PipLayout
import app.hoshino.harness.phone.PreviewZoom
import app.hoshino.harness.ui.components.toast
import app.hoshino.harness.ui.components.IconBtn
import app.hoshino.harness.ui.components.StatusDot
import androidx.compose.ui.draw.shadow
import app.hoshino.harness.ui.phone.ScreenGrip
import app.hoshino.harness.ui.phone.VirtualScreenChrome
import app.hoshino.harness.ui.phone.VirtualChromeGroup
import app.hoshino.harness.ui.phone.takeoverRing
import app.hoshino.harness.ui.theme.HIcons
import app.hoshino.harness.ui.theme.HoshinoShapes
import app.hoshino.harness.ui.theme.HoshinoTheme
import androidx.compose.foundation.layout.Spacer
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.text.style.TextOverflow
import app.hoshino.harness.ui.phone.VirtualScreenSurface
import app.hoshino.harness.ui.phone.McpLiveCanvas
import app.hoshino.harness.core.McpPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.roundToInt

/** Whether the chat picture-in-picture is open (「虚拟屏 · 小窗」 toggles it), persisted. */
object PhonePipPrefs {
    @Volatile private var flow: MutableStateFlow<Boolean>? = null
    private fun prefs(context: Context) = context.getSharedPreferences("phone_pip", Context.MODE_PRIVATE)
    private fun flow(context: Context): MutableStateFlow<Boolean> =
        flow ?: synchronized(this) { flow ?: MutableStateFlow(prefs(context).getBoolean("open", true)).also { flow = it } }
    fun open(context: Context): StateFlow<Boolean> = flow(context).asStateFlow()
    fun set(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean("open", value).apply()
        flow(context).value = value
    }
}

/**
 * Chat-page picture-in-picture of the agent display (PH24; m2.9.3 rewritten; m2.25 redesigned): a small card over the chat
 * with the live picture — operable like the full page (one finger operates and takes over, two fingers resize the window).
 *
 * m2.25（「像临时赶工」的根因与改法）：
 *  - 之前：深色 22dp 标题条 + 「⤢」「×」「◢」三个字符当按钮（触控区只有字形那么大，各机型字形粗细不一），
 *    外框 1dp 绿边 / 橙色呼吸闪烁边，画面自己 18dp 圆角又套在外框 18dp 圆角里（上方两个角双重圆角 → 露出黑色楔形）。
 *  - 现在：一张跟随主题的卡片（20dp 圆角 + 细描边 + 浅色下柔和阴影），里面 4dp 内边距放 16dp 圆角的画面（同心圆角）；
 *    顶部 44dp 的标题行：状态小点 + 一个词 + 全屏 / 关闭两个 44dp 图标按钮；状态只靠小点颜色，不再整圈闪；
 *    接管时画面外一圈橙色连续描边；右下角同心短弧把手。
 *  - 拖动时只在布局阶段读位置（offset lambda），不触发重组；点「全屏」从小窗所在处放大进入虚拟屏页（[VirtualScreenChrome]）。
 * Position and width are remembered separately for portrait and landscape (of the app window). Shown only while the agent
 * display exists; rendering stops in the background.
 */
@Composable
fun PhonePip(modifier: Modifier = Modifier, onExpand: () -> Unit = {}) {
    val context = LocalContext.current
    val c = HoshinoTheme.colors
    val controller = remember { PhoneController.of(context) }
    val takeover = remember { InAppTakeover.of(context) }
    val display by controller.display.collectAsState()
    val state by controller.state.collectAsState()
    val manual by controller.manual.active.collectAsState()
    val open by remember { PhonePipPrefs.open(context) }.collectAsState()
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val handoff by app.hoshino.harness.phone.PhoneTakeover.of(context).pending.collectAsState()
    val live by McpPreview.liveSource.collectAsState()
    val pinned by McpPreview.pinned.collectAsState()
    val source = pinned ?: live
    val d = display
    if (d == null && source == null) return
    var useMcp by remember { mutableStateOf(d == null) }
    val mcpSelected = source != null && handoff == null && (d == null || useMcp)
    if (!open || !lifecycle.isAtLeast(Lifecycle.State.STARTED)) return
    DisposableEffect(d) {
        controller.retainViewer()
        PhoneCapsule.inAppShown()
        onDispose { controller.releaseViewer(); PhoneCapsule.inAppHidden() }
    }
    val phoneShape = d?.shape?.collectAsState()?.value
    val shape = if (mcpSelected) 1280 to 720 else phoneShape ?: (1080 to 1920)
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val prefs = remember { context.getSharedPreferences("phone_pip", Context.MODE_PRIVATE) }
    val key = if (landscape) "land" else "port"
    val density = LocalDensity.current
    var zoom by remember { mutableStateOf(PreviewZoom.IDENTITY) }
    val needsYou = state.status == PhoneTaskState.Status.NeedsUser || state.status == PhoneTaskState.Status.Approval || state.status == PhoneTaskState.Status.TakenOver
    val notice by takeover.notice.collectAsState()
    LaunchedEffect(notice) { notice?.let { toast(context, it); takeover.consumeNotice() } }

    BoxWithConstraints(modifier.fillMaxSize()) {
        val areaW = constraints.maxWidth
        val areaH = constraints.maxHeight
        val insetPx = with(density) { INSET_DP.dp.roundToPx() }
        // 标题行 + 上下内边距都算在「画面以外」的高度里；宽度按画面宽算，外框再加两边内边距。
        val chromePx = with(density) { HEADER_DP.dp.roundToPx() } + insetPx
        val minW = with(density) { PipLayout.MIN_DP.dp.roundToPx() }
        val limits = PipLayout.Limits(minW, areaW - 2 * insetPx, areaH, chromePx)
        var w by remember(key, areaW, areaH) { mutableFloatStateOf(prefs.getFloat("w_$key", with(density) { PipLayout.DEFAULT_DP.dp.toPx() })) }
        var x by remember(key, areaW, areaH) { mutableFloatStateOf(prefs.getFloat("x_$key", Float.NaN)) }
        var y by remember(key, areaW, areaH) { mutableFloatStateOf(prefs.getFloat("y_$key", Float.NaN)) }
        // 尺寸只依赖宽度（拖动时不变）；位置在布局阶段（offset lambda）里读，拖动不重组。
        val size = PipLayout.place(w, 0f, 0f, shape.first, shape.second, limits)
        val curLimits by rememberUpdatedState(limits)
        val curShape by rememberUpdatedState(shape)
        fun win() = PipLayout.place(w, x, y, curShape.first, curShape.second, curLimits)
        fun save() { val v = win(); prefs.edit().putFloat("w_$key", v.w.toFloat()).putFloat("x_$key", v.x.toFloat()).putFloat("y_$key", v.y.toFloat()).apply() }
        var bounds by remember { mutableStateOf<androidx.compose.ui.geometry.Rect?>(null) }
        val rootView = androidx.compose.ui.platform.LocalView.current
        val expand = { app.hoshino.harness.ui.phone.rememberOriginOf(bounds, rootView.width.toFloat(), rootView.height.toFloat()); onExpand() }
        Box(
            Modifier
                .offset { win().let { IntOffset(it.x, it.y) } }
                .size(with(density) { (size.w + 2 * insetPx).toDp() }, with(density) { (size.pictureH + chromePx + insetPx).toDp() })
                .onGloballyPositioned { bounds = it.boundsInRoot() }
                // 浮在对话上：比普通卡片高一层的柔和阴影（深色只用描边）。
                .chatGlass(
                    HoshinoShapes.pip, c.surface, emphasized = true,
                    original = (if (c.isDark) Modifier else Modifier.shadow(12.dp, HoshinoShapes.pip, clip = false, ambientColor = Color.Black.copy(alpha = 0.12f), spotColor = Color.Black.copy(alpha = 0.22f)))
                        .clip(HoshinoShapes.pip).background(c.surface)
                        .border(androidx.compose.ui.unit.Dp.Hairline, c.edge, HoshinoShapes.pip),
                ),
        ) {
          if (HoshinoTheme.allowsLiquid(LiquidSurface.VirtualControlChrome) && HoshinoTheme.motion.enabled) {
              Spacer(Modifier.matchParentSize().excludePipPicture()
                  .chromeGlass(LiquidSurface.VirtualControlChrome, HoshinoShapes.pip, strength = .68f))
          }
          Column(Modifier.fillMaxSize().padding(start = INSET_DP.dp, end = INSET_DP.dp, bottom = INSET_DP.dp)) {
            // 标题行：拖动移动；状态点 + 一个词；全屏、关闭两个 44dp 图标按钮。
            VirtualChromeGroup(Modifier.fillMaxWidth(), HoshinoShapes.small, verticalInset = 3.dp) {
              Row(
                Modifier.fillMaxWidth().height(HEADER_DP.dp)
                    .pointerInput(key) {
                        detectDragGestures(onDragEnd = { save() }) { change, amount ->
                            change.consume()
                            val p = PipLayout.place(w, win().x + amount.x, win().y + amount.y, curShape.first, curShape.second, curLimits)
                            x = p.x.toFloat(); y = p.y.toFloat()
                        }
                    },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Spacer(Modifier.width(8.dp))
                StatusDot(VirtualScreenChrome.statusColor(c, state.status, manual != null), size = 6.dp)
                Spacer(Modifier.width(6.dp))
                Text(
                    if (mcpSelected) "MCP" else if (handoff != null) "等待你操作" else if (manual != null) "你在操作" else if (needsYou) "等你" else if (state.status == PhoneTaskState.Status.Working) "运行中" else "虚拟屏",
                    style = HoshinoTheme.type.footnote, color = c.text2, maxLines = 1, overflow = TextOverflow.Clip, modifier = Modifier.weight(1f),
                )
                if (source != null && d != null && handoff == null) IconBtn(HIcons.Server, "切换画面", { useMcp = !useMcp })
                if (handoff != null) IconBtn(HIcons.Check, "处理好了，继续", onClick = takeover::button)
                if (!mcpSelected && state.sessionId != null) IconBtn(HIcons.Stop, "停止虚拟屏操作", onClick = {
                    controller.stop(state.sessionId,"用户在小窗停止")
                })
                IconBtn(HIcons.Layers, "全屏", onClick = expand, modifier = Modifier.offset(x = 6.dp), tint = c.text2, iconSize = 17.dp)
                IconBtn(HIcons.Close, "关闭小窗", onClick = { PhonePipPrefs.set(context, false) }, tint = c.text2, iconSize = 17.dp)
              }
            }
            Box(Modifier.fillMaxWidth().height(with(density) { size.pictureH.toDp() }).takeoverRing(manual != null)) {
                if (mcpSelected && source != null) McpLiveCanvas(source, Modifier.fillMaxSize())
                else if (d != null) VirtualScreenSurface(
                    display = d, zoom = zoom, onZoom = { zoom = it }, modifier = Modifier.fillMaxSize(), hiRes = false, onNotice = { toast(context, it) },
                    // m2.9.4: pinch enlarges / shrinks the mini window itself, not the picture inside it.
                    onResize = { f ->
                        val cur = win()
                        val p = PipLayout.place(w * f, cur.x.toFloat(), cur.y.toFloat(), curShape.first, curShape.second, curLimits)
                        w = p.w.toFloat(); x = p.x.toFloat(); y = p.y.toFloat()
                    },
                    onResizeEnd = { save() },
                )
                // 右下角缩放把手（同心短弧，44dp 触控区）。
                ScreenGrip(
                    Modifier.align(Alignment.BottomEnd)
                        .pointerInput(key) {
                            detectDragGestures(onDragEnd = { save() }) { change, amount ->
                                change.consume()
                                // Accumulate the raw width so slow drags are not lost to rounding; place() clamps it.
                                val cur = win()
                                w = PipLayout.resizeWidth(w, amount.x, amount.y, curShape.first, curShape.second, cur.x, cur.y, curLimits)
                                x = cur.x.toFloat(); y = cur.y.toFloat()
                            }
                        },
                )
            }
          }
        }
    }
}

private const val HEADER_DP = 44
private const val INSET_DP = 4

/** Clip the decorative sibling away from the actual rendered screen; no backdrop/capture path. */
internal fun Modifier.excludePipPicture(): Modifier = drawWithCache {
    val gutter = INSET_DP.dp.roundToPx().toFloat()
    // Reserve an extra physical pixel for independent dp rounding / clip AA.
    val left = (gutter - 1f).coerceAtLeast(0f)
    val top = (HEADER_DP.dp.roundToPx().toFloat() - 1f).coerceAtLeast(0f)
    val right = (size.width - gutter + 1f).coerceAtLeast(left)
    val bottom = (size.height - (2 * INSET_DP).dp.roundToPx() + 1f).coerceAtLeast(top)
    val screen = Path().apply { addRect(Rect(left, top, right, bottom)) }
    onDrawWithContent { clipPath(screen, ClipOp.Difference) { this@onDrawWithContent.drawContent() } }
}
