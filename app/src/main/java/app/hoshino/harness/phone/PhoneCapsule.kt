// Portions derived from Mika (https://github.com/wangzan101/mika), Copyright 2026 wangzan101, Apache-2.0. Modified by Hoshino Harness contributors.
package app.hoshino.harness.phone

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.SurfaceTexture
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.view.GestureDetector
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import app.hoshino.harness.core.ApprovalDecision
import app.hoshino.harness.core.approvalChoices
import app.hoshino.harness.core.Attachment
import app.hoshino.harness.core.AttachmentKind
import app.hoshino.harness.core.HarnessEvent
import app.hoshino.harness.core.Hoshino
import app.hoshino.harness.core.ReasoningEffort
import app.hoshino.harness.core.TurnOptions
import dev.hoshino.bridge.phone.IHoshinoPhoneShell
import dev.hoshino.bridge.phone.shell.ShellText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import kotlin.math.hypot

/**
 * Floating ball (m2.9; was the capsule of CU1–CU5, RT18) drawn as an accessibility overlay (no "draw over other apps"
 * permission), plain Android views (no Compose runtime in the overlay window).
 *
 * Ball: the state ring (green = working, orange breathing = needs you, grey = idle) and the number of things waiting;
 * fades to 40 % after 3 s, can be dragged and snaps to the nearest edge (side and height ratio are remembered).
 * m2.8.1 rules kept: window add/remove is debounced ([CapsuleVisibility]) and the ball stays up for the whole task.
 *
 * Gestures (m2.9.2, [TapClassifier]) on the ball, the title bar and the panel border only: single tap = control panel
 * (stop, take over / hand back, frame rate, portrait / landscape / follow app, zoom reset, send screen), double tap =
 * minimize to the ball (rendering stops). The single tap waits for the double-tap timeout; a drag never clicks.
 *
 * The panel ([BallPanelModel]):
 *  - live picture of the agent display, zero-copy through [PreviewRelay] or the Bitmap fallback, both drawn through the
 *    same [PreviewTransform] the touches are mapped with; portrait ⇄ landscape follows the display ([AgentDisplay.shape]);
 *  - resizes from about ball size to nearly full screen (corner handle, 44 dp, or pinch), live LayoutParams updates,
 *    size remembered per orientation, with or without a takeover;
 *  - 自由操作 ([AutoTakeoverModel]): one-finger touches on the picture are injected at any time — the first touch takes
 *    over and pauses the agent ([ManualTakeover]), and a few seconds after the user stops the agent continues (told what
 *    changed in one sentence). 「接管」 keeps the takeover until 「交还」;
 *  - approvals / questions / the agent's own handoff (CU4) and the steer box (CU3/RT18).
 * Hidden while Hoshino is in front, while the screen is locked, and when there is nothing to show (unless "常驻胶囊").
 *
 * m2.25: ball = [BallView] (one self-drawn circle in a window with a 6 dp margin, tuck = fade → move → fade, never a
 * per-frame window move); card = [cardFrame] (card + shadow margin, one outline for shape / clip / shadow) growing from
 * the ball's side with [OverlayMotion] (layer scale/alpha only, origin clamped inside the card). Buttons come from
 * [CapsuleWidgets]; one primary action per state (停止 / 接管 / ⋯, everything else under 「更多」). See docs/m2.25-virtual-screen-ui.md.
 *
 * Panel dragging follows Mika's OverlayFrame rule (cap/phone/a11y/OverlayHost.kt): it only becomes a drag after the
 * finger passed the system touch slop, measured in screen coordinates so the window following the finger never jitters.
 */
object PhoneCapsule {
    private val _visible = MutableStateFlow(false)
    val visible: StateFlow<Boolean> = _visible.asStateFlow()
    private var host: Host? = null

    fun attach(service: PhoneAccessibilityService) {
        host?.dispose()
        host = Host(service).also { it.start() }
    }

    fun detach() {
        host?.dispose()
        host = null
        _visible.value = false
    }

    fun foregroundChanged(pkg: String) { host?.foreground(pkg) }

    /**
     * m2.9.4: in-app virtual screen surfaces (page / chat mini window) currently shown. While any is shown the floating
     * ball and its panel stay hidden, so the in-app screen never pops up the overlay on top of itself; a takeover made
     * in the app is not ended by that hiding.
     */
    private val _inApp = MutableStateFlow(0)
    val inApp: StateFlow<Int> = _inApp.asStateFlow()
    fun inAppShown() { _inApp.value = _inApp.value + 1; host?.foreground(null) }
    fun inAppHidden() { _inApp.value = (_inApp.value - 1).coerceAtLeast(0); host?.foreground(null) }

    private data class Approval(val sessionId: String, val id: String, val title: String, val command: String, val oneShot: Boolean)
    private data class RenderKey(val state: PhoneTaskState, val count: Int, val takeover: PhoneTakeover.Pending?, val approvalId: String?, val questionId: String?, val manual: Boolean)
    private data class Question(val sessionId: String, val id: String, val text: String, val options: List<String>)

    @SuppressLint("ClickableViewAccessibility", "SetTextI18n")
    private class Host(private val service: PhoneAccessibilityService) {
        private val ctx: Context = service
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        private val wm = service.getSystemService(WindowManager::class.java)
        private val prefs = ctx.getSharedPreferences("phone_capsule", Context.MODE_PRIVATE)
        private val controller = PhoneController.of(ctx)
        private val approvals = MutableStateFlow<List<Approval>>(emptyList())
        private val questions = MutableStateFlow<List<Question>>(emptyList())
        private val foreground = MutableStateFlow<String?>(null)
        /** m2.10: the same screen/keyguard state the task gate uses (re-reads after USER_PRESENT until the keyguard is gone). */
        private val device = controller.device
        private val model = BallPanelModel()
        private var fadeJob: Job? = null
        private var hideJob: Job? = null
        private var tickJob: Job? = null
        private var frameJob: Job? = null
        private val visibility = CapsuleVisibility()
        /** m2.11: 智能 / 常驻 / 关闭 ([BallPolicy]). */
        private val ballMode = PhoneBallMode.of(ctx)
        private var lastPhoneAt: Long? = null
        private var finishedAt: Long? = null
        private var taskOn = false
        private var snoozed = false
        private var doneShown = false
        private var lastNeedsYou = false
        /** m2.12: step counter value when the current task began ([BallFace.stepsOfTask]); tuck (吸边半隐藏) state. */
        private var stepBase = 0
        private val tuckSetting = PhoneBallTuck.of(ctx)
        private var tucked = false
        private var touching = false
        private var tuckAnim: android.animation.ValueAnimator? = null
        private val touchSlop = ViewConfiguration.get(ctx).scaledTouchSlop
        private val dp = ctx.resources.displayMetrics.density
        private fun px(v: Int) = (v * dp).toInt()
        /** m2.21：卡片配色跟随 Hoshino 的主题设置（跟随系统 / 浅 / 深）与动效强度。 */
        private val st: CapsuleStyle = run {
            val ui = ctx.getSharedPreferences("hoshino-ui", Context.MODE_PRIVATE)
            val night = (ctx.resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) == android.content.res.Configuration.UI_MODE_NIGHT_YES
            val dark = when (ui.getString("theme", "System")) { "Dark" -> true; "Light" -> false; else -> night }
            // 系统「移除动画」（动画时长缩放 = 0）时一律按「关闭」处理，与应用内一致。
            val systemOff = runCatching { android.provider.Settings.Global.getFloat(ctx.contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f }.getOrDefault(false)
            CapsuleStyle.of(dark, if (systemOff) "off" else ui.getString("motion", "standard"))
        }
        /** m2.25 一条减速曲线 + 一条加速曲线（[OverlayMotion]），悬浮层所有动画只用这两条。 */
        private val decel = OverlayMotion.DECELERATE.let { android.view.animation.PathInterpolator(it[0], it[1], it[2], it[3]) }
        private val accel = OverlayMotion.ACCELERATE.let { android.view.animation.PathInterpolator(it[0], it[1], it[2], it[3]) }

        // ---------- ball ----------
        // m2.25：悬浮球 = 自绘的圆（BallView），窗口 = 圆 + 四周空边，贴边/半隐藏只换窗口位置不换尺寸（见 BallView 注释的根因）。
        private val ui = CapsuleWidgets(ctx, st)
        private val ballD = px(BALL_DP)
        private val ballRoom = px(BALL_ROOM_DP)
        private val ballMargin = px(BALL_MARGIN_DP)
        private val ballWin = BallGeometry.windowSize(ballD, ballRoom)
        private val dot = BallView(ctx, ballD, ballRoom, st.ball).apply { contentDescription = "Hoshino 悬浮球" }
        private fun indicator(color: Int?) = dot.setStatus(color)
        private fun ballLeft() = prefs.getBoolean("left", false)
        private fun ballX(tucked: Boolean) = BallGeometry.windowX(ballLeft(), ctx.resources.displayMetrics.widthPixels, ballD, ballRoom, ballMargin, tucked)
        private val dotParams = overlayParams(ballWin, ballWin).apply {
            gravity = Gravity.TOP or Gravity.START
            val dm = ctx.resources.displayMetrics
            x = BallGeometry.windowX(prefs.getBoolean("left", false), dm.widthPixels, ballD, ballRoom, ballMargin, false)
            y = (prefs.getFloat("yRatio", 0.35f) * dm.heightPixels).toInt().coerceIn(0, (dm.heightPixels - ballWin).coerceAtLeast(0))
        }
        private var faceAnim: android.animation.ValueAnimator? = null
        /** 卡片开着时球藏起来（卡片就是从它那里长出来的）；收起动画播完再淡回。 */
        private var ballHidden = false

        // ---------- panel ----------
        private val pad = px(CapsuleStyle.CARD_PAD_DP)
        private val cardRoom = px(CARD_ROOM_DP)
        private val screenCorner = px(CapsuleStyle.SCREEN_CORNER_DP).toFloat()
        private val title = TextView(ctx).apply {
            setTextColor(st.ink); typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL); textSize = 16f
            maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
        }
        private val elapsed = ui.caption(color = st.ink3).apply { setPadding(px(8), 0, 0, 0) }
        /** m2.19: Mika-style mini chat card. */
        private val chatLog = MiniChatLog()
        @Volatile private var capsuleSid: String? = null
        private fun currentSid(): String? = capsuleSid ?: controller.state.value.sessionId ?: Hoshino.client.preferredSessionId
        private val newChatButton = ui.pill("新对话", CapsuleWidgets.Kind.Link) { newChat() }.apply { setPadding(px(10), 0, px(6), 0) }
        private val chatList = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(0, px(4), 0, px(8)) }
        private val chatEmpty = TextView(ctx).apply { text = "在下面说一句，Hoshino 帮你在手机上办"; setTextColor(st.ink3); textSize = 14f; gravity = Gravity.CENTER; setPadding(0, px(32), 0, px(32)) }
        private val chatScroll = android.widget.ScrollView(ctx).apply {
            isClickable = true; isVerticalScrollBarEnabled = false; overScrollMode = View.OVER_SCROLL_NEVER
            // 顶部淡出而不是硬切（m2.23 第一行被滚动区上沿切掉半行）。
            isVerticalFadingEdgeEnabled = true; setFadingEdgeLength(px(20))
            addView(chatList, ViewGroup.LayoutParams(-1, -2))
        }
        private val sendScreenButton = ui.iconButton("把此刻屏幕发给 AI", Glyph.Screen, filled = true) { sendScreen() }
        private val backToApp = ui.pill("回到 Hoshino", CapsuleWidgets.Kind.Link) {
            ctx.packageManager.getLaunchIntentForPackage(ctx.packageName)?.let { i -> i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK); runCatching { ctx.startActivity(i) } }
            collapse()
        }
        private val minimizeButton = ui.iconButton("收起为悬浮球", Glyph.Close, filled = false) { collapse() }
        private val logo = FrameLayout(ctx).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(if (st.dark) 0xFF2C2C2E.toInt() else 0xFF1D1D1F.toInt()) }
            addView(ImageView(ctx).apply { setImageResource(app.hoshino.harness.R.drawable.ic_hoshino_mark_mono); imageTintList = android.content.res.ColorStateList.valueOf(Color.WHITE) },
                FrameLayout.LayoutParams(px(16), px(16), Gravity.CENTER))
        }
        /** Title bar: drag = move, single tap = 更多, double tap = minimize (m2.9.2, [TapClassifier]). */
        private val header = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            minimumHeight = px(HEADER_DP)
            // Mika 式：圆形 logo + 单行标题 + 蓝字「新对话」（只在对话模式）+ ✕。全部 44dp 触控高。
            addView(logo, LinearLayout.LayoutParams(px(28), px(28)).apply { rightMargin = px(10); leftMargin = px(2) })
            addView(title, LinearLayout.LayoutParams(0, -2, 1f)); addView(newChatButton, LinearLayout.LayoutParams(-2, px(HEADER_DP)))
            addView(minimizeButton, LinearLayout.LayoutParams(px(HEADER_DP), px(HEADER_DP)).apply { rightMargin = -px(8) })
            contentDescription = "拖动移动面板；单击展开更多；双击收回悬浮球"
        }
        private val liveView = TextureView(ctx).apply { isOpaque = true }
        /** Bitmap fallback drawn through the same [PreviewTransform] as the touch mapping (ScaleType.MATRIX). */
        private val fallbackView = ImageView(ctx).apply { scaleType = ImageView.ScaleType.MATRIX; visibility = View.GONE }
        private val placeholder = TextView(ctx).apply { text = "虚拟屏还没打开"; setTextColor(0x99FFFFFF.toInt()); textSize = 13f; gravity = Gravity.CENTER }
        /** 接管时的一圈橙框：与画面同一圆角的连续描边（[RingView]）。 */
        private val frameOverlay = RingView(ctx, screenCorner, st.warn).apply { visibility = View.GONE }
        /** 缩放把手：与画面圆角同心的短弧，触控区 44dp（[GripView]）。 */
        private val resizeHandle = GripView(ctx, screenCorner).apply { contentDescription = "拖动调整画面大小（也可双指捏合）" }
        private val previewBox = object : FrameLayout(ctx) {
            // m2.25：圆角只靠 outline 裁剪一次（硬件加速下抗锯齿）；m2.23 在 dispatchDraw 里又 clipPath 一次，
            // 硬件画布上 clipPath 与 outline 的边缘采样不同，两层叠出锯齿 / 毛边。现在只有软件画布（截图、无硬件加速）才补裁一次。
            private val clip = android.graphics.Path()
            override fun dispatchDraw(canvas: android.graphics.Canvas) {
                if (canvas.isHardwareAccelerated) { super.dispatchDraw(canvas); return }
                clip.reset(); clip.addRoundRect(0f, 0f, width.toFloat(), height.toFloat(), screenCorner, screenCorner, android.graphics.Path.Direction.CW)
                val save = canvas.save(); canvas.clipPath(clip); super.dispatchDraw(canvas); canvas.restoreToCount(save)
            }
        }.apply {
            background = GradientDrawable().apply { cornerRadius = screenCorner; setColor(0xFF0B0B0C.toInt()) }
            outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(v: View, o: android.graphics.Outline) { o.setRoundRect(0, 0, v.width, v.height, screenCorner) }
            }
            clipToOutline = true
            addView(placeholder, FrameLayout.LayoutParams(-1, -1))
            addView(liveView, FrameLayout.LayoutParams(-1, -1))
            addView(fallbackView, FrameLayout.LayoutParams(-1, -1))
            addView(frameOverlay, FrameLayout.LayoutParams(-1, -1))
            addView(resizeHandle, FrameLayout.LayoutParams(px(HANDLE_DP), px(HANDLE_DP), Gravity.END or Gravity.BOTTOM))
        }
        private val fpsLabel = ui.caption(color = st.ink3).apply { textSize = 12f; maxLines = 2 }
        /** 状态行：当前一步 + 计时，一行。 */
        private val current = ui.caption(color = st.ink2)
        private val steps = ui.caption(color = st.ink3).apply { textSize = 12f; maxLines = 4; setLineSpacing(px(2).toFloat(), 1f) }
        private val reason = ui.caption(color = st.warn).apply { maxLines = 2 }
        private val statusRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            addView(current, LinearLayout.LayoutParams(0, -2, 1f)); addView(elapsed)
        }
        // Clickable so taps on their text are not taken as taps on the panel border.
        private val actions = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; isClickable = true }
        private val input = editText("想让 Hoshino 做什么？").apply { imeOptions = EditorInfo.IME_ACTION_SEND; maxLines = 1; isSingleLine = true }
        private val steerRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(sendScreenButton, LinearLayout.LayoutParams(px(CapsuleStyle.TOUCH_DP), px(CapsuleStyle.TOUCH_DP)).apply { rightMargin = px(CapsuleStyle.GAP_DP) })
            // 极简：没有「发送」按钮，键盘发送键提交（与 Mika 一致）。
            addView(input, LinearLayout.LayoutParams(0, px(CapsuleStyle.TOUCH_DP), 1f))
        }
        private val takeInput = editText("输入到虚拟屏的文字").apply { imeOptions = EditorInfo.IME_ACTION_DONE; maxLines = 1; isSingleLine = true }
        private val takeoverHint = ui.caption("AI 已暂停 · 直接在画面上点按、长按、滑动", st.ink2).apply { maxLines = 2; setPadding(px(4), 0, 0, 0) }
        private val takeoverBar = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL; visibility = View.GONE
            addView(takeoverHint, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(8) })
            addView(ui.row(CapsuleStyle.GAP_DP, ui.pill("返回") { sendKey(KeyEvent.KEYCODE_BACK) }, ui.pill("回车") { sendKey(KeyEvent.KEYCODE_ENTER) }, ui.pill("删除") { sendKey(KeyEvent.KEYCODE_DEL) }))
            addView(takeInput, LinearLayout.LayoutParams(-1, px(CapsuleStyle.TOUCH_DP)).apply { topMargin = px(8) })
        }
        private val takeButton = ui.pill("接管", CapsuleWidgets.Kind.Primary) { toggleTakeover() }
        private val stopButton = ui.pill("停止", CapsuleWidgets.Kind.Danger) { stopTask() }
        private val modeButton = ui.pill("显示：智能") { val m = ballMode.cycle(); toast("悬浮球：${m.label} · ${m.hint}") }
        private val orientationButtons = OrientationMode.entries.associateWith { m -> ui.pill(m.label) { controller.setOrientationMode(m) }.apply { setPadding(px(6), 0, px(6), 0) } }
        private val fpsValue = ui.caption(color = st.ink).apply { gravity = Gravity.CENTER; textSize = 15f }
        private fun groupLabel(text: String) = ui.caption(text, st.ink3).apply { textSize = 12f; setPadding(px(4), px(12), 0, px(6)) }
        /** 只在有虚拟屏时才有意义的设置（方向、帧率、缩放复位、预览诊断）。 */
        private val screenSettings = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            addView(groupLabel("画面方向"))
            addView(ui.row(CapsuleStyle.GAP_DP, *orientationButtons.values.toTypedArray()))
            addView(groupLabel("帧率"))
            addView(ui.row(CapsuleStyle.GAP_DP, ui.pill("−") { stepFps(-FpsMath.STEP) }, fpsValue, ui.pill("+") { stepFps(FpsMath.STEP) }))
            addView(ui.row(CapsuleStyle.GAP_DP, ui.pill("缩放复位") { resetZoom() }), LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(8) })
            addView(fpsLabel, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(8) })
        }
        /** m2.18/m2.25「更多」：默认收起；主操作只有 停止 / 接管，其余全部在这里。 */
        private val moreBox = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL; visibility = View.GONE
            addView(screenSettings)
            addView(groupLabel("悬浮球"))
            addView(ui.row(CapsuleStyle.GAP_DP, ui.pill("本次任务隐藏") { snooze() }, modeButton))
            addView(steps, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(8) })
        }
        private val moreButton = ui.iconButton("更多", Glyph.More, filled = true) { toggleMore() }
        private fun toggleMore() = showControls(!controlsShown)
        private val controlRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            addView(stopButton, LinearLayout.LayoutParams(0, px(CapsuleStyle.BUTTON_DP), 1f))
            addView(takeButton, LinearLayout.LayoutParams(0, px(CapsuleStyle.BUTTON_DP), 1f).apply { leftMargin = px(CapsuleStyle.GAP_DP) })
            addView(moreButton, LinearLayout.LayoutParams(px(CapsuleStyle.TOUCH_DP), px(CapsuleStyle.TOUCH_DP)).apply { leftMargin = px(CapsuleStyle.GAP_DP) })
        }
        private val controls = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL; visibility = View.GONE; isClickable = true
            addView(statusRow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(8); leftMargin = px(4); rightMargin = px(4) })
            addView(reason, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(2); leftMargin = px(4) })
            addView(controlRow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(8) })
            addView(moreBox)
        }
        private val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, px(4), pad, px(4))
            background = GradientDrawable().apply { cornerRadius = px(st.cornerDp).toFloat(); setColor(st.card); setStroke(Math.max(1, px(1) / 2), st.stroke) }
            // 一次圆角裁剪（outline），阴影跟着同一个 outline：形状、裁剪、阴影三者永远一致。
            outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
            clipToOutline = true
            if (st.shadow != 0) { elevation = px(10).toFloat(); outlineAmbientShadowColor = st.shadow; outlineSpotShadowColor = st.shadow }
            addView(header)
            addView(previewBox, LinearLayout.LayoutParams(px(DEFAULT_PREVIEW_DP), px(DEFAULT_PREVIEW_DP) * 2).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = px(2) })
            addView(chatScroll, LinearLayout.LayoutParams(-1, px(CHAT_MIN_DP)))
            addView(actions, LinearLayout.LayoutParams(-1, -2))
            addView(controls, LinearLayout.LayoutParams(-1, -2))
            addView(takeoverBar, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(8) })
            addView(steerRow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(8) })
            addView(backToApp, LinearLayout.LayoutParams(-1, px(CapsuleStyle.TOUCH_DP)))
        }
        /** 窗口根：卡片 + 四周 [cardRoom] 空边（阴影画在里面，缩放动画也永远在窗口内）。 */
        private val cardFrame = FrameLayout(ctx).apply {
            clipChildren = false; clipToPadding = false
            setPadding(cardRoom, cardRoom, cardRoom, cardRoom)
            addView(card, FrameLayout.LayoutParams(-2, -2))
        }

        /** m2.19: with a virtual screen running the middle shows its picture; otherwise the conversation. Input stays at the bottom. */
        private fun applyChatMode() {
            val vd = controller.display.value != null
            previewBox.visibility = if (vd) View.VISIBLE else View.GONE
            chatScroll.visibility = if (vd) View.GONE else View.VISIBLE
            newChatButton.visibility = if (vd) View.GONE else View.VISIBLE
            (chatScroll.layoutParams as LinearLayout.LayoutParams).let { lp -> val h = chatHeight(); if (lp.height != h) { lp.height = h; chatScroll.layoutParams = lp } }
            applyControls()
            if (!vd) renderChat()
            applyCardWidth()
        }

        /** 控制行：有虚拟屏或任务在跑时才出现；「接管」和画面设置只在有虚拟屏时出现。 */
        private fun applyControls() {
            val vd = controller.display.value != null
            val active = vd || controller.state.value.status != PhoneTaskState.Status.Idle || turnRunning()
            controls.visibility = if (active) View.VISIBLE else View.GONE
            takeButton.visibility = if (vd) View.VISIBLE else View.GONE
            screenSettings.visibility = if (vd) View.VISIBLE else View.GONE
            statusRow.visibility = if (vd || current.text.isNotEmpty()) View.VISIBLE else View.GONE
        }

        /** 对话模式的卡片宽：屏宽减两边 12dp，最多 380dp（Mika 卡片同样接近整屏宽）。虚拟屏模式：画面宽 + 内边距，至少 [MIN_CARD_DP]。 */
        private fun cardWidth(): Int {
            val dm = ctx.resources.displayMetrics
            val chatW = minOf(dm.widthPixels - 2 * px(12), px(CHAT_CARD_MAX_DP))
            return if (controller.display.value == null) chatW
            else maxOf(previewW + 2 * pad, minOf(px(MIN_CARD_DP), dm.widthPixels - 2 * px(12)))
        }

        /** 对话区固定高度（窗口不随消息条数变高变矮，避免逐条改窗口尺寸的闪动）。 */
        private fun chatHeight(): Int = minOf((ctx.resources.displayMetrics.heightPixels * 0.40f).toInt(), px(CHAT_MAX_DP)).coerceAtLeast(px(CHAT_MIN_DP))

        private fun applyCardWidth() {
            val cw = cardWidth()
            val lp = card.layoutParams as FrameLayout.LayoutParams
            if (lp.width != cw) { lp.width = cw; card.layoutParams = lp }
            val ww = cw + 2 * cardRoom
            if (cardParams.width != ww) { cardParams.width = ww; if (cardAdded) runCatching { wm.updateViewLayout(cardFrame, cardParams) } }
        }

        private var renderedLines = 0
        private fun renderChat() {
            chatList.removeAllViews()
            val lines = chatLog.lines(currentSid())
            if (lines.isEmpty()) { chatList.addView(chatEmpty); renderedLines = 0; return }
            for ((i, l) in lines.withIndex()) {
                // m2.21：用户 = 实心强调色气泡 + 白字 + 右下尾角；AI = 无底（浅色）/ 淡底（深色）正文，和参考图一致。
                val bubble = TextView(ctx).apply {
                    text = l.text.take(600); textSize = 15f
                    setLineSpacing(px(2).toFloat(), 1f)
                    setTextColor(if (l.user) st.onAccent else st.ink)
                    setPadding(px(if (l.user || st.answer != 0) 14 else 2), px(9), px(14), px(9))
                    background = GradientDrawable().apply { cornerRadii = st.bubbleRadii(l.user, dp); setColor(if (l.user) st.accent else st.answer) }
                }
                l.status?.let { stText ->
                    // AI 这条上方的小灰字状态（没办成 / 已停止）。
                    chatList.addView(TextView(ctx).apply { text = stText; textSize = 12f; setTextColor(st.ink3); setPadding(px(2), 0, 0, 0) },
                        LinearLayout.LayoutParams(-2, -2).apply { topMargin = px(10) })
                }
                if (l.text.isBlank()) continue
                chatList.addView(bubble, LinearLayout.LayoutParams(-2, -2).apply {
                    gravity = if (l.user) Gravity.END else Gravity.START
                    topMargin = if (l.status != null) px(2) else px(8); if (l.user) leftMargin = px(40) else rightMargin = px(24)
                })
                // 新出现的那几条淡入上移（动效强度「关闭」时不动）。
                if (i >= renderedLines && renderedLines > 0 && st.motion > 0f) {
                    bubble.alpha = 0f; bubble.translationY = px(8).toFloat()
                    bubble.animate().alpha(1f).translationY(0f).setDuration(OverlayMotion.duration(OverlayMotion.IN_MS, st.motion)).setInterpolator(decel).start()
                }
            }
            renderedLines = lines.size
            chatScroll.post { chatScroll.fullScroll(View.FOCUS_DOWN) }
        }

        private fun newChat() {
            val base = currentSid()?.let { sid -> Hoshino.client.sessions.value.firstOrNull { it.id == sid } } ?: Hoshino.client.sessions.value.firstOrNull()
                ?: return toast("先在 Hoshino 里开一个对话")
            scope.launch(Dispatchers.IO) {
                runCatching { Hoshino.client.createSession(base.workspaceId, base.presetId, base.tier) }
                    .onSuccess { s -> withContext(Dispatchers.Main) { capsuleSid = s.id; renderChat(); toast("已开新对话") } }
                    .onFailure { withContext(Dispatchers.Main) { toast("没开成：" + (it.message ?: "")) } }
            }
        }
        private val cardParams = overlayParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            gravity = Gravity.TOP or Gravity.START
            flags = flags or WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED
        }
        private var previewW = savedPreviewW(DisplayOrientation.Portrait)
        private var dotAdded = false
        private var cardAdded = false
        private var controlsShown = false
        private val autoTakeover = AutoTakeoverModel()
        private var autoJob: Job? = null
        private val doubleTapTimeout = ViewConfiguration.getDoubleTapTimeout().toLong()
        private val longPressTimeout = ViewConfiguration.getLongPressTimeout().toLong()
        /** m2.10：长按悬浮球说话（拖到改一改 / 取消），松开发给此刻对着的那件事。 */
        private val capsuleVoice = CapsuleVoice(ctx, wm, scope, onSend = { deliver(it, voice = true) }, onEdit = { editSpoken(it) }, toast = { toast(it) })

        /** Which display the preview is bound to, and whether through Bitmaps (fallback) or the zero-copy relay. */
        private var bound: AgentDisplay? = null
        private var boundShape: Pair<Int, Int>? = null
        private var usingFallback = false
        private var liveSurface: Surface? = null
        private var lastFrames = 0L
        private var lastFramesAt = 0L
        private var lastRate = 0L
        private var lastBitmap: Bitmap? = null

        fun start() {
            installDrag()
            installPanelDrag()
            installPreviewTouch()
            installResize()
            fallbackView.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> applyFallbackMatrix() }
            liveView.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                    val s = Surface(st)
                    liveSurface = s
                    val d = bound
                    if (d != null && !usingFallback && !d.attachPreview(s)) useFallback(d)
                }
                override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) = Unit
                override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                    liveSurface?.let { s -> if (!usingFallback) bound?.detachPreview(s); s.release() }
                    liveSurface = null
                    return true
                }
                override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
            }
            for (field in listOf(input, takeInput)) field.setOnTouchListener { _, e -> if (e.action == MotionEvent.ACTION_DOWN) focusable(true); false }
            input.setOnEditorActionListener { _, id, _ -> if (id == EditorInfo.IME_ACTION_SEND) { submit(); true } else false }
            takeInput.setOnEditorActionListener { _, id, _ -> if (id == EditorInfo.IME_ACTION_DONE) { sendTakeoverText(); true } else false }
            scope.launch { runCatching { Hoshino.client.events.collect(::onEvent) } }
            scope.launch {
                // Visibility is driven separately (debounced); render only when what is drawn changes.
                combine(controller.state, approvals, questions, PhoneTakeover.of(ctx).pending, controller.manual.active) { s, a, q, t, m ->
                    RenderKey(s, a.size + q.size + (if (t != null) 1 else 0), t, a.firstOrNull()?.id, q.firstOrNull()?.id, m != null)
                }.distinctUntilChanged().collect { k -> render(k.state, k.count, k.takeover, k.manual) }
            }
            scope.launch {
                combine(controller.state, approvals, questions, PhoneTakeover.of(ctx).pending, foreground) { _, _, _, _, _ -> Unit }
                    .collect { refreshVisibility() }
            }
            scope.launch {
                controller.manual.active.collect { m ->
                    if (m == null) { autoTakeover.ended(); autoJob?.cancel(); autoJob = null }
                    else autoTakeover.startedElsewhere(System.currentTimeMillis())
                    model.takeoverChanged(m != null)
                    if (m != null && dotAdded && !cardAdded) expand()
                    showTakeover(m != null)
                    refreshVisibility()
                }
            }
            scope.launch { controller.orientationMode.collect { m -> orientationButtons.forEach { (k, b) -> b.setTextColor(if (k == m) st.accent else st.ink2); b.typeface = android.graphics.Typeface.create("sans-serif-medium", if (k == m) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL) } } }
            scope.launch { PhoneDisplayFps.of(ctx).fps.collect { fpsValue.text = "$it fps" } }
            scope.launch { runCatching { Hoshino.client.sessions.collect { refreshVisibility() } } }
            // Collecting keeps DeviceState re-reading while "screen on but keyguard still up", so the ball comes back after unlock.
            scope.launch { device.locked.collect { refreshVisibility() } }
            scope.launch { PhoneConsent.of(ctx).state.collect { refreshVisibility() } }
            scope.launch { tuckSetting.on.collect { on -> if (!on) setTucked(false) else scheduleFade() } }
            scope.launch { ballMode.mode.collect { m -> modeButton.text = "显示：${m.label}"; refreshVisibility() } }
            scope.launch { controller.state.collect { s -> if (s.status != PhoneTaskState.Status.Idle) lastPhoneAt = System.currentTimeMillis() else if (lastPhoneAt != null) lastPhoneAt = System.currentTimeMillis() } }
            // m2.9.2: rebind (and resize the window to the new aspect) whenever the display turns portrait ⇄ landscape.
            scope.launch {
                var shapeJob: Job? = null
                controller.display.collect { d ->
                    shapeJob?.cancel()
                    bindPreview()
                    applyChatMode()
                    shapeJob = d?.let { disp -> scope.launch { disp.shape.collect { shapeChanged(disp) } } }
                }
            }
        }

        fun foreground(pkg: String?) { if (pkg != null) foreground.value = pkg; refreshVisibility() }

        private fun onEvent(e: HarnessEvent) {
            if (chatLog.onEvent(e) && cardAdded && e.sessionId == currentSid() && controller.display.value == null) card.post { renderChat() }
            when (e) {
                is HarnessEvent.ApprovalRequested -> approvals.value = approvals.value + Approval(e.sessionId, e.id, e.title, e.command, e.oneShot)
                is HarnessEvent.ApprovalResolved -> approvals.value = approvals.value.filterNot { it.id == e.id }
                is HarnessEvent.QuestionAsked -> questions.value = questions.value + Question(e.sessionId, e.id, e.question, e.options.map { it.label })
                is HarnessEvent.QuestionAnswered -> questions.value = questions.value.filterNot { it.id == e.id }
                else -> Unit
            }
        }

        private fun turnRunning(): Boolean {
            val sid = controller.state.value.sessionId ?: return false
            return runCatching { Hoshino.client.sessions.value.firstOrNull { it.id == sid }?.running == true }.getOrDefault(false)
        }

        private fun ownApp(): Boolean = _inApp.value > 0 || foreground.value == ctx.packageName

        /** (want, hideImmediately). Screen off / locked hide at once; everything else goes through the debounce. */
        private var policyRecheck: Long? = null
        private fun wanted(): Pair<Boolean, Boolean> {
            policyRecheck = null
            if (device.locked.value) return false to true
            val manual = controller.manual.active.value != null
            // m2.9.4: inside Hoshino (or while an in-app virtual screen is shown) the overlay never appears, even during a takeover.
            if (ownApp()) return false to true
            if (foreground.value == ctx.packageName && !manual) return false to false
            val s = controller.state.value
            val now = System.currentTimeMillis()
            val needsYou = approvals.value.isNotEmpty() || questions.value.isNotEmpty() || PhoneTakeover.of(ctx).pending.value != null || manual
            val phoneActive = s.status != PhoneTaskState.Status.Idle
            val running = turnRunning()
            // A task is "on" while the phone is driven, or the turn runs and the phone was touched recently (m2.11 smart mode).
            val on = needsYou || phoneActive || (running && lastPhoneAt?.let { now - it < BallPolicy.IDLE_GRACE_MS } == true)
            if (taskOn && !on) { finishedAt = now; snoozed = false }
            if (!taskOn && on) { finishedAt = null; stepBase = s.stepCount }
            taskOn = on
            val d = BallPolicy.decide(BallPolicy.Input(ballMode.mode.value, phoneActive, needsYou, running, lastPhoneAt, finishedAt, snoozed, cardAdded, now))
            policyRecheck = d.recheckAt
            showDone(d.done)
            return d.want to (ballMode.mode.value == BallMode.Off)
        }

        /** ✓ on the ball for a moment after the task ended (smart / always mode). */
        private fun showDone(done: Boolean) {
            if (done == doneShown) return
            doneShown = done
            updateFace(lastNeedsYou)
            if (done) { indicator(GREEN); setTucked(false); showFace(1f) } else render(controller.state.value, approvals.value.size + questions.value.size + (if (PhoneTakeover.of(ctx).pending.value != null) 1 else 0), PhoneTakeover.of(ctx).pending.value, controller.manual.active.value != null)
        }

        /** 「本次任务隐藏」: tuck the ball away until this task ends; anything that needs the user still brings it back. */
        private fun snooze() {
            snoozed = true
            closePanel()
            toast("这次任务先隐藏悬浮球；需要你时会再出现，或看通知")
            refreshVisibility()
        }

        /** The ball window is added once and removed once per debounced change; state only updates its content. */
        private fun refreshVisibility() {
            val (want, immediate) = wanted()
            val d = visibility.update(want, System.currentTimeMillis(), immediate)
            hideJob?.cancel(); hideJob = null
            listOfNotNull(d.recheckAt, policyRecheck).minOrNull()?.let { at -> hideJob = scope.launch { delay((at - System.currentTimeMillis()).coerceAtLeast(0) + 16); refreshVisibility() } }
            if (d.changed) {
                if (d.shown && !dotAdded) { runCatching { wm.addView(dot, dotParams); dotAdded = true }; scheduleFade() }
                if (!d.shown) {
                    // 胶囊收起（进了 Hoshino、打开应用内虚拟屏、锁屏）：说到一半的话丢掉、麦克风放开，不和应用内的输入栏抢
                    capsuleVoice.abort()
                    // Screen off / locked: nobody can operate the picture any more, so hand back before hiding.
                    val own = ownApp()
                    if (!own && controller.manual.active.value != null) controller.endManualTakeover()
                    if (immediate && !own) model.screenOff()
                    closePanel()
                    if (dotAdded) { runCatching { wm.removeView(dot) }; dotAdded = false }
                }
            } else if (d.shown && !dotAdded) {
                runCatching { wm.addView(dot, dotParams); dotAdded = true }
            }
            model.visibility(dotAdded)
            _visible.value = dotAdded
            bindPreview()
        }

        private fun render(s: PhoneTaskState, count: Int, takeover: PhoneTakeover.Pending?, manual: Boolean) {
            val needsYou = count > 0 || s.status == PhoneTaskState.Status.NeedsUser || s.status == PhoneTaskState.Status.Approval || takeover != null
            // 说着话时它换成「你来处理」：这段话直接丢掉（不憋着发出去），麦克风放开
            if (takeover != null && capsuleVoice.active) capsuleVoice.abort("这一步要你来处理，刚才的话没有发出去")
            indicator(when { needsYou || manual || s.status == PhoneTaskState.Status.WaitingUnlock -> st.warn; s.status == PhoneTaskState.Status.Working -> st.accent; else -> null })
            // Only wake the ball when it starts needing you; re-flashing on every emission was the "blinking".
            if (needsYou && !lastNeedsYou) scheduleFade()
            lastNeedsYou = needsYou
            updateFace(needsYou)
            model.taskActivity(s.status != PhoneTaskState.Status.Idle || turnRunning(), System.currentTimeMillis())
            title.text = when (s.status) {
                PhoneTaskState.Status.Working -> "正在操作 " + (s.app ?: "")
                PhoneTaskState.Status.NeedsUser -> "需要你处理"
                PhoneTaskState.Status.Approval -> "等你同意"
                PhoneTaskState.Status.TakenOver -> if (manual) "你在操作 · AI 已暂停" else "交给你了"
                PhoneTaskState.Status.WaitingUnlock -> "等待解锁"
                PhoneTaskState.Status.Idle -> if (count > 0) "共 $count 件事" else if (turnRunning()) "思考中 " + (s.app ?: "") else "Hoshino"
            } + if (count > 1) " · 共 $count 件" else ""
            current.text = s.recent.lastOrNull() ?: if (turnRunning()) "等待模型下一步" else if (controller.display.value != null) "空闲" else ""
            steps.text = s.recent.dropLast(1).reversed().joinToString("\n") { "· $it" }
            steps.visibility = if (s.recent.size > 1) View.VISIBLE else View.GONE
            reason.text = s.reason.orEmpty()
            reason.visibility = if (s.reason.isNullOrBlank()) View.GONE else View.VISIBLE
            takeButton.text = when { !manual -> "接管"; autoTakeover.mode == AutoTakeoverModel.Mode.Auto -> "保持接管"; else -> "交还" }
            takeButton.isEnabled = manual || (takeover == null && controller.display.value != null)
            takeButton.alpha = if (takeButton.isEnabled) 1f else 0.4f
            tick()
            applyControls()
            actions.removeAllViews()
            // Only the most urgent thing gets buttons (CU4): takeover, then approval, then question.
            // m2.25：一块浅底的「请你决定」区：一行说明 + 一排胶囊，第一个是主操作（实色），其余浅填充。
            if (takeover != null) {
                decision("这一步要你来：" + takeover.reason.ifBlank { "请在 App 里完成" }, listOfNotNull(
                    if (!takeover.movedToMain) "我来处理" to { PhoneTakeover.of(ctx).choose(PhoneTakeover.Choice.Take) } else null,
                    "处理好了" to { PhoneTakeover.of(ctx).choose(PhoneTakeover.Choice.Done) },
                    "跳过" to { PhoneTakeover.of(ctx).choose(PhoneTakeover.Choice.Skip) },
                ))
            } else approvals.value.firstOrNull()?.let { a ->
                // Same choices and labels as the chat approval card and the notification (approvalChoices).
                decision("${a.title}：${a.command}".take(240), approvalChoices(a.oneShot).map { d -> d.label to { respond(a, d) } })
            } ?: questions.value.firstOrNull()?.let { q ->
                decision(q.text.take(300), q.options.take(4).map { o -> o.take(12) to { answer(q, o) } })
            }
        }

        private fun decision(text: String, choices: List<Pair<String, () -> Unit>>) {
            val box = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(px(12), px(10), px(12), px(12))
                background = GradientDrawable().apply { cornerRadius = px(16).toFloat(); setColor(st.fill) }
                addView(TextView(ctx).apply { this.text = text; setTextColor(st.ink); textSize = 14f; maxLines = 5; ellipsize = android.text.TextUtils.TruncateAt.END; setLineSpacing(px(2).toFloat(), 1f) })
                // 两个以内一行；三个以上分两行，按钮不被挤成半个字。
                choices.chunked(2).forEachIndexed { r, chunk ->
                    val pills = chunk.mapIndexed { i, (label, act) ->
                        ui.pill(label, if (r == 0 && i == 0) CapsuleWidgets.Kind.Primary else CapsuleWidgets.Kind.Secondary) { act() }.apply {
                            // 次操作在浅底区块里用卡片色做底，和区块拉开一层。
                            if (r != 0 || i != 0) background = GradientDrawable().apply { cornerRadius = px(CapsuleStyle.BUTTON_DP).toFloat(); setColor(st.card) }
                        }
                    }
                    addView(ui.row(CapsuleStyle.GAP_DP, *pills.toTypedArray()), LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(if (r == 0) 10 else 8) })
                }
            }
            actions.addView(box, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(8) })
        }

        /** m2.12: what the ball says — ✓ / ! / 🔒 / steps of this task / H ([BallFace]). */
        private fun updateFace(needsYou: Boolean) {
            val s = controller.state.value
            val text = BallFace.label(doneShown, needsYou, s.status, BallFace.stepsOfTask(s.stepCount, stepBase))
            dot.setLabel(text, BallFace.textSp(text))
            dot.contentDescription = when (text) { "✓" -> "Hoshino 悬浮球：任务完成"; "!" -> "Hoshino 悬浮球：需要你处理"; "H" -> "Hoshino 悬浮球"; "🔒" -> "Hoshino 悬浮球：等待解锁"; else -> "Hoshino 悬浮球：已做 $text 步" }
        }

        /**
         * m2.12 吸边半隐藏 / m2.25 换位方式：先淡出（160ms）→ 窗口一步挪到新位置 → 再淡入，窗口尺寸不变、不逐帧 updateViewLayout。
         * m2.23 是 220ms 内每帧改窗口 x，窗口与内容不同步（一帧旧位置一帧新位置），贴边时边角一抖一抖。
         */
        private fun setTucked(on: Boolean, animate: Boolean = true) {
            if (on == tucked) return
            tucked = on
            val target = ballX(on)
            tuckAnim?.cancel(); tuckAnim = null
            val endFace = if (on) OverlayMotion.IDLE_ALPHA else 1f
            if (!dotAdded || !animate || st.motion <= 0f || ballHidden) {
                dotParams.x = target; if (dotAdded) runCatching { wm.updateViewLayout(dot, dotParams) }
                if (!ballHidden) { faceAnim?.cancel(); dot.face = endFace }
                return
            }
            animateFace(0f, OverlayMotion.FADE_MS, accel) {
                if (tucked != on) return@animateFace
                dotParams.x = target; runCatching { wm.updateViewLayout(dot, dotParams) }
                // 换完位置等一帧再淡入：新位置那一帧还是透明的，不会看到「旧位置的球跳到新位置」。
                dot.postOnAnimation { if (tucked == on && !ballHidden) animateFace(endFace, OverlayMotion.FADE_MS, decel) }
            }
        }

        /** 球的不透明度只画在画笔上（[BallView.face]），一个 ValueAnimator 统一管。 */
        private fun animateFace(to: Float, baseMs: Long, interp: android.animation.TimeInterpolator, end: (() -> Unit)? = null) {
            faceAnim?.cancel(); faceAnim = null
            val ms = OverlayMotion.duration(baseMs, st.motion)
            if (ms <= 0L || dot.face == to) { dot.face = to; end?.invoke(); return }
            faceAnim = android.animation.ValueAnimator.ofFloat(dot.face, to).apply {
                duration = ms; interpolator = interp
                addUpdateListener { dot.face = it.animatedValue as Float }
                addListener(object : android.animation.AnimatorListenerAdapter() {
                    private var cancelled = false
                    override fun onAnimationCancel(a: android.animation.Animator) { cancelled = true }
                    override fun onAnimationEnd(a: android.animation.Animator) { if (!cancelled) end?.invoke() }
                })
                start()
            }
        }

        private fun showFace(to: Float) { if (!ballHidden) animateFace(to, OverlayMotion.FADE_MS, decel) }

        /** 卡片展开：球淡出并且不再接收触摸（透明的窗口不能挡住下面的 App）。 */
        private fun hideBall() {
            ballHidden = true
            fadeJob?.cancel()
            animateFace(0f, OverlayMotion.FADE_MS, accel)
            if (tucked) { tucked = false; dotParams.x = ballX(false) }
            dotParams.flags = dotParams.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            if (dotAdded) runCatching { wm.updateViewLayout(dot, dotParams) }
        }

        /** 卡片收起动画播完：球在原处淡回来，恢复触摸。 */
        private fun showBall() {
            if (!ballHidden) return
            ballHidden = false
            dotParams.flags = dotParams.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
            if (dotAdded) runCatching { wm.updateViewLayout(dot, dotParams) }
            animateFace(1f, OverlayMotion.FADE_MS, decel)
            scheduleFade()
        }

        /** Elapsed time and the measured preview rate (zero-copy frames drawn per second). */
        private fun tick() {
            val now = System.currentTimeMillis()
            elapsed.text = model.elapsedMs(now)?.let { BallPanelModel.formatElapsed(it) }.orEmpty()
            val d = bound
            fpsLabel.text = when {
                d == null -> ""
                usingFallback -> "兼容预览 · 上限 ${PhoneDisplayFps.of(ctx).fps.value} fps"
                else -> {
                    // Measured over >= ~1 s windows only (render() also calls tick, at arbitrary moments).
                    if (lastFramesAt == 0L || now - lastFramesAt >= 900) {
                        val frames = d.previewFrames
                        if (lastFramesAt > 0) lastRate = (frames - lastFrames) * 1000 / (now - lastFramesAt)
                        lastFrames = frames; lastFramesAt = now
                    }
                    "零拷贝预览 · ${lastRate} fps（上限 ${PhoneDisplayFps.of(ctx).fps.value}，画面不动时不重画）"
                }
            }
        }

        private fun showTakeover(on: Boolean) {
            takeoverBar.visibility = if (on) View.VISIBLE else View.GONE
            steerRow.visibility = if (on) View.GONE else View.VISIBLE
            frameOverlay.visibility = if (on) View.VISIBLE else View.GONE
            if (!on) takeInput.setText("")
        }

        /** 「接管」 makes the takeover sticky (no automatic hand-back); 「交还」 ends it. */
        private fun toggleTakeover() {
            when (autoTakeover.button(System.currentTimeMillis())) {
                AutoTakeoverModel.Action.Begin -> if (!controller.beginManualTakeover()) { autoTakeover.beginFailed(); toast(takeoverRefusal()) }
                AutoTakeoverModel.Action.End -> { controller.endManualTakeover(); focusable(false); toast("已交还，AI 继续（已告诉它你改了什么）") }
                AutoTakeoverModel.Action.None -> toast("已保持接管：点「交还」前 AI 不会继续")
            }
            render(controller.state.value, approvals.value.size + questions.value.size, PhoneTakeover.of(ctx).pending.value, controller.manual.active.value != null)
        }

        private fun takeoverRefusal() = if (PhoneTakeover.of(ctx).pending.value != null) "AI 正在请你处理一步，用上面的按钮" else "后台屏还没打开，暂时不能操作"

        /**
         * 「自由操作」: a touch on the picture takes over at once (AI paused). Returns false when it cannot (no display,
         * the agent's own hand-over pending); then nothing is injected.
         */
        private fun touchTakeover(now: Long): Boolean {
            if (autoTakeover.touchDown(now) == AutoTakeoverModel.Action.Begin && !controller.beginManualTakeover()) {
                autoTakeover.beginFailed(); toast(takeoverRefusal()); return false
            }
            autoJob?.cancel(); autoJob = null
            val active = controller.manual.active.value != null
            if (!active && now - lastTakeoverHint > 3_000) { lastTakeoverHint = now; toast("先点「接管」才能操作虚拟屏") }
            return active
        }
        private var lastTakeoverHint = 0L

        private fun touchReleased(now: Long) {
            autoTakeover.touchUp(now)
            scheduleAutoReturn()
        }

        /** Hands the display back to the AI after the idle time of an automatic takeover. */
        private fun scheduleAutoReturn() {
            autoJob?.cancel(); autoJob = null
            val at = autoTakeover.nextCheckAt() ?: return
            autoJob = scope.launch {
                delay((at - System.currentTimeMillis()).coerceAtLeast(0) + 16)
                if (autoTakeover.tick(System.currentTimeMillis()) == AutoTakeoverModel.Action.End) {
                    controller.endManualTakeover(); focusable(false); toast("你停下了，AI 继续")
                } else scheduleAutoReturn()
            }
        }

        private fun ensureTakeover(): Boolean {
            val now = System.currentTimeMillis()
            if (controller.manual.active.value != null) { autoTakeover.activity(now); scheduleAutoReturn(); return true }
            val ok = touchTakeover(now)
            touchReleased(now)
            return ok
        }

        // ---------- user input while taken over ----------

        private fun inject(kind: ManualTakeover.Input, call: suspend (IHoshinoPhoneShell, Int) -> Boolean) {
            scope.launch { if (!controller.manualInput(kind, call)) toast("没有送达后台屏") }
        }

        private fun sendKey(code: Int) { if (ensureTakeover()) inject(ManualTakeover.Input.Key) { sh, id -> sh.injectKey(id, code) } }

        /** Printable text key by key; anything else (e.g. Chinese) through the helper's borrowed clipboard + Ctrl+V. */
        private fun sendTakeoverText() {
            val text = takeInput.text?.toString().orEmpty()
            if (text.isEmpty() || !ensureTakeover()) return
            takeInput.setText("")
            inject(ManualTakeover.Input.Text) { sh, id ->
                if (ShellText.typeable(text) && sh.injectText(id, text) == ShellText.TEXT_TYPED) true
                else if (text.length > ShellText.MAX_CHARS || sh.setClipText(text) != 1) false
                else try { sh.injectCtrlKey(id, KeyEvent.KEYCODE_V).also { delay(PASTE_SETTLE_MS) } } finally { runCatching { sh.restoreClip() } }
            }
        }

        private val strokeX = ArrayList<Int>()
        private val strokeY = ArrayList<Int>()
        private val strokeT = ArrayList<Long>()
        private var strokeDown = 0L
        private var strokeMoved = 0f
        private var strokeStartX = 0f
        private var strokeStartY = 0f
        private var stroking = false
        private var pinching = false
        private var pinchStartW = 0
        private var pinchScale = 1f

        /**
         * Picture touches. One finger: operates the agent display at any time (自由操作 takes over automatically on the
         * first touch); two fingers: pinch to resize, never injected. Mapping goes through [PreviewTransform], the same
         * transform the picture is drawn with.
         */
        private fun installPreviewTouch() {
            val scale = ScaleGestureDetector(ctx, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                override fun onScaleBegin(d: ScaleGestureDetector): Boolean { pinching = true; stroking = false; pinchStartW = previewW; pinchScale = 1f; return true }
                override fun onScale(d: ScaleGestureDetector): Boolean {
                    pinchScale *= d.scaleFactor
                    val (sw, sh) = sourceSize()
                    applyPreviewSize(PreviewGeometry.pinch(pinchStartW, pinchScale, sw, sh, limits()))
                    autoTakeover.activity(System.currentTimeMillis())
                    return true
                }
                override fun onScaleEnd(d: ScaleGestureDetector) { savePanel() }
            })
            previewBox.setOnTouchListener { _, e ->
                scale.onTouchEvent(e)
                val disp = controller.display.value
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        pinching = false
                        stroking = false
                        val hit = disp?.let { transform(it).toDisplay(e.x, e.y) }
                        if (hit != null && touchTakeover(System.currentTimeMillis())) {
                            strokeX.clear(); strokeY.clear(); strokeT.clear()
                            strokeDown = e.eventTime; strokeMoved = 0f; strokeStartX = e.x; strokeStartY = e.y
                            strokeX += hit.first; strokeY += hit.second; strokeT += 0L
                            stroking = true
                        } else if (hit != null) autoTakeover.touchUp(System.currentTimeMillis())
                        touchCounted = hit != null
                    }
                    MotionEvent.ACTION_POINTER_DOWN -> stroking = false
                    MotionEvent.ACTION_MOVE -> if (stroking && !pinching && disp != null) {
                        for (h in 0 until e.historySize) addPoint(e.getHistoricalX(h), e.getHistoricalY(h), e.getHistoricalEventTime(h), disp)
                        addPoint(e.x, e.y, e.eventTime, disp)
                    }
                    MotionEvent.ACTION_UP -> {
                        if (stroking && !pinching && disp != null) { addPoint(e.x, e.y, e.eventTime, disp); finishStroke(e.eventTime - strokeDown) }
                        stroking = false
                        if (touchCounted) { touchCounted = false; touchReleased(System.currentTimeMillis()) }
                    }
                    MotionEvent.ACTION_CANCEL -> {
                        stroking = false
                        if (touchCounted) { touchCounted = false; touchReleased(System.currentTimeMillis()) }
                    }
                }
                true
            }
        }

        private var touchCounted = false

        private fun transform(d: AgentDisplay) = PreviewTransform(d.width, d.height, previewBox.width, previewBox.height)

        private fun addPoint(vx: Float, vy: Float, time: Long, disp: AgentDisplay) {
            strokeMoved = maxOf(strokeMoved, hypot(vx - strokeStartX, vy - strokeStartY))
            val (x, y) = transform(disp).toDisplayClamped(vx, vy)
            strokeX += x; strokeY += y; strokeT += time - strokeDown
        }

        private fun finishStroke(durationMs: Long) {
            stroking = false
            val x0 = strokeX.first(); val y0 = strokeY.first()
            when (PreviewGeometry.classify(strokeMoved, durationMs, touchSlop.toFloat())) {
                PreviewGeometry.Gesture.Tap -> inject(ManualTakeover.Input.Tap) { sh, id -> sh.injectTap(id, x0, y0) }
                PreviewGeometry.Gesture.LongPress -> {
                    val hold = durationMs.coerceIn(PreviewGeometry.LONG_PRESS_MS, PreviewGeometry.MAX_STROKE_MS)
                    inject(ManualTakeover.Input.LongPress) { sh, id -> sh.injectStroke(id, intArrayOf(x0, x0), intArrayOf(y0, y0), longArrayOf(0, hold)) }
                }
                PreviewGeometry.Gesture.Swipe -> {
                    val (xs, ys, ts) = PreviewGeometry.thinStroke(strokeX.toIntArray(), strokeY.toIntArray(), strokeT.toLongArray())
                    inject(ManualTakeover.Input.Swipe) { sh, id -> sh.injectStroke(id, xs, ys, ts) }
                }
            }
        }

        // ---------- panel size and position ----------

        private fun sourceSize(): Pair<Int, Int> {
            val disp = controller.display.value
            return if (disp != null) disp.width to disp.height
            else ctx.resources.displayMetrics.let { minOf(it.widthPixels, it.heightPixels) to maxOf(it.widthPixels, it.heightPixels) }
        }

        private fun currentOrientation(): DisplayOrientation = sourceSize().let { (w, h) -> OrientationPolicy.of(w, h) }

        private fun prefKey(o: DisplayOrientation) = "previewW_" + o.key

        private fun savedPreviewW(o: DisplayOrientation): Int =
            prefs.getInt(prefKey(o), if (o == DisplayOrientation.Portrait) prefs.getInt("previewW", px(DEFAULT_PREVIEW_DP)) else px(DEFAULT_LANDSCAPE_DP))

        /**
         * From about ball size up to nearly the whole screen. Only the title bar (and the control panel or a pending
         * question, when shown) is subtracted — before m2.9.2 a fixed ~300 dp of process lines left almost no range.
         */
        private fun limits(): PreviewGeometry.Limits {
            val dm = ctx.resources.displayMetrics
            // 画面以外的所有高度：标题栏、状态 + 控制行（+ 展开的「更多」）、待决定区、输入行、回到 Hoshino、卡片内边距与阴影边。
            val controlsH = if (controls.visibility == View.VISIBLE) controls.height.takeIf { it > 0 } ?: px(CONTROLS_DP) else 0
            val extra = controlsH + (if (actions.childCount > 0) actions.height else 0)
            val chromeH = px(HEADER_DP) + px(2) + extra + px(8 + CapsuleStyle.TOUCH_DP) + px(CapsuleStyle.TOUCH_DP) + px(8) + 2 * cardRoom + px(SCREEN_MARGIN_DP)
            return PreviewGeometry.limitsFor(dm.widthPixels, dm.heightPixels, 2 * pad + 2 * cardRoom + px(SCREEN_MARGIN_DP), chromeH, px(MIN_PREVIEW_DP))
        }

        /** Updates the picture box and the window's LayoutParams in place (live while dragging / pinching). */
        private fun applyPreviewSize(width: Int) {
            val (sw, sh) = sourceSize()
            previewW = PreviewGeometry.clampWidth(width, sw, sh, limits())
            val lp = previewBox.layoutParams as LinearLayout.LayoutParams
            val h = PreviewGeometry.heightFor(previewW, sw, sh)
            if (lp.width != previewW || lp.height != h) {
                lp.width = previewW
                lp.height = h
                previewBox.layoutParams = lp
            }
            applyCardWidth()
            applyFallbackMatrix()
        }

        private fun resetZoom() {
            prefs.edit().remove(prefKey(currentOrientation())).apply()
            applyPreviewSize(if (currentOrientation() == DisplayOrientation.Portrait) px(DEFAULT_PREVIEW_DP) else px(DEFAULT_LANDSCAPE_DP))
            savePanel()
        }

        private fun stepFps(delta: Int) {
            val fps = PhoneDisplayFps.of(ctx)
            fps.set(fps.fps.value + delta)
        }

        private fun showControls(on: Boolean) {
            // m2.25：控制行常驻（有虚拟屏/任务时），这里只开合「更多」。
            controlsShown = on
            moreBox.visibility = if (on) View.VISIBLE else View.GONE
            if (on) focusable(false)
            // Re-fit: the controls take room; the saved size comes back when they are folded away again.
            applyPreviewSize(savedPreviewW(currentOrientation()))
            card.post { clampPanel() }
        }

        private fun placePanel() {
            val dm = ctx.resources.displayMetrics
            val w = cardParams.width.takeIf { it > 0 } ?: px(DEFAULT_PREVIEW_DP)
            val savedX = prefs.getInt("panelX", -1)
            val savedY = prefs.getInt("panelY", -1)
            cardParams.x = if (savedX >= 0) savedX else (dm.widthPixels - w) / 2
            cardParams.y = if (savedY >= 0) savedY else dm.heightPixels / 8
            clampPanel()
        }

        private fun clampPanel() {
            val dm = ctx.resources.displayMetrics
            val h = cardFrame.height.takeIf { it > 0 } ?: (previewBox.layoutParams.height + px(HEADER_DP) + 2 * pad + 2 * cardRoom)
            // 看得见的卡片不出屏；四周的阴影空边可以出屏。
            val (x, y) = PreviewGeometry.clampPosition(cardParams.x + cardRoom, cardParams.y + cardRoom, (cardParams.width - 2 * cardRoom).coerceAtLeast(1), (h - 2 * cardRoom).coerceAtLeast(1), dm.widthPixels, dm.heightPixels)
            cardParams.x = x - cardRoom; cardParams.y = y - cardRoom
            if (cardAdded) runCatching { wm.updateViewLayout(cardFrame, cardParams) }
        }

        private fun savePanel() {
            clampPanel()
            val e = prefs.edit().putInt("panelX", cardParams.x).putInt("panelY", cardParams.y)
            // The size is remembered per orientation, and only the size the user chose without the controls open.
            if (!controlsShown) e.putInt(prefKey(currentOrientation()), previewW)
            e.apply()
        }

        /**
         * Title bar and border (the card's padding): drag moves the panel (Mika OverlayFrame rule: only past the touch
         * slop, deltas in screen coordinates); single tap toggles the control panel; double tap minimizes to the ball.
         * The single tap waits for the double-tap timeout, so a double tap never opens the controls first.
         */
        private fun installPanelDrag() {
            val taps = TapClassifier(touchSlop.toFloat(), doubleTapTimeout)
            var downX = 0f; var downY = 0f; var startX = 0; var startY = 0
            var pending: Job? = null
            val listener = View.OnTouchListener { _, e ->
                val now = e.eventTime
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> { pending?.cancel(); taps.down(now, e.rawX, e.rawY); downX = e.rawX; downY = e.rawY; startX = cardParams.x; startY = cardParams.y }
                    MotionEvent.ACTION_MOVE -> if (taps.move(e.rawX, e.rawY)) {
                        cardParams.x = startX + (e.rawX - downX).toInt(); cardParams.y = startY + (e.rawY - downY).toInt()
                        runCatching { wm.updateViewLayout(cardFrame, cardParams) }
                    }
                    MotionEvent.ACTION_UP -> {
                        val wasDrag = taps.dragging
                        when (taps.up(now)) {
                            TapClassifier.Click.Double -> collapse()
                            else -> taps.pendingUntil?.let { at ->
                                pending = scope.launch {
                                    delay((at - now).coerceAtLeast(0) + 8)
                                    if (taps.flush(at) == TapClassifier.Click.Single) showControls(!controlsShown)
                                }
                            }
                        }
                        if (wasDrag) savePanel()
                    }
                    MotionEvent.ACTION_CANCEL -> { if (taps.dragging) savePanel(); taps.cancel() }
                }
                true
            }
            header.setOnTouchListener(listener)
            card.setOnTouchListener(listener)
        }

        private fun installResize() {
            var downX = 0f; var downY = 0f; var startW = 0
            resizeHandle.setOnTouchListener { v, e ->
                val (sw, sh) = sourceSize()
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> { v.parent?.requestDisallowInterceptTouchEvent(true); downX = e.rawX; downY = e.rawY; startW = previewW }
                    MotionEvent.ACTION_MOVE -> applyPreviewSize(PreviewGeometry.resizeByCorner(startW, e.rawX - downX, e.rawY - downY, sw, sh, limits()))
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> savePanel()
                }
                true
            }
        }

        // ---------- preview binding: rendering only while the panel is open ----------

        private fun bindPreview() {
            val d = controller.display.value
            val want = model.rendering && cardAdded && d != null
            if (!want) {
                unbindPreview()
                placeholder.text = if (d == null) "后台屏还没打开（任务开始后出现）" else ""
                return
            }
            if (bound === d && boundShape == d!!.shape.value) return
            unbindPreview()
            bound = d
            boundShape = d!!.shape.value
            placeholder.text = ""
            applyPreviewSize(savedPreviewW(d.orientation))
            if (d.zeroCopy) {
                usingFallback = false
                liveView.visibility = View.VISIBLE
                fallbackView.visibility = View.GONE
                liveSurface?.let { s -> if (!d.attachPreview(s)) useFallback(d) }
            } else useFallback(d)
        }

        /** The display turned portrait ⇄ landscape: new aspect, new saved size, rebind (the relay may be gone). */
        private fun shapeChanged(d: AgentDisplay) {
            if (bound === d && boundShape != d.shape.value) { unbindPreview(); bindPreview() }
            else if (bound == null && cardAdded) applyPreviewSize(savedPreviewW(d.orientation))
            card.post { clampPanel() }
        }

        private fun useFallback(d: AgentDisplay) {
            liveSurface?.let { s -> if (!usingFallback) d.detachPreview(s) }
            usingFallback = true
            liveView.visibility = View.GONE
            fallbackView.visibility = View.VISIBLE
            d.previewWatchers++
            d.previewNow()?.let(::showFrame)
            frameJob?.cancel()
            frameJob = scope.launch { d.frames.collect { b -> if (b != null) showFrame(b) } }
        }

        private fun showFrame(b: Bitmap) {
            lastBitmap = b
            fallbackView.setImageBitmap(b)
            applyFallbackMatrix()
        }

        /** Draws the preview Bitmap into exactly the rectangle the touches are mapped through ([PreviewTransform]). */
        private fun applyFallbackMatrix() {
            val b = lastBitmap ?: return
            val d = controller.display.value ?: return
            if (fallbackView.width <= 0 || fallbackView.height <= 0) return
            val t = PreviewTransform(d.width, d.height, fallbackView.width, fallbackView.height)
            fallbackView.imageMatrix = android.graphics.Matrix().apply { setValues(t.bitmapMatrix(b.width, b.height)) }
        }

        private fun unbindPreview() {
            val d = bound ?: return
            frameJob?.cancel(); frameJob = null
            if (usingFallback) d.previewWatchers = (d.previewWatchers - 1).coerceAtLeast(0)
            else liveSurface?.let { d.detachPreview(it) }
            usingFallback = false
            bound = null
            boundShape = null
            lastBitmap = null
            lastFrames = 0; lastFramesAt = 0; lastRate = 0
        }

        // ---------- expand / collapse ----------

        private var cardAnim: android.animation.ValueAnimator? = null
        /** 0 = 收在球里，1 = 完全展开；缩放和透明度都由它算（[OverlayMotion.scaleAt] / [OverlayMotion.alphaAt]）。 */
        private var cardProgress = 1f
        /** 每次 [animateCard] 加一；超时兜底只处理自己那一次。 */
        private var cardGen = 0

        private fun setCardProgress(v: Float) {
            cardProgress = v
            val sc = OverlayMotion.scaleAt(v)
            card.scaleX = sc; card.scaleY = sc; card.alpha = OverlayMotion.alphaAt(v)
        }

        /** 缩放原点：球所在的那一侧、球心的高度，夹在卡片自身范围内（永远不出窗口，见 [OverlayMotion]）。 */
        private fun cardOrigin() {
            val w = card.width; val h = card.height
            if (w <= 0 || h <= 0) return
            val (ox, oy) = OverlayMotion.origin(ballLeft(), dotParams.y + ballWin / 2, cardParams.y + cardRoom, w, h)
            card.pivotX = ox; card.pivotY = oy
        }

        /** 唯一的卡片动画：从当前进度走到 [to]，展开减速、收起加速，时长按剩余距离比例缩短（中途反向不跳）。 */
        private fun animateCard(to: Float, end: (() -> Unit)? = null) {
            cardAnim?.cancel(); cardAnim = null
            val opening = to > cardProgress
            val ms = (OverlayMotion.duration(if (opening) OverlayMotion.IN_MS else OverlayMotion.OUT_MS, st.motion) * kotlin.math.abs(to - cardProgress)).toLong()
            if (ms <= 0L) { setCardProgress(to); end?.invoke(); return }
            cardOrigin()
            cardAnim = android.animation.ValueAnimator.ofFloat(cardProgress, to).apply {
                duration = ms; interpolator = if (opening) decel else accel
                addUpdateListener { setCardProgress(it.animatedValue as Float) }
                addListener(object : android.animation.AnimatorListenerAdapter() {
                    private var cancelled = false
                    override fun onAnimationCancel(a: android.animation.Animator) { cancelled = true }
                    override fun onAnimationEnd(a: android.animation.Animator) { if (!cancelled) end?.invoke() }
                })
                start()
            }
            // 悬浮窗偶尔拿不到后续帧（Mika #323 同类问题）：超时直接落位，卡片不会停在半开 / 半收。
            val gen = ++cardGen
            scope.launch {
                delay(ms + 500)
                if (gen == cardGen && cardProgress != to && cardAnim?.isRunning != true) { setCardProgress(to); end?.invoke() }
            }
        }

        private fun expand(withControls: Boolean = false) {
            if (cardAdded) { if (withControls && !controlsShown) showControls(true); return }
            if (model.mode == BallPanelModel.Mode.Ball) model.tapBall()
            if (model.mode != BallPanelModel.Mode.Panel) return
            // m2.25：控制行按状态常驻，「更多」默认收起；withControls 不再打开「更多」（球单击就是展开卡片）。
            controlsShown = false
            moreBox.visibility = View.GONE
            applyChatMode()
            applyPreviewSize(savedPreviewW(currentOrientation()))
            placePanel()
            // 窗口一次就是最终大小和位置；内容从球那一侧长出来（只动图层，不逐帧改窗口）。
            val reuse = cardFrame.isAttachedToWindow // 收起动画还没播完又展开：原地反向，不摘窗口、不闪
            if (reuse) { cardAdded = true; runCatching { wm.updateViewLayout(cardFrame, cardParams) } }
            else {
                setCardProgress(if (st.motion > 0f) 0f else 1f)
                runCatching { wm.addView(cardFrame, cardParams); cardAdded = true }
            }
            hideBall()
            if (st.motion > 0f) {
                if (reuse) animateCard(1f)
                // 刚加上的窗口第一帧要排版、分配缓冲，最慢：等它画完（透明）再起步，动画头几帧不被吃掉。
                else cardFrame.post { cardFrame.postOnAnimation { if (cardAdded) animateCard(1f) } }
            }
            bindPreview()
            tickJob?.cancel()
            tickJob = scope.launch { while (isActive) { tick(); delay(1_000) } }
            card.post { clampPanel() }
        }

        /**
         * Minimize to the ball (double tap / 「—」): stops rendering. An automatic takeover (自由操作) is handed back first;
         * a takeover the user made sticky with 「接管」 is refused (the picture is the only way to operate).
         */
        private fun collapse() {
            if (autoTakeover.mode == AutoTakeoverModel.Mode.Auto && controller.manual.active.value != null) {
                controller.endManualTakeover()
                model.takeoverChanged(false)
            }
            if (!model.collapse()) { toast("接管中不能收起，先点「交还」"); return }
            closePanel()
            refreshVisibility()
        }

        private fun closePanel() {
            focusable(false)
            tickJob?.cancel(); tickJob = null
            unbindPreview()
            if (cardAdded) {
                cardAdded = false
                // 收回到球那一侧（同一个原点、同一条进度），播完才移除窗口，球再在原处淡回。
                if (st.motion > 0f && cardFrame.isAttachedToWindow) {
                    animateCard(0f) { if (!cardAdded) { runCatching { wm.removeView(cardFrame) }; showBall() } }
                } else { runCatching { wm.removeView(cardFrame) }; showBall() }
            }
            model.takeoverChanged(controller.manual.active.value != null)
            if (model.mode == BallPanelModel.Mode.Panel) model.collapse()
            if (!ballHidden) scheduleFade()
        }

        private fun respond(a: Approval, d: ApprovalDecision) {
            approvals.value = approvals.value.filterNot { it.id == a.id }
            scope.launch(Dispatchers.IO) { runCatching { Hoshino.client.respondApproval(a.sessionId, a.id, d) } }
        }

        private fun answer(q: Question, text: String) {
            questions.value = questions.value.filterNot { it.id == q.id }
            scope.launch(Dispatchers.IO) { runCatching { Hoshino.client.answerQuestion(q.sessionId, q.id, text) } }
        }

        /** Panel input: answer the open question, else steer the running task (CU3/RT18). */
        private fun submit() {
            val text = input.text?.toString()?.trim().orEmpty()
            if (text.isEmpty()) return
            input.setText("")
            focusable(false)
            deliver(text, voice = false)
        }

        /**
         * 发给此刻对着的那件事：有待回答的问题就回答；任务在跑就插话（语音说的整句「停止」按停止处理）；否则作为新消息发出。
         * 面板输入和长按说话共用。
         */
        private fun deliver(text: String, voice: Boolean) {
            questions.value.firstOrNull()?.let { answer(it, text); if (voice) toast("已回答：" + text.take(20)); return }
            val sid = currentSid() ?: return toast("先在 Hoshino 里开一个对话")
            scope.launch(Dispatchers.IO) {
                val running = Hoshino.client.sessions.value.firstOrNull { it.id == sid }?.running == true
                if (voice && running && dev.hoshino.bridge.voice.VoiceRouting.isStop(text)) {
                    withContext(Dispatchers.Main) { stopTask(); toast("已按你说的停止当前任务") }
                    return@launch
                }
                runCatching { if (running) Hoshino.client.steer(sid, text) else Hoshino.client.send(sid, text, emptyList(), options(sid)) }
                    .onSuccess { if (voice) withContext(Dispatchers.Main) { toast((if (running) "已插话：" else "已发送：") + text.take(20)) } }
                    .onFailure { withContext(Dispatchers.Main) { toast("没有发出去：" + (it.message ?: "")) } }
            }
        }

        /** 长按说话拖到「改一改」：打开面板、把字放进输入框，接着改再发。 */
        private fun editSpoken(text: String) {
            if (!cardAdded) expand()
            input.setText(text)
            input.setSelection(text.length)
            focusable(true)
            input.requestFocus()
        }

        private fun options(sid: String): TurnOptions {
            val row = Hoshino.client.sessions.value.firstOrNull { it.id == sid }
            return TurnOptions(row?.presetId ?: "standard", row?.tier ?: app.hoshino.harness.core.PermissionTier.entries.first(), Hoshino.client.routing.value.main, ReasoningEffort.Medium, false)
        }

        private fun stopTask() {
            // Stop wins over a takeover: hand back first so the waiting action sees the stop and ends.
            if (controller.manual.active.value != null) controller.endManualTakeover()
            val sid = controller.state.value.sessionId
            controller.stop(sid, "用户在悬浮球里停止")
            if (sid != null) scope.launch(Dispatchers.IO) { runCatching { Hoshino.client.stop(sid) } }
        }

        /**
         * CU5: hide the overlay, wait two frames so it is not in the picture, read the main screen's tree
         * (OCR when thin) and screenshot, then send both to the conversation. Secure screens send only the app name.
         */
        private fun sendScreen() {
            val sid = Hoshino.client.preferredSessionId ?: return toast("先在 Hoshino 里开一个对话")
            scope.launch {
                if (controller.manual.active.value == null) collapse()
                dot.visibility = View.INVISIBLE
                cardFrame.visibility = View.INVISIBLE
                delay(2 * 17L + 30)
                val read = runCatching { withContext(Dispatchers.Default) { controller.readMainScreen() } }
                dot.visibility = View.VISIBLE
                cardFrame.visibility = View.VISIBLE
                val (snap, frame) = read.getOrElse { return@launch toast("读不到当前屏幕：" + (it.message ?: "")) }
                withContext(Dispatchers.IO) {
                    val attachments = mutableListOf<Attachment>()
                    frame?.let { bmp ->
                        val name = UUID.randomUUID().toString() + ".jpg"
                        val file = File(File(ctx.cacheDir, "imports").apply { mkdirs() }, name)
                        file.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 85, it) }
                        bmp.recycle()
                        attachments += Attachment(name, "此刻的屏幕.jpg", AttachmentKind.Image, "${file.length() / 1024} KB")
                    }
                    val text = UserScreenText.build(snap)
                    runCatching { Hoshino.client.send(sid, text, attachments, options(sid)) }
                        .onFailure { withContext(Dispatchers.Main) { toast("没有发出去：" + (it.message ?: "")) } }
                }
                toast("已把此刻的屏幕发给 Hoshino")
            }
        }

        private fun focusable(on: Boolean) {
            if (!cardAdded) return
            cardParams.flags = if (on) cardParams.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv() else cardParams.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
            cardParams.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN
            runCatching { wm.updateViewLayout(cardFrame, cardParams) }
        }

        /**
         * 醒来 → 闲置 [FADE_AFTER_MS] 后只做一件事：能吸边就吸边（淡出 → 换位 → 以 60% 淡入），不能就原地淡到 60%。
         * m2.23 是先淡到 40%、再逐帧滑半个身位，两段各自的动画叠在一起。
         */
        private fun scheduleFade() {
            fadeJob?.cancel()
            if (ballHidden) return
            setTucked(false)
            if (!tucked && dot.face < 1f && faceAnim?.isRunning != true) showFace(1f)
            fadeJob = scope.launch {
                delay(FADE_AFTER_MS)
                if (!cardAdded && !touching && !ballHidden) {
                    if (BallFace.shouldTuck(tuckSetting.on.value, lastNeedsYou, cardAdded, touching, doneShown)) setTucked(true)
                    else animateFace(OverlayMotion.IDLE_ALPHA, 300L, decel)
                }
            }
        }

        /**
         * Ball: drag moves it (snaps to the edge, never a click); single tap opens the panel with its control panel; double
         * tap minimizes (an open panel goes back to the ball and stops rendering). The single tap waits for the double-tap
         * timeout ([ViewConfiguration.getDoubleTapTimeout]) so the two never both fire.
         */
        private fun installDrag() {
            val taps = TapClassifier(touchSlop.toFloat(), doubleTapTimeout)
            var downX = 0f; var downY = 0f; var startX = 0; var startY = 0
            var pending: Job? = null
            var longPress: Job? = null
            var talking = false
            dot.setOnTouchListener { _, e ->
                val now = e.eventTime
                // m2.10：长按（没挪动）开始说话；说话时手指移动只用来选落点，不拖球，抬起即松开
                if (talking) {
                    when (e.actionMasked) {
                        MotionEvent.ACTION_MOVE -> capsuleVoice.move(e.rawX, e.rawY)
                        MotionEvent.ACTION_UP -> { touching = false; talking = false; capsuleVoice.end(); taps.cancel(); scheduleFade() }
                        MotionEvent.ACTION_CANCEL -> { touching = false; talking = false; capsuleVoice.abort(); taps.cancel(); scheduleFade() }
                    }
                    return@setOnTouchListener true
                }
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        touching = true; setTucked(false, animate = false); snapAnim?.cancel(); snapAnim = null
                        faceAnim?.cancel(); dot.face = 1f
                        pending?.cancel(); taps.down(now, e.rawX, e.rawY); downX = e.rawX; downY = e.rawY; startX = dotParams.x; startY = dotParams.y; fadeJob?.cancel()
                        longPress?.cancel()
                        longPress = scope.launch {
                            delay(longPressTimeout)
                            if (taps.dragging || capsuleVoice.active) return@launch
                            // 长按到点：无论能不能说，这一下都不再算单击/双击
                            taps.cancel()
                            if (capsuleVoice.begin(dotParams.y, dot.height)) {
                                talking = true
                                dot.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                            }
                        }
                    }
                    MotionEvent.ACTION_MOVE -> if (taps.move(e.rawX, e.rawY)) {
                        longPress?.cancel()
                        dotParams.x = startX + (e.rawX - downX).toInt(); dotParams.y = startY + (e.rawY - downY).toInt()
                        runCatching { wm.updateViewLayout(dot, dotParams) }
                    }
                    MotionEvent.ACTION_UP -> {
                        touching = false
                        longPress?.cancel()
                        val wasDrag = taps.dragging
                        when (taps.up(now)) {
                            TapClassifier.Click.Double -> { if (cardAdded) collapse(); scheduleFade() }
                            else -> taps.pendingUntil?.let { at ->
                                pending = scope.launch {
                                    delay((at - now).coerceAtLeast(0) + 8)
                                    if (taps.flush(at) == TapClassifier.Click.Single) { if (cardAdded) showControls(!controlsShown) else expand(withControls = true) }
                                }
                            }
                        }
                        if (wasDrag) snap() else scheduleFade()
                    }
                    MotionEvent.ACTION_CANCEL -> { touching = false; longPress?.cancel(); if (taps.dragging) snap() else scheduleFade(); taps.cancel() }
                }
                true
            }
        }

        private var snapAnim: android.animation.ValueAnimator? = null

        /**
         * Snap to the nearest side; remember side and height ratio (survives rotation and restarts).
         * 松手后滑到边上：220ms 减速（Mika SNAP_MS 同值）。拖动本身就是逐事件挪窗口，松手这一小段延续同一种方式最顺。
         */
        private fun snap() {
            val dm = ctx.resources.displayMetrics
            val left = BallGeometry.centerX(dotParams.x, ballD, ballRoom) < dm.widthPixels / 2
            tuckAnim?.cancel(); tucked = false
            prefs.edit().putBoolean("left", left).apply()
            val toX = ballX(false)
            dotParams.y = dotParams.y.coerceIn(0, (dm.heightPixels - ballWin).coerceAtLeast(0))
            prefs.edit().putFloat("yRatio", dotParams.y.toFloat() / dm.heightPixels).apply()
            snapAnim?.cancel(); snapAnim = null
            val ms = OverlayMotion.duration(OverlayMotion.SNAP_MS, st.motion)
            if (ms > 0L && dotParams.x != toX) {
                snapAnim = android.animation.ValueAnimator.ofInt(dotParams.x, toX).apply {
                    duration = ms; interpolator = decel
                    addUpdateListener { v -> dotParams.x = v.animatedValue as Int; if (dotAdded) runCatching { wm.updateViewLayout(dot, dotParams) } }
                    start()
                }
            } else { dotParams.x = toX; runCatching { wm.updateViewLayout(dot, dotParams) } }
            scheduleFade()
        }

        private fun overlayParams(w: Int, h: Int) = WindowManager.LayoutParams(
            w, h, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        )

        private fun editText(hint: String) = EditText(ctx).apply {
            this.hint = hint; setTextColor(st.ink); setHintTextColor(st.ink3); textSize = 15f
            setPadding(px(16), 0, px(16), 0); gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply { cornerRadius = px(CapsuleStyle.TOUCH_DP).toFloat(); setColor(st.fill) }
            inputType = InputType.TYPE_CLASS_TEXT; isFocusable = true
        }
        private fun toast(text: String) { Toast.makeText(ctx, text, Toast.LENGTH_SHORT).show() }

        fun dispose() {
            tuckAnim?.cancel()
            capsuleVoice.abort()
            hideJob?.cancel()
            visibility.reset()
            if (controller.manual.active.value != null) controller.endManualTakeover()
            model.takeoverChanged(false)
            closePanel()
            // 服务要走了：不等收起动画，立即摘掉卡片窗口。
            cardAnim?.cancel(); faceAnim?.cancel(); snapAnim?.cancel()
            if (cardFrame.isAttachedToWindow) runCatching { wm.removeViewImmediate(cardFrame) }
            if (dotAdded) runCatching { wm.removeView(dot) }
            dotAdded = false
            scope.cancel()
        }

        companion object {
            val GREEN = Color.parseColor("#FF34C759")
            const val FADE_AFTER_MS = 3_000L
            const val DEFAULT_PREVIEW_DP = 180
            /** m2.25 悬浮球：44dp 圆（触控 ≥ 44），窗口四周再留 6dp 给抗锯齿边和投影，贴边时离屏幕边 4dp。 */
            const val BALL_DP = 44
            const val BALL_ROOM_DP = 6
            const val BALL_MARGIN_DP = 4
            /** 卡片窗口四周留给阴影的边。 */
            const val CARD_ROOM_DP = 14
            const val DEFAULT_LANDSCAPE_DP = 320
            /** Smallest picture: about the size of the ball plus a little, so it can be shrunk almost away. */
            const val MIN_PREVIEW_DP = 64
            const val HEADER_DP = 44
            /** Corner handle touch area (44 dp). */
            const val HANDLE_DP = 44
            /** Fallback height of the controls before they were measured. */
            const val CONTROLS_DP = 120
            const val SCREEN_MARGIN_DP = 8
            /** 有虚拟屏时卡片最窄（标题、控制行、输入行放得下）。 */
            const val MIN_CARD_DP = 288
            const val CHAT_CARD_MAX_DP = 380
            const val CHAT_MIN_DP = 160
            const val CHAT_MAX_DP = 360
            const val PASTE_SETTLE_MS = 300L
        }
    }
}

/**
 * Text that goes with "此刻的屏幕" (CU5): the app, the compressed screen, and the rules for the model
 * (CU6, light version): read-only questions are answered directly; writing, sending or paying is asked first.
 */
object UserScreenText {
    fun build(s: ScreenSnapshot): String = buildString {
        append("【此刻的屏幕】App：").append(s.packageName ?: "未知").append('\n')
        if (s.secure) append("（这一页禁止截屏，只记下了 App 名）\n")
        else append(ScreenCompressor.render(s, 60)).append('\n')
        append("（我双击胶囊发来的当前屏幕。只读/查询类直接回答；要写入、发出或付款，先问我。）")
    }
}
