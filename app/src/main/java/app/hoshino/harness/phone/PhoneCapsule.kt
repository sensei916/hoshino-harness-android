// Portions derived from Mika (https://github.com/wangzan101/mika), Copyright 2026 wangzan101, Apache-2.0. Modified by Hoshino Harness contributors.
package app.hoshino.harness.phone

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.view.Gravity
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import app.hoshino.harness.core.Hoshino
import app.hoshino.harness.appearance.AppearancePreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import app.hoshino.harness.phone.PhoneCapsule.Approval
import app.hoshino.harness.phone.PhoneCapsule.RenderKey
import app.hoshino.harness.phone.PhoneCapsule.Question
import app.hoshino.harness.phone.CapsuleMetrics.BALL_DP
import app.hoshino.harness.phone.CapsuleMetrics.BALL_ROOM_DP
import app.hoshino.harness.phone.CapsuleMetrics.BALL_MARGIN_DP
import app.hoshino.harness.phone.CapsuleMetrics.CARD_ROOM_DP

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
    /** m2.27：当前悬浮层状态（诊断 / self_inspect 用）。 */
    @Volatile var state: OverlayState? = null
        internal set

    /**
     * m2.9.4: in-app virtual screen surfaces (page / chat mini window) currently shown. While any is shown the floating
     * ball and its panel stay hidden, so the in-app screen never pops up the overlay on top of itself; a takeover made
     * in the app is not ended by that hiding.
     */
    private val _inApp = MutableStateFlow(0)
    val inApp: StateFlow<Int> = _inApp.asStateFlow()
    fun inAppShown() { _inApp.value = _inApp.value + 1; host?.foreground(null) }
    fun inAppHidden() { _inApp.value = (_inApp.value - 1).coerceAtLeast(0); host?.foreground(null) }

    internal data class Approval(val sessionId: String, val id: String, val title: String, val command: String, val oneShot: Boolean)
    internal data class RenderKey(val state: PhoneTaskState, val count: Int, val takeover: PhoneTakeover.Pending?, val approvalId: String?, val questionId: String?, val manual: Boolean)
    internal data class Question(val sessionId: String, val id: String, val text: String, val options: List<String>)

    @SuppressLint("ClickableViewAccessibility", "SetTextI18n")
    internal class Host(val service: PhoneAccessibilityService) {
        val ctx: Context = service
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        val wm = service.getSystemService(WindowManager::class.java)
        val prefs = ctx.getSharedPreferences("phone_capsule", Context.MODE_PRIVATE)
        val appearancePrefs = ctx.getSharedPreferences(AppearancePreferences.STORE, Context.MODE_PRIVATE)
        val glass = CapsuleGlass() // Nested buttons, input and overlay content remain ordinary View controls.
        val floatingGlass = buildFloatingGlass()
        val controller = PhoneController.of(ctx)
        val approvals = MutableStateFlow<List<Approval>>(emptyList())
        val questions = MutableStateFlow<List<Question>>(emptyList())
        val foreground = MutableStateFlow<String?>(null)
        /** m2.10: the same screen/keyguard state the task gate uses (re-reads after USER_PRESENT until the keyguard is gone). */
        val device = controller.device
        val model = BallPanelModel()
        var fadeJob: Job? = null
        var hideJob: Job? = null
        var tickJob: Job? = null
        var frameJob: Job? = null
        val visibility = CapsuleVisibility()
        /** m2.11: 智能 / 常驻 / 关闭 ([BallPolicy]). */
        val ballMode = PhoneBallMode.of(ctx)
        var lastPhoneAt: Long? = null
        var finishedAt: Long? = null
        var taskOn = false
        var snoozed = false
        var doneShown = false
        var lastNeedsYou = false
        /** m2.12: step counter value when the current task began ([BallFace.stepsOfTask]); tuck (吸边半隐藏) state. */
        var stepBase = 0
        val tuckSetting = PhoneBallTuck.of(ctx)
        var tucked = false
        var touching = false
        var tuckAnim: android.animation.ValueAnimator? = null
        val touchSlop = ViewConfiguration.get(ctx).scaledTouchSlop
        val dp = ctx.resources.displayMetrics.density
        val st: CapsuleStyle = buildSt()
        /** m2.25 一条减速曲线 + 一条加速曲线（[OverlayMotion]），悬浮层所有动画只用这两条。 */
        val decel = OverlayMotion.DECELERATE.let { android.view.animation.PathInterpolator(it[0], it[1], it[2], it[3]) }
        val accel = OverlayMotion.ACCELERATE.let { android.view.animation.PathInterpolator(it[0], it[1], it[2], it[3]) }
        // ---------- ball ----------
        // m2.25：悬浮球 = 自绘的圆（BallView），窗口 = 圆 + 四周空边，贴边/半隐藏只换窗口位置不换尺寸（见 BallView 注释的根因）。
        val ui = CapsuleWidgets(ctx, st, glass)
        val ballD = px(BALL_DP)
        val ballRoom = px(BALL_ROOM_DP)
        val ballMargin = px(BALL_MARGIN_DP)
        val ballWin = BallGeometry.windowSize(ballD, ballRoom)
        val dot = BallView(ctx, ballD, ballRoom, st.ball, floatingGlass).apply { contentDescription = "Hoshino 悬浮球" }
        val dotParams = buildDotParams()
        var faceAnim: android.animation.ValueAnimator? = null
        /** 卡片开着时球藏起来（卡片就是从它那里长出来的）；收起动画播完再淡回。 */
        var ballHidden = false
        // ---------- panel ----------
        val pad = px(CapsuleStyle.CARD_PAD_DP)
        val cardRoom = px(CARD_ROOM_DP)
        val screenCorner = px(CapsuleStyle.SCREEN_CORNER_DP).toFloat()
        val title = buildTitle()
        val elapsed = ui.caption(color = st.ink3).apply { fontFeatureSettings = "tnum"; setPadding(px(8), 0, 0, 0) }
        /** m2.19: Mika-style mini chat card. */
        val chatLog = MiniChatLog()
        @Volatile var capsuleSid: String? = null
        var showingMcp = false
        val mcpPane = McpLiveCanvasView(ctx, scope, ::focusable).apply { visibility = View.GONE }
        val mcpButton = buildMcpButton()
        val newChatButton = ui.pill("新对话", CapsuleWidgets.Kind.Link) { newChat() }.apply { setPadding(px(10), 0, px(6), 0) }
        val chatList = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(0, px(4), 0, px(8)) }
        val chatEmpty = TextView(ctx).apply { text = "在下面说一句，Hoshino 帮你在手机上办"; setTextColor(st.ink3); textSize = 14f; gravity = Gravity.CENTER; setPadding(0, px(32), 0, px(32)) }
        val chatScroll = buildChatScroll()
        // m2.26：输入框左边是「添加图片或文件」（Mika 参考图同位置），不是最小化；收起在标题栏 ✕、下滑标题栏、点卡片外、「更多」里。
        val attachButton = ui.iconButton("添加图片或文件", Glyph.Attach, filled = true) { toggleAttachMenu() }
        val attachMenu = buildAttachMenu()
        /** 待发附件：缩略图 / 文件名 chip，可删，发出成功才清掉。 */
        val pendingFiles = CapsuleAttachments()
        /** m2.27：悬浮层唯一状态机（Ball / Expanding / Card / Picking / Collapsing / Hidden），所有转移经它校验并记日志。 */
        val overlay = OverlayState().also { PhoneCapsule.state = it }
        val chipList = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val chipsRow = buildChipsRow()
        val sendButton = buildSendButton()
        val backToApp = buildBackToApp()
        val minimizeButton = ui.iconButton("收起为悬浮球（也可下滑标题栏、点卡片外）", Glyph.Close, filled = false) { collapse() }
        val logo = buildLogo()
        val header = buildHeader()
        val liveView = TextureView(ctx).apply { isOpaque = true }
        /** Bitmap fallback drawn through the same [PreviewTransform] as the touch mapping (ScaleType.MATRIX). */
        val fallbackView = ImageView(ctx).apply { scaleType = ImageView.ScaleType.MATRIX; visibility = View.GONE }
        val placeholder = TextView(ctx).apply { text = "虚拟屏还没打开"; setTextColor(0x99FFFFFF.toInt()); textSize = 13f; gravity = Gravity.CENTER }
        /** 接管时的一圈橙框：与画面同一圆角的连续描边（[RingView]）。 */
        val frameOverlay = RingView(ctx, screenCorner, st.warn).apply { visibility = View.GONE }
        val previewBox = buildPreviewBox()
        /** m2.26：画面按源宽高比放进中间区（卡片怎么缩放，画面都自适应）。 */
        val previewArea = AspectBox(ctx).apply { addView(previewBox) }
        /** 状态行：当前一步 + 计时，一行。 */
        val current = ui.caption(color = st.ink2)
        val steps = ui.caption(color = st.ink3).apply { textSize = 12f; maxLines = 4; setLineSpacing(px(2).toFloat(), 1f) }
        val reason = ui.caption(color = st.warn).apply { maxLines = 2 }
        val statusRow = buildStatusRow()
        // Clickable so taps on their text are not taken as taps on the panel border.
        val actions = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; isClickable = true }
        val input = editText("想让 Hoshino 做什么？").apply { imeOptions = EditorInfo.IME_ACTION_SEND; maxLines = 1; isSingleLine = true }
        val steerRow = buildSteerRow()
        val takeInput = editText("输入到虚拟屏的文字").apply { imeOptions = EditorInfo.IME_ACTION_DONE; maxLines = 1; isSingleLine = true }
        val takeoverHint = ui.caption("AI 已暂停 · 直接在画面上点按、长按、滑动", st.ink2).apply { maxLines = 2; setPadding(px(4), 0, 0, 0) }
        val takeoverBar = buildTakeoverBar()
        val takeButton = ui.pill("接管", CapsuleWidgets.Kind.Primary) { toggleTakeover() }
        val stopButton = ui.pill("停止", CapsuleWidgets.Kind.Danger) { stopTask() }
        val orientationButtons = OrientationMode.entries.associateWith { m -> ui.pill(m.label) { controller.setOrientationMode(m) }.apply { setPadding(px(6), 0, px(6), 0) } }
        val screenSettings = buildScreenSettings()
        val moreBox = buildMoreBox()
        /** m2.26：「更多」放进可封顶的滚动区：卡片顶到最高时它被压矮、自己滚动，输入行和画面都不被挤掉。 */
        val moreScroll = CappedScroll(ctx).apply { visibility = View.GONE; minCap = px(96); addView(moreBox, ViewGroup.LayoutParams(-1, -2)) }
        val moreButton = ui.iconButton("更多", Glyph.More, filled = true) { toggleMore() }
        val controlRow = buildControlRow()
        val controls = buildControls()
        val middle = buildMiddle()
        val card = buildCard()
        val cardCorner = px(st.cornerDp).toFloat()
        /** 四角把手（只在拖角 / 捏合时显出来）。 */
        val grips = CornerGrips(ctx, cardCorner, st.accent)
        val shell = buildShell()
        val cardFrame = buildCardFrame()
        // ---------- m2.26 卡片几何（屏幕坐标） ----------
        /** 卡片左上角（屏幕坐标），用户拖动 / 缩放得到；[imeLift] 是打字时临时上移的量（不保存）。 */
        var cardX = 0f
        var cardY = 0f
        var cardW = 0
        var cardH = 0
        var imeLift = 0f
        /** 舞台窗口左上角的屏幕坐标（铺满时 0,0；Android 10–13 静止时 = 卡片 − 空边）。 */
        var originX = 0
        var originY = 0
        var stageFull = true
        val alwaysFull = Build.VERSION.SDK_INT >= 34
        /** 手势 / 形变正在进行：Android 10–13 期间窗口保持铺满。 */
        var gestureOn = false
        val edge = px(CapsuleSize.EDGE_DP).toFloat()
        var renderedLines = 0
        val cardParams = buildCardParams()
        var dotAdded = false
        var cardAdded = false
        var controlsShown = false
        val autoTakeover = AutoTakeoverModel()
        var autoJob: Job? = null
        val doubleTapTimeout = ViewConfiguration.getDoubleTapTimeout().toLong()
        val longPressTimeout = ViewConfiguration.getLongPressTimeout().toLong()
        /** m2.10：长按悬浮球说话（拖到改一改 / 取消），松开发给此刻对着的那件事。 */
        val capsuleVoice = CapsuleVoice(ctx, wm, scope, onSend = { deliver(it, voice = true) }, onEdit = { editSpoken(it) }, toast = { toast(it) }, glass = glass)
        val appearanceListener = buildAppearanceListener()
        /** Which display the preview is bound to, and whether through Bitmaps (fallback) or the zero-copy relay. */
        var bound: AgentDisplay? = null
        var boundShape: Pair<Int, Int>? = null
        var usingFallback = false
        var liveSurface: Surface? = null
        var lastFrames = 0L
        var lastFramesAt = 0L
        var lastRate = 0L
        var lastBitmap: Bitmap? = null
        /** (want, hideImmediately). Screen off / locked hide at once; everything else goes through the debounce. */
        var policyRecheck: Long? = null
        var lastTakeoverHint = 0L
        val strokeX = ArrayList<Int>()
        val strokeY = ArrayList<Int>()
        val strokeT = ArrayList<Long>()
        var strokeDown = 0L
        var strokeDisplay = 0
        var strokeGeneration = 0L
        var strokeMoved = 0f
        var strokeStartX = 0f
        var strokeStartY = 0f
        var stroking = false
        var pinching = false
        var touchCounted = false
        // ---------- expand / collapse: m2.26 灵动岛式形变（[CapsuleMorph]） ----------
        var morphAnim: android.animation.ValueAnimator? = null
        /** 形变进度：0 = 球，1 = 卡片（弹簧过冲时略大于 1）。 */
        var morphP = 1f
        var morphVelocity = 0f
        var morphing = false
        var morphOpening = true
        /** 每次形变加一；超时兜底只处理自己那一次。 */
        var morphGen = 0
        val linear = android.view.animation.LinearInterpolator()
        /** 一帧形变：外形（位置、宽高、圆角、底色、球上的字）+ 内容透明度，全部由 p 算出；只改 RenderNode / 轮廓，不排版。 */
        /** m2.27：形变帧耗时自测（每次吐出 / 吸入结束写一行到 OverlayLog）。 */
        // 服务 Context 不能 getDisplay()（Android 11+ 抛 UnsupportedOperationException），走 DisplayManager 取默认屏刷新率。
        val morphFrames by lazy {
            val hz = runCatching { ctx.getSystemService(android.hardware.display.DisplayManager::class.java).getDisplay(android.view.Display.DEFAULT_DISPLAY).refreshRate }.getOrNull()?.takeIf { it >= 30f } ?: 60f
            FrameStats((1_000_000_000L / hz).toLong())
        }
        // ---------- m2.26 添加图片或文件 ----------
        /** 选择器开着时卡片隐藏且不可触摸（选择器在悬浮层下面），选完原样回来。 */
        var hiddenForPick = false
        var pickTick: Job? = null
        /** 输入框有焦点（键盘开着）：点卡片外不收起（点键盘也算外面）。 */
        var typing = false
        var liftAnim: android.animation.ValueAnimator? = null
        var liftVelocity = 0f
        var liftTarget = 0f
        var snapAnim: android.animation.ValueAnimator? = null

        fun notifyVisibility(shown: Boolean) { _visible.value = shown }

        // Bound view methods are also exercised by the Roborazzi preview harness.
        fun indicator(color: Int?) = updateIndicator(color)
        fun applyChatMode() = bindChatMode()
                fun layoutForPreview(mode: String, w: Int, h: Int) = updateLayoutForPreview(mode, w, h)
        fun decision(text: String, choices: List<Pair<String, () -> Unit>>) = updateDecision(text, choices)
        fun showTakeover(on: Boolean) = updateShowTakeover(on)
        fun applyMorph(p: Float) = bindMorph(p)
        fun attachMenuShown(on: Boolean) = updateAttachMenuShown(on)
                fun renderChips() = updateRenderChips()
    }
}
