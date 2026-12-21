// Portions derived from Mika (https://github.com/wangzan101/mika), Copyright 2026 wangzan101, Apache-2.0. Modified by Hoshino Harness contributors.
package app.hoshino.harness.phone

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.SurfaceTexture
import android.os.Build
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.view.GestureDetector
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewConfiguration
import android.view.VelocityTracker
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
import app.hoshino.harness.appearance.AppearancePreferences
import app.hoshino.harness.appearance.LiquidSurface
import app.hoshino.harness.appearance.allowsLiquidSurface
import app.hoshino.harness.appearance.nativeGlassMotion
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

    private data class Approval(val sessionId: String, val id: String, val title: String, val command: String, val oneShot: Boolean)
    private data class RenderKey(val state: PhoneTaskState, val count: Int, val takeover: PhoneTakeover.Pending?, val approvalId: String?, val questionId: String?, val manual: Boolean)
    private data class Question(val sessionId: String, val id: String, val text: String, val options: List<String>)

    @SuppressLint("ClickableViewAccessibility", "SetTextI18n")
    private class Host(private val service: PhoneAccessibilityService) {
        private val ctx: Context = service
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        private val wm = service.getSystemService(WindowManager::class.java)
        private val prefs = ctx.getSharedPreferences("phone_capsule", Context.MODE_PRIVATE)
        private val appearancePrefs = ctx.getSharedPreferences(AppearancePreferences.STORE, Context.MODE_PRIVATE)
        private fun drawsCapsuleGlass() = allowsLiquidSurface(AppearancePreferences.isGlass(appearancePrefs), LiquidSurface.FloatingCapsule)
        private val glass = CapsuleGlass() // Nested buttons, input and overlay content remain ordinary View controls.
        private val floatingGlass = CapsuleGlass(drawsCapsuleGlass()) {
            nativeGlassMotion(appearancePrefs) && android.animation.ValueAnimator.areAnimatorsEnabled()
        }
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
            val ui = appearancePrefs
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
        private val ui = CapsuleWidgets(ctx, st, glass)
        private val ballD = px(BALL_DP)
        private val ballRoom = px(BALL_ROOM_DP)
        private val ballMargin = px(BALL_MARGIN_DP)
        private val ballWin = BallGeometry.windowSize(ballD, ballRoom)
        private val dot = BallView(ctx, ballD, ballRoom, st.ball, floatingGlass).apply { contentDescription = "Hoshino 悬浮球" }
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
        private val elapsed = ui.caption(color = st.ink3).apply { fontFeatureSettings = "tnum"; setPadding(px(8), 0, 0, 0) }
        /** m2.19: Mika-style mini chat card. */
        private val chatLog = MiniChatLog()
        @Volatile private var capsuleSid: String? = null
        private fun currentSid(): String? = capsuleSid ?: controller.state.value.sessionId ?: Hoshino.client.preferredSessionId
        private var showingMcp = false
        private val mcpPane = McpLiveCanvasView(ctx, scope, ::focusable).apply { visibility = View.GONE }
        private val mcpButton = ui.pill("MCP", CapsuleWidgets.Kind.Link) {
            showingMcp = !showingMcp
            applyChatMode()
            bindPreview()
        }.apply { visibility = View.GONE }
        private val newChatButton = ui.pill("新对话", CapsuleWidgets.Kind.Link) { newChat() }.apply { setPadding(px(10), 0, px(6), 0) }
        private val chatList = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(0, px(4), 0, px(8)) }
        private val chatEmpty = TextView(ctx).apply { text = "在下面说一句，Hoshino 帮你在手机上办"; setTextColor(st.ink3); textSize = 14f; gravity = Gravity.CENTER; setPadding(0, px(32), 0, px(32)) }
        private val chatScroll = android.widget.ScrollView(ctx).apply {
            isClickable = true; isVerticalScrollBarEnabled = false; overScrollMode = View.OVER_SCROLL_NEVER
            // 顶部淡出而不是硬切（m2.23 第一行被滚动区上沿切掉半行）。
            isVerticalFadingEdgeEnabled = true; setFadingEdgeLength(px(20))
            addView(chatList, ViewGroup.LayoutParams(-1, -2))
        }
        // m2.26：输入框左边是「添加图片或文件」（Mika 参考图同位置），不是最小化；收起在标题栏 ✕、下滑标题栏、点卡片外、「更多」里。
        private val attachButton = ui.iconButton("添加图片或文件", Glyph.Attach, filled = true) { toggleAttachMenu() }
        /** 点 ＋ 后在输入行上方出现的一行：照片 / 文件 / 此刻屏幕（m2.19 的「发此刻屏幕」收进这里）。 */
        private val attachMenu = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; visibility = View.GONE; isClickable = true
            addView(ui.pill("照片") { pick(CapsuleAttachInbox.Source.Photo) }, LinearLayout.LayoutParams(0, px(CapsuleStyle.BUTTON_DP), 1f))
            addView(ui.pill("文件") { pick(CapsuleAttachInbox.Source.File) }, LinearLayout.LayoutParams(0, px(CapsuleStyle.BUTTON_DP), 1f).apply { leftMargin = px(CapsuleStyle.GAP_DP) })
            addView(ui.pill("此刻屏幕") { attachMenuShown(false); sendScreen() }, LinearLayout.LayoutParams(0, px(CapsuleStyle.BUTTON_DP), 1f).apply { leftMargin = px(CapsuleStyle.GAP_DP) })
        }
        /** 待发附件：缩略图 / 文件名 chip，可删，发出成功才清掉。 */
        private val pendingFiles = CapsuleAttachments()
        /** m2.27：悬浮层唯一状态机（Ball / Expanding / Card / Picking / Collapsing / Hidden），所有转移经它校验并记日志。 */
        private val overlay = OverlayState().also { PhoneCapsule.state = it }
        private val chipList = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        private val chipsRow = android.widget.HorizontalScrollView(ctx).apply {
            isHorizontalScrollBarEnabled = false; overScrollMode = View.OVER_SCROLL_NEVER; visibility = View.GONE; isClickable = true
            isHorizontalFadingEdgeEnabled = true; setFadingEdgeLength(px(16))
            addView(chipList, ViewGroup.LayoutParams(-2, -1))
        }
        /** 有字或有附件时才出现的发送键（只有键盘发送键时，光有附件没法发）。 */
        private val sendButton = GlyphView(ctx, Glyph.Send, st.onAccent, st.accent, glass).apply {
            contentDescription = "发送"; isClickable = true; isFocusable = true; visibility = View.GONE
            setOnClickListener { submit() }
        }
        private val backToApp = ui.pill("回到 Hoshino", CapsuleWidgets.Kind.Link) {
            ctx.packageManager.getLaunchIntentForPackage(ctx.packageName)?.let { i -> i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK); runCatching { ctx.startActivity(i) } }
            collapse()
        }
        private val minimizeButton = ui.iconButton("收起为悬浮球（也可下滑标题栏、点卡片外）", Glyph.Close, filled = false) { collapse() }
        private val logo = FrameLayout(ctx).apply {
            background = glass.background(if (st.dark) 0xFF2C2C2E.toInt() else 0xFF1D1D1F.toInt(), corner = 0f, oval = true)
            addView(ImageView(ctx).apply { setImageResource(app.hoshino.harness.R.drawable.ic_hoshino_mark_mono); imageTintList = android.content.res.ColorStateList.valueOf(Color.WHITE) },
                FrameLayout.LayoutParams(px(16), px(16), Gravity.CENTER))
        }
        /** Title bar: drag = move, single tap = 更多, double tap = minimize (m2.9.2, [TapClassifier]). */
        private val header = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            minimumHeight = px(HEADER_DP)
            // Mika 式：圆形 logo + 单行标题 + 蓝字「新对话」（只在对话模式）+ ✕。全部 44dp 触控高。
            addView(logo, LinearLayout.LayoutParams(px(28), px(28)).apply { rightMargin = px(10); leftMargin = px(2) })
            addView(title, LinearLayout.LayoutParams(0, -2, 1f)); addView(mcpButton, LinearLayout.LayoutParams(-2, px(HEADER_DP)))
            addView(newChatButton, LinearLayout.LayoutParams(-2, px(HEADER_DP)))
            addView(minimizeButton, LinearLayout.LayoutParams(px(HEADER_DP), px(HEADER_DP)).apply { rightMargin = -px(8) })
            contentDescription = "拖动移动面板；单击展开更多；双击收回悬浮球"
        }
        private val liveView = TextureView(ctx).apply { isOpaque = true }
        /** Bitmap fallback drawn through the same [PreviewTransform] as the touch mapping (ScaleType.MATRIX). */
        private val fallbackView = ImageView(ctx).apply { scaleType = ImageView.ScaleType.MATRIX; visibility = View.GONE }
        private val placeholder = TextView(ctx).apply { text = "虚拟屏还没打开"; setTextColor(0x99FFFFFF.toInt()); textSize = 13f; gravity = Gravity.CENTER }
        /** 接管时的一圈橙框：与画面同一圆角的连续描边（[RingView]）。 */
        private val frameOverlay = RingView(ctx, screenCorner, st.warn).apply { visibility = View.GONE }
        private val previewBox = object : FrameLayout(ctx) {
            // m2.25：圆角只靠 outline 裁剪一次（硬件加速下抗锯齿）；m2.23 在 dispatchDraw 里又 clipPath 一次，
            // 硬件画布上 clipPath 与 outline 的边缘采样不同，两层叠出锯齿 / 毛边。现在只有软件画布（截图、无硬件加速）才补裁一次。
            private val clip = android.graphics.Path()
            override fun dispatchDraw(canvas: android.graphics.Canvas) {
                if (canvas.isHardwareAccelerated) { super.dispatchDraw(canvas); drawGuide(canvas); return }
                clip.reset(); clip.addRoundRect(0f, 0f, width.toFloat(), height.toFloat(), screenCorner, screenCorner, android.graphics.Path.Direction.CW)
                val save = canvas.save(); canvas.clipPath(clip); super.dispatchDraw(canvas); drawGuide(canvas); canvas.restoreToCount(save)
            }
            private val track = CursorTrack()
            private fun drawGuide(canvas: android.graphics.Canvas) {
                val d = controller.display.value ?: return
                val mark = controller.guide.value ?: return
                if (mark.draw(canvas,d,PreviewTransform(d.width,d.height,width,height),resources.displayMetrics.density,track)) {
                    postInvalidateOnAnimation()
                }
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
        }
        /** m2.26：画面按源宽高比放进中间区（卡片怎么缩放，画面都自适应）。 */
        private val previewArea = AspectBox(ctx).apply { addView(previewBox) }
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
            addView(attachButton, LinearLayout.LayoutParams(px(CapsuleStyle.TOUCH_DP), px(CapsuleStyle.TOUCH_DP)).apply { rightMargin = px(CapsuleStyle.GAP_DP) })
            // 键盘发送键提交（与 Mika 一致）；有字或有附件时右侧多一个发送键。
            addView(input, LinearLayout.LayoutParams(0, px(CapsuleStyle.TOUCH_DP), 1f))
            addView(sendButton, LinearLayout.LayoutParams(px(CapsuleStyle.TOUCH_DP), px(CapsuleStyle.TOUCH_DP)).apply { leftMargin = px(CapsuleStyle.GAP_DP) })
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
        private val orientationButtons = OrientationMode.entries.associateWith { m -> ui.pill(m.label) { controller.setOrientationMode(m) }.apply { setPadding(px(6), 0, px(6), 0) } }
        private fun groupLabel(text: String) = ui.caption(text, st.ink3).apply { textSize = 12f; setPadding(px(4), px(12), 0, px(6)) }
        /** 只在有虚拟屏时才有意义的设置（方向、帧率、缩放复位、预览诊断）。 */
        private val screenSettings = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            addView(groupLabel("画面方向"))
            addView(ui.row(CapsuleStyle.GAP_DP, *orientationButtons.values.toTypedArray()))
            // m2.27：帧率 ± 与「零拷贝预览」诊断行删掉（开发者向，普通用户不需要；帧率仍可在 设置 → 虚拟屏 调）。
        }
        /** m2.18/m2.25「更多」：默认收起；主操作只有 停止 / 接管，其余全部在这里。 */
        private val moreBox = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            addView(screenSettings)
            addView(groupLabel("悬浮球"))
            // m2.27：「显示：智能」循环按钮删掉（与 设置 → 悬浮球 重复）；这里只留本次隐藏。
            addView(ui.row(CapsuleStyle.GAP_DP, ui.pill("本次任务隐藏") { snooze() }))
            addView(groupLabel("卡片"))
            // m2.26：所有模式都能拖四个角 / 双指缩放；这里一键回到当前模式的默认大小。收起同样走「吸进球里」。
            addView(ui.row(CapsuleStyle.GAP_DP, ui.pill("恢复默认大小") { resetSize() }, ui.pill("收起为悬浮球") { collapse() }))
            addView(steps, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(8) })
        }
        /** m2.26：「更多」放进可封顶的滚动区：卡片顶到最高时它被压矮、自己滚动，输入行和画面都不被挤掉。 */
        private val moreScroll = CappedScroll(ctx).apply { visibility = View.GONE; minCap = px(96); addView(moreBox, ViewGroup.LayoutParams(-1, -2)) }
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
            addView(moreScroll, LinearLayout.LayoutParams(-1, -2))
        }
        /** 中间区：对话 / 画面二选一，吃掉卡片里剩下的所有高度（卡片缩放时只有它变）。 */
        private val middle = FrameLayout(ctx).apply {
            addView(chatScroll, FrameLayout.LayoutParams(-1, -1))
            addView(previewArea, FrameLayout.LayoutParams(-1, -1).apply { topMargin = px(2) })
            addView(mcpPane, FrameLayout.LayoutParams(-1, -1))
        }
        /** m2.26：卡片内容列（无底色，外形由 [shell] 画）；高度 = 用户缩放出的高度，放不下时自己长高（[CardColumn]）。 */
        private val card = CardColumn(ctx).apply {
            setPadding(pad, px(4), pad, px(4))
            addView(header)
            addView(middle, LinearLayout.LayoutParams(-1, 0, 1f))
            addView(actions, LinearLayout.LayoutParams(-1, -2))
            addView(controls, LinearLayout.LayoutParams(-1, -2))
            addView(takeoverBar, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(8) })
            addView(attachMenu, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(8) })
            addView(chipsRow, LinearLayout.LayoutParams(-1, px(CHIP_DP)).apply { topMargin = px(8) })
            addView(steerRow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(8) })
            addView(backToApp, LinearLayout.LayoutParams(-1, px(CapsuleStyle.TOUCH_DP)))
            body = middle
            squeeze = moreScroll
        }
        private val cardCorner = px(st.cornerDp).toFloat()
        /** 四角把手（只在拖角 / 捏合时显出来）。 */
        private val grips = CornerGrips(ctx, cardCorner, st.accent)
        /** 外形：球 ⇄ 卡片的形变、裁剪、阴影都在这一个轮廓上（[CapsuleShell]）。 */
        private val shell = CapsuleShell(ctx, st, floatingGlass).apply {
            addView(card, FrameLayout.LayoutParams(-1, -1, Gravity.TOP or Gravity.START))
            addView(grips, FrameLayout.LayoutParams(-1, -1, Gravity.TOP or Gravity.START))
        }
        /**
         * 窗口根（「舞台」）。m2.26：Android 14+ 舞台一直铺满屏幕，只有卡片那块可触摸（setTouchableRegion），
         * 形变 / 拖动 / 缩放都只在窗口里改图层和布局，整个生命周期不改窗口几何；Android 10–13 平时窗口 = 卡片 + 四周空边，
         * 只在形变和拖动 / 缩放手势期间铺满，松手后一次 updateViewLayout 落到最终位置。
         */
        private val cardFrame = CapsuleStageRoot(ctx).apply {
            addView(shell, FrameLayout.LayoutParams(-1, -1))
        }

        // ---------- m2.26 卡片几何（屏幕坐标） ----------
        /** 卡片左上角（屏幕坐标），用户拖动 / 缩放得到；[imeLift] 是打字时临时上移的量（不保存）。 */
        private var cardX = 0f
        private var cardY = 0f
        private var cardW = 0
        private var cardH = 0
        private var imeLift = 0f
        /** 舞台窗口左上角的屏幕坐标（铺满时 0,0；Android 10–13 静止时 = 卡片 − 空边）。 */
        private var originX = 0
        private var originY = 0
        private var stageFull = true
        private val alwaysFull = Build.VERSION.SDK_INT >= 34
        /** 手势 / 形变正在进行：Android 10–13 期间窗口保持铺满。 */
        private var gestureOn = false
        private val edge = px(CapsuleSize.EDGE_DP).toFloat()

        private fun sizeMode(): CapsuleSize.Mode = when {
            controller.manual.active.value != null && controller.display.value != null -> CapsuleSize.Mode.Takeover
            controller.display.value != null -> CapsuleSize.Mode.Screen
            else -> CapsuleSize.Mode.Chat
        }
        private fun landscape(): Boolean = currentOrientation() == DisplayOrientation.Landscape
        private fun sizeLimits(mode: CapsuleSize.Mode = sizeMode()) = ctx.resources.displayMetrics.let { CapsuleSize.limits(it.widthPixels, it.heightPixels, it.density, mode) }

        /** 当前模式记住的尺寸（没有就用默认），夹到当前屏幕的范围里。 */
        private fun savedSize(mode: CapsuleSize.Mode = sizeMode()): Pair<Int, Int> {
            val dm = ctx.resources.displayMetrics
            val saved = CapsuleSize.decode(prefs.getString(CapsuleSize.prefKey(mode, landscape()), null))
            return saved?.let { CapsuleSize.clampSize(it.first, it.second, sizeLimits(mode)) } ?: CapsuleSize.default(dm.widthPixels, dm.heightPixels, dm.density, mode, landscape())
        }

        /** 换模式（对话 ⇄ 虚拟屏 ⇄ 接管、横竖屏）时套用该模式的尺寸。 */
        private fun applyModeSize() {
            val (w, h) = savedSize()
            applySize(w, h)
        }

        private fun applySize(w: Int, h: Int) {
            cardW = w; cardH = h
            val mode = sizeMode()
            card.minBody = px(if (mode == CapsuleSize.Mode.Chat) CapsuleSize.MIN_BODY_CHAT_DP else CapsuleSize.MIN_BODY_SCREEN_DP)
            card.maxHeight = sizeLimits(mode).maxH
            card.sizeTo(w, h)
            grips.sizeTo(w, h)
            layoutCard()
        }

        /** 卡片实际外框（屏幕坐标）：高度以排版结果为准（内容多时会比 [cardH] 高）。 */
        private fun cardScreenBox(): Box {
            val h = if (card.height > 0 && !card.isLayoutRequested) card.height else cardH
            return Box.of(cardX, cardY - imeLift, cardW.toFloat(), h.toFloat())
        }

        /** 舞台坐标里的卡片外框。 */
        private fun cardLocalBox(): Box = cardScreenBox().offset(-originX.toFloat(), -originY.toFloat())

        /** 摆卡片：只改子视图位移（RenderNode 属性），静止时外形 = 卡片外框。 */
        private fun layoutCard() {
            val b = cardLocalBox()
            card.translationX = b.l; card.translationY = b.t
            grips.translationX = b.l; grips.translationY = b.t
            if (!morphing) shell.setShape(b, cardCorner)
            updateTouchRegion()
        }

        /** 排版后高度变了（「更多」「请你决定」出现、自动长高）：重新夹到屏幕里，更新外形和可触摸区。 */
        private fun onCardLaidOut() {
            if (!cardAdded && !cardFrame.isAttachedToWindow) { layoutCard(); return }
            val b = cardScreenBox()
            val dm = ctx.resources.displayMetrics
            val (x, y) = CapsuleSize.clampPosition(cardX, b.t, b.w, b.h, dm.widthPixels, dm.heightPixels, edge)
            cardX = x; cardY = y + imeLift
            if (!stageFull && !gestureOn) fitWindow() else layoutCard()
        }

        /** Android 14+：只有卡片（含四角把手的外侧一圈）可触摸，其余透明区的触摸直接落到下面的 App。 */
        private fun updateTouchRegion() {
            if (Build.VERSION.SDK_INT < 34 || !cardFrame.isAttachedToWindow) return
            val sc = cardFrame.rootSurfaceControl ?: return
            if (!cardAdded || hiddenForPick) { sc.setTouchableRegion(android.graphics.Region()); return }
            val o = px(CapsuleStageRoot.CORNER_OUT_DP.toInt())
            val b = if (morphing) cardLocalBox() else shell.shape
            sc.setTouchableRegion(android.graphics.Region(b.l.toInt() - o, b.t.toInt() - o, b.r.toInt() + o, b.b.toInt() + o))
        }

        /** 窗口铺满（形变、拖动、缩放期间；Android 14+ 一直如此）。 */
        private fun stageFullOn() {
            gestureOn = true
            if (stageFull) return
            stageFull = true
            cardParams.x = 0; cardParams.y = 0; cardParams.width = ViewGroup.LayoutParams.MATCH_PARENT; cardParams.height = ViewGroup.LayoutParams.MATCH_PARENT
            originX = 0; originY = 0
            layoutCard()
            if (cardFrame.isAttachedToWindow) runCatching { wm.updateViewLayout(cardFrame, cardParams) }
        }

        /** 手势 / 形变结束：Android 10–13 一次 updateViewLayout 收回到卡片 + 空边；14+ 只更新可触摸区。 */
        private fun stageSettle() {
            gestureOn = false
            if (alwaysFull) { layoutCard(); return }
            fitWindow()
        }

        private fun fitWindow() {
            if (alwaysFull) { layoutCard(); return }
            val b = cardScreenBox()
            val room = cardRoom + px(CapsuleStageRoot.CORNER_OUT_DP.toInt())
            val x = b.l.toInt() - room; val y = b.t.toInt() - room
            val w = b.w.toInt() + 2 * room; val h = b.h.toInt() + 2 * room
            stageFull = false
            originX = x; originY = y
            val changed = cardParams.x != x || cardParams.y != y || cardParams.width != w || cardParams.height != h
            cardParams.x = x; cardParams.y = y; cardParams.width = w; cardParams.height = h
            layoutCard()
            if (changed && cardFrame.isAttachedToWindow) runCatching { wm.updateViewLayout(cardFrame, cardParams) }
        }

        /** m2.19: with a virtual screen running the middle shows its picture; otherwise the conversation. Input stays at the bottom. */
        private fun mcpSource() = app.hoshino.harness.core.McpPreview.run { pinned.value ?: liveSource.value }

        private fun applyChatMode() {
            val vd = controller.display.value != null
            val source = mcpSource()
            if (source == null) showingMcp = false
            mcpButton.visibility = if (source == null) View.GONE else View.VISIBLE
            mcpButton.text = if (showingMcp) "返回" else "MCP"
            previewArea.visibility = if (vd && !showingMcp) View.VISIBLE else View.GONE
            chatScroll.visibility = if (vd || showingMcp) View.GONE else View.VISIBLE
            newChatButton.visibility = if (vd) View.GONE else View.VISIBLE
            applyControls()
            if (!vd && !showingMcp) renderChat()
            applyModeSize()
        }

        /** 控制行：有虚拟屏或任务在跑时才出现；「接管」和画面设置只在有虚拟屏时出现。 */
        private fun applyControls() {
            val vd = controller.display.value != null && !showingMcp
            val active = vd || controller.state.value.status != PhoneTaskState.Status.Idle || turnRunning()
            controls.visibility = if (active) View.VISIBLE else View.GONE
            takeButton.visibility = if (vd) View.VISIBLE else View.GONE
            screenSettings.visibility = if (vd) View.VISIBLE else View.GONE
            statusRow.visibility = if (vd || current.text.isNotEmpty()) View.VISIBLE else View.GONE
        }

        /** 截图测试用：不开窗口，按给定模式和尺寸把卡片摆在舞台中间（静止形状）。 */
        @Suppress("unused")
        private fun layoutForPreview(mode: String, w: Int, h: Int) {
            val dm = ctx.resources.displayMetrics
            originX = 0; originY = 0; stageFull = true
            card.minBody = px(if (mode == "chat") CapsuleSize.MIN_BODY_CHAT_DP else CapsuleSize.MIN_BODY_SCREEN_DP)
            card.maxHeight = dm.heightPixels - 2 * edge.toInt()
            cardW = w; cardH = h
            card.sizeTo(w, h); grips.sizeTo(w, h)
            cardX = (dm.widthPixels - w) / 2f; cardY = (dm.heightPixels - (if (card.height > 0) card.height else h)) / 2f
            card.alpha = 1f
            layoutCard()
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
                    setTextColor(st.ink)
                    setPadding(px(if (l.user || st.answer != 0) 14 else 2), px(9), px(14), px(9))
                    background = GradientDrawable().apply { cornerRadii = st.bubbleRadii(l.user, dp); setColor(if (l.user) st.userBubble else st.answer) }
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
        private val cardParams = overlayParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT).apply {
            gravity = Gravity.TOP or Gravity.START
            // 点卡片外（可触摸区以外）会收到 ACTION_OUTSIDE → 收起；NOT_TOUCH_MODAL：可聚焦打字时外面的触摸也不被拦下。
            flags = flags or WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED or WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
        }
        private var dotAdded = false
        private var cardAdded = false
        private var controlsShown = false
        private val autoTakeover = AutoTakeoverModel()
        private var autoJob: Job? = null
        private val doubleTapTimeout = ViewConfiguration.getDoubleTapTimeout().toLong()
        private val longPressTimeout = ViewConfiguration.getLongPressTimeout().toLong()
        /** m2.10：长按悬浮球说话（拖到改一改 / 取消），松开发给此刻对着的那件事。 */
        private val capsuleVoice = CapsuleVoice(ctx, wm, scope, onSend = { deliver(it, voice = true) }, onEdit = { editSpoken(it) }, toast = { toast(it) }, glass = glass)
        private val appearanceListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
            val selected = drawsCapsuleGlass()
            floatingGlass.enabled = selected
            dot.invalidate()
            shell.invalidate()
        }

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
            appearancePrefs.registerOnSharedPreferenceChangeListener(appearanceListener)
            installDrag()
            installPanelDrag()
            installPreviewTouch()
            scope.launch { controller.guide.collect { previewBox.invalidate() } }
            installStage()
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
            // 键盘收起后再按返回：放开焦点（卡片回原位，点外部又能收起）。
            for (field in listOf(input, takeInput)) field.setOnKeyListener { _, code, e -> if (code == KeyEvent.KEYCODE_BACK && e.action == KeyEvent.ACTION_UP && typing) { focusable(false); true } else false }
            input.addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
                override fun afterTextChanged(s: android.text.Editable?) = updateSendButton()
            })
            card.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob -> if (r - l != or - ol || b - t != ob - ot) onCardLaidOut() }
            cardFrame.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
                // Android 14+ 舞台不动：以它真实的屏幕位置（系统可能偏移悬浮窗）为准换算卡片坐标。10–13 以自己设的窗口位置为准。
                val loc = IntArray(2); v.getLocationOnScreen(loc)
                if (alwaysFull && cardFrame.isAttachedToWindow && (loc[0] != originX || loc[1] != originY) && !morphing) { originX = loc[0]; originY = loc[1]; layoutCard() }
            }
            // m2.27：选附件的挂起状态由 CapsulePickFlow 驱动；结果是持久化的 StateFlow（进程被杀重建后也能取回）。
            CapsuleAttachInbox.load(ctx)
            scope.launch { CapsuleAttachInbox.changes.collect { applyPickState() } }
            scope.launch { CapsuleAttachInbox.pending.collect { r -> if (r != null) CapsuleAttachInbox.consume(ctx)?.let { attachResult(it) } } }
            takeInput.setOnEditorActionListener { _, id, _ -> if (id == EditorInfo.IME_ACTION_DONE) { sendTakeoverText(); true } else false }
            if (android.os.Build.VERSION.SDK_INT >= 30) cardFrame.setOnApplyWindowInsetsListener { _, insets ->
                val ime = insets.getInsets(android.view.WindowInsets.Type.ime()).bottom
                if (typing && ime > 0) slideForIme(imeTarget(ime))
                insets
            }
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
                    refreshVisibility()
                }
            }
            scope.launch { controller.orientationMode.collect { m -> orientationButtons.forEach { (k, b) -> b.setTextColor(if (k == m) st.accent else st.ink2); b.typeface = android.graphics.Typeface.create("sans-serif-medium", if (k == m) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL) } } }
            scope.launch { runCatching { Hoshino.client.sessions.collect { refreshVisibility() } } }
            scope.launch { combine(app.hoshino.harness.core.McpPreview.pinned, app.hoshino.harness.core.McpPreview.liveSource) { pin, live -> pin ?: live }.distinctUntilChanged().collect {
                applyChatMode()
                bindPreview()
            } }
            // Collecting keeps DeviceState re-reading while "screen on but keyguard still up", so the ball comes back after unlock.
            scope.launch { device.locked.collect { refreshVisibility() } }
            scope.launch { PhoneConsent.of(ctx).state.collect { refreshVisibility() } }
            scope.launch { tuckSetting.on.collect { on -> if (!on) setTucked(false) else scheduleFade() } }
            scope.launch { ballMode.mode.collect { refreshVisibility() } }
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
            // m2.27：选附件挂起期间（含结果刚回来的宽限期）卡片一律保留，不看前台是谁（治本「点添加图片后悬浮球消失」）。
            if (CapsuleAttachInbox.holdsCard) return true to false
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
                if (d.shown && !dotAdded) { runCatching { wm.addView(dot, dotParams); dotAdded = true }; if (dotAdded) overlay.on(OverlayState.Event.Show); scheduleFade() }
                if (!d.shown) {
                    // 胶囊收起（进了 Hoshino、打开应用内虚拟屏、锁屏）：说到一半的话丢掉、麦克风放开，不和应用内的输入栏抢
                    capsuleVoice.abort()
                    // Screen off / locked: nobody can operate the picture any more, so hand back before hiding.
                    val own = ownApp()
                    if (!own && controller.manual.active.value != null) controller.endManualTakeover()
                    if (immediate && !own) model.screenOff()
                    closePanel()
                    if (dotAdded) { runCatching { wm.removeView(dot) }; dotAdded = false; overlay.on(OverlayState.Event.Hide) }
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
            model.taskActivity(s.status != PhoneTaskState.Status.Idle || turnRunning(), android.os.SystemClock.elapsedRealtime())
            title.text = when (s.status) {
                PhoneTaskState.Status.Working -> "正在操作 " + (s.app ?: "")
                PhoneTaskState.Status.NeedsUser -> "需要你处理"
                PhoneTaskState.Status.Approval -> "等你同意"
                PhoneTaskState.Status.WaitingForUser -> "等待你操作"
                PhoneTaskState.Status.TakenOver -> if (manual) "你在操作 · AI 已暂停" else "交给你了"
                PhoneTaskState.Status.WaitingUnlock -> "等待解锁"
                PhoneTaskState.Status.Idle -> if (count > 0) "共 $count 件事" else if (turnRunning()) "思考中 " + (s.app ?: "") else "Hoshino"
            } + if (count > 1) " · 共 $count 件" else ""
            val recent = s.stepsForDisplay(controller.debugSteps)
            current.text = recent.lastOrNull() ?: if (turnRunning()) "等待模型下一步" else if (controller.display.value != null) "空闲" else ""
            steps.text = recent.dropLast(1).reversed().joinToString("\n") { "· $it" }
            steps.visibility = if (recent.size > 1) View.VISIBLE else View.GONE
            reason.text = if (takeover != null) "" else s.reason.orEmpty()
            reason.visibility = if (reason.text.isNullOrBlank()) View.GONE else View.VISIBLE
            takeButton.text = when { takeover != null -> "处理好了，继续"; !manual -> "接管"; autoTakeover.mode == AutoTakeoverModel.Mode.Auto -> "保持接管"; else -> "交还 AI" }
            takeButton.isEnabled = takeover != null || manual || controller.display.value != null
            showTakeover(takeover?.acceptsInput ?: manual)
            takeButton.alpha = if (takeButton.isEnabled) 1f else 0.4f
            // m2.29 每屏一个主操作：有「请你决定」时主操作是决定区第一个按钮，接管退为次按钮。
            ui.restyle(takeButton, if (count > 0 && !manual) CapsuleWidgets.Kind.Secondary else CapsuleWidgets.Kind.Primary)
            tick()
            applyControls()
            actions.removeAllViews()
            // Only the most urgent thing gets buttons (CU4): takeover, then approval, then question.
            // m2.25：一块浅底的「请你决定」区：一行说明 + 一排胶囊，第一个是主操作（实色），其余浅填充。
            if (takeover != null) {
                decision("这一步要你来：" + takeover.reason.ifBlank { "请在 App 里完成" }, listOfNotNull(
                    if (!takeover.movedToMain) "我来处理" to { PhoneTakeover.of(ctx).choose(PhoneTakeover.Choice.Take) } else null,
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
                background = glass.background(st.fill, px(16).toFloat())
                addView(TextView(ctx).apply { this.text = text; setTextColor(st.ink); textSize = 14f; setLineSpacing(px(2).toFloat(), 1f) })
                // 两个以内一行；三个以上分两行，按钮不被挤成半个字。
                choices.chunked(2).forEachIndexed { r, chunk ->
                    val pills = chunk.mapIndexed { i, (label, act) ->
                        ui.pill(label, if (r == 0 && i == 0) CapsuleWidgets.Kind.Primary else CapsuleWidgets.Kind.Secondary) { act() }.apply {
                            // 次操作在浅底区块里用卡片色做底，和区块拉开一层。
                            if (r != 0 || i != 0) background = glass.background(st.card, px(CapsuleStyle.BUTTON_DP).toFloat())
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

        /**
         * 卡片展开：球不再接收触摸（透明的窗口不能挡住下面的 App）。m2.26：球不淡出——形变的第一帧就是一个和它重合的圆，
         * 那一帧画完才把球藏起（[expand]）；吸边半隐藏的球先原地藏起再回到贴边位置。
         */
        private fun hideBall() {
            ballHidden = true
            fadeJob?.cancel()
            faceAnim?.cancel(); faceAnim = null
            if (st.motion <= 0f) dot.face = 0f
            if (tucked) { tucked = false; dot.face = 0f; dotParams.x = ballX(false) }
            dotParams.flags = dotParams.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            if (dotAdded) runCatching { wm.updateViewLayout(dot, dotParams) }
        }

        /** 卡片收起动画播完：球在原处淡回来，恢复触摸。 */
        private fun showBall(instant: Boolean = false) {
            if (!ballHidden) return
            ballHidden = false
            dotParams.flags = dotParams.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
            if (dotAdded) runCatching { wm.updateViewLayout(dot, dotParams) }
            // 吸入的最后一帧形状就是球：球直接以原样出现，不再淡入（不会出现两次）。
            if (instant) { faceAnim?.cancel(); faceAnim = null; dot.face = 1f } else animateFace(1f, OverlayMotion.FADE_MS, decel)
            scheduleFade()
        }

        /** 用时（m2.27：预览帧率诊断行已删）。 */
        private fun tick() {
            val state = currentSid()?.let { Hoshino.store.state(it).value }
            val turn = state?.turnMarks?.lastOrNull()
            val start = state?.pendingTurn?.elapsedStart ?: turn?.elapsedStart
            val text = if (state?.running == true && start != null) {
                app.hoshino.harness.core.formatLiveElapsed(
                    app.hoshino.harness.core.elapsedSince(start, android.os.SystemClock.elapsedRealtime()),
                )
            } else {
                (model.elapsedMs(android.os.SystemClock.elapsedRealtime()) ?: turn?.elapsedMs)
                    ?.let { app.hoshino.harness.core.formatLiveElapsed(it) }.orEmpty()
            }
            if (elapsed.text != text) elapsed.text = text
        }

        private fun showTakeover(on: Boolean) {
            if ((takeoverBar.visibility == View.VISIBLE) == on) return
            takeoverBar.visibility = if (on) View.VISIBLE else View.GONE
            steerRow.visibility = if (on) View.GONE else View.VISIBLE
            frameOverlay.visibility = if (on) View.VISIBLE else View.GONE
            if (on) attachMenuShown(false)
            if (!on) takeInput.setText("")
            // m2.26：接管有自己记住的大小（通常想看大一点）。
            if (cardAdded && !gestureOn && !morphing) applyModeSize()
        }

        /** 「接管」 makes the takeover sticky (no automatic hand-back); 「交还」 ends it. */
        private fun toggleTakeover() {
            val handoff = PhoneTakeover.of(ctx)
            if (handoff.pending.value != null) { handoff.choose(PhoneTakeover.Choice.Done); return }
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
            PhoneTakeover.of(ctx).pending.value?.let { return it.acceptsInput }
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
            PhoneTakeover.of(ctx).pending.value?.let { return it.acceptsInput }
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

        /**
         * Picture touches. One finger: operates the agent display at any time (自由操作 takes over automatically on the
         * first touch); two fingers: the stage root ([CapsuleStageRoot]) cancels this stroke and resizes the whole card
         * (m2.26), never injected. Mapping goes through [PreviewTransform], the same transform the picture is drawn with.
         */
        private fun installPreviewTouch() {
            previewBox.setOnTouchListener { _, e ->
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

        // ---------- panel size and position (m2.26: one stage window, card moved / resized inside it) ----------

        private fun sourceSize(): Pair<Int, Int> {
            val disp = controller.display.value
            return if (disp != null) disp.width to disp.height
            else ctx.resources.displayMetrics.let { minOf(it.widthPixels, it.heightPixels) to maxOf(it.widthPixels, it.heightPixels) }
        }

        private fun currentOrientation(): DisplayOrientation = sourceSize().let { (w, h) -> OrientationPolicy.of(w, h) }

        /** 「恢复默认大小」：清掉当前模式记住的尺寸。 */
        private fun resetSize() {
            prefs.edit().remove(CapsuleSize.prefKey(sizeMode(), landscape())).apply()
            val dm = ctx.resources.displayMetrics
            val (w, h) = CapsuleSize.default(dm.widthPixels, dm.heightPixels, dm.density, sizeMode(), landscape())
            applySize(w, h)
            card.post { onCardLaidOut(); savePosition() }
        }

        private fun showControls(on: Boolean) {
            // m2.25：控制行常驻（有虚拟屏/任务时），这里只开合「更多」。m2.26：卡片放不下时自己长高（CardColumn），不再缩画面。
            controlsShown = on
            moreScroll.visibility = if (on) View.VISIBLE else View.GONE
            if (on) focusable(false)
        }

        private fun placePanel() {
            val dm = ctx.resources.displayMetrics
            val savedX = prefs.getFloat("cardX", Float.NaN)
            val savedY = prefs.getFloat("cardY", Float.NaN)
            // m2.25 及以前存的是窗口位置（卡片 − 阴影边）。
            val oldX = prefs.getInt("panelX", -1); val oldY = prefs.getInt("panelY", -1)
            cardX = if (!savedX.isNaN()) savedX else if (oldX >= 0) (oldX + cardRoom).toFloat() else (dm.widthPixels - cardW) / 2f
            cardY = if (!savedY.isNaN()) savedY else if (oldY >= 0) (oldY + cardRoom).toFloat() else dm.heightPixels / 8f
            clampPanel()
        }

        private fun clampPanel() {
            val dm = ctx.resources.displayMetrics
            val b = cardScreenBox()
            val (x, y) = CapsuleSize.clampPosition(cardX, b.t, b.w, b.h, dm.widthPixels, dm.heightPixels, edge)
            cardX = x; cardY = y + imeLift
            layoutCard()
        }

        private fun savePosition() {
            clampPanel()
            prefs.edit().putFloat("cardX", cardX).putFloat("cardY", cardY).apply()
        }

        /** 手势结束：位置 + 当前模式的尺寸一起记住（按模式、横竖屏分开）。 */
        private fun saveSize() {
            prefs.edit().putString(CapsuleSize.prefKey(sizeMode(), landscape()), CapsuleSize.encode(cardW, cardH)).apply()
            savePosition()
        }

        /**
         * Title bar and border (the card's padding): drag moves the card inside the stage (translation only, m2.26 —
         * no per-event window move any more); single tap toggles 「更多」; double tap or a downward fling minimizes
         * (swallowed into the ball). The single tap waits for the double-tap timeout.
         */
        private fun installPanelDrag() {
            val taps = TapClassifier(touchSlop.toFloat(), doubleTapTimeout)
            var downX = 0f; var downY = 0f; var startX = 0f; var startY = 0f
            var pending: Job? = null
            var vt: VelocityTracker? = null
            val flingPx = FLING_DOWN_DP * dp
            val listener = View.OnTouchListener { _, e ->
                val now = e.eventTime
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        pending?.cancel(); taps.down(now, e.rawX, e.rawY); downX = e.rawX; downY = e.rawY; startX = cardX; startY = cardY
                        vt?.recycle(); vt = VelocityTracker.obtain().also { it.addMovement(e) }
                    }
                    MotionEvent.ACTION_MOVE -> {
                        vt?.addMovement(e)
                        if (taps.move(e.rawX, e.rawY)) {
                            if (!gestureOn) stageFullOn()
                            cardX = startX + (e.rawX - downX); cardY = startY + (e.rawY - downY)
                            layoutCard()
                        }
                    }
                    MotionEvent.ACTION_UP -> {
                        vt?.addMovement(e)
                        val wasDrag = taps.dragging
                        val vy = vt?.let { it.computeCurrentVelocity(1000); it.yVelocity } ?: 0f
                        val vx = vt?.xVelocity ?: 0f
                        vt?.recycle(); vt = null
                        // 往下一甩：从当前位置吸进球里；位置不保存（下次仍在按下前的位置打开）。
                        if (wasDrag && vy > flingPx && vy > 2 * kotlin.math.abs(vx) && e.rawY - downY > 24 * dp) {
                            taps.cancel(); collapse(); return@OnTouchListener true
                        }
                        when (taps.up(now)) {
                            TapClassifier.Click.Double -> collapse()
                            else -> taps.pendingUntil?.let { at ->
                                pending = scope.launch {
                                    delay((at - now).coerceAtLeast(0) + 8)
                                    if (taps.flush(at) == TapClassifier.Click.Single) showControls(!controlsShown)
                                }
                            }
                        }
                        if (wasDrag) { savePosition(); stageSettle() }
                    }
                    MotionEvent.ACTION_CANCEL -> { vt?.recycle(); vt = null; if (taps.dragging) { savePosition(); stageSettle() }; taps.cancel() }
                }
                true
            }
            header.setOnTouchListener(listener)
            card.setOnTouchListener(listener)
        }

        /** 四角拖动 / 双指捏合 / 点卡片外（[CapsuleStageRoot]）。 */
        private fun installStage() {
            var start = Box(0f, 0f, 0f, 0f)
            var corner = CapsuleSize.Corner.BottomRight
            val dm = ctx.resources.displayMetrics
            fun apply(b: Box) {
                cardX = b.l; cardY = b.t + imeLift
                applySize(b.w.toInt(), b.h.toInt())
                autoTakeover.activity(System.currentTimeMillis())
            }
            cardFrame.listener = object : CapsuleStageRoot.Listener {
                override fun cardBox(): Box? = if (!cardAdded || morphing || hiddenForPick) null else cardLocalBox()
                override fun onResizeStart(c: CapsuleSize.Corner) {
                    corner = c
                    // 起点用用户设定的高度（不是自动长高后的），拖动跟手不跳。
                    start = Box.of(cardX, cardY - imeLift, cardW.toFloat(), cardH.toFloat())
                    stageFullOn(); grips.active = c
                }
                override fun onResize(dx: Float, dy: Float) =
                    apply(CapsuleSize.resizeByCorner(start, corner, dx, dy, sizeLimits(), dm.widthPixels, dm.heightPixels, edge))
                override fun onPinchStart() {
                    start = Box.of(cardX, cardY - imeLift, cardW.toFloat(), cardH.toFloat())
                    stageFullOn(); grips.all = true
                }
                override fun onPinch(scale: Float) = apply(CapsuleSize.pinch(start, scale, sizeLimits(), dm.widthPixels, dm.heightPixels, edge))
                override fun onResizeEnd() {
                    grips.active = null; grips.all = false
                    saveSize(); stageSettle()
                }
                override fun onOutside() {
                    // 打字时点键盘也算「外面」；选附件、粘性接管时不收。
                    if (typing || hiddenForPick || !cardAdded || morphing) return
                    if (controller.manual.active.value != null && autoTakeover.mode != AutoTakeoverModel.Mode.Auto) return
                    collapse()
                }
            }
        }

        // ---------- preview binding: rendering only while the panel is open ----------

        private fun bindPreview() {
            val d = controller.display.value
            val showing = showingMcp && model.rendering && cardAdded
            mcpPane.show(mcpSource().takeIf { showing })
            val want = !showing && model.rendering && cardAdded && d != null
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
            previewArea.setSource(d.width, d.height)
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
            previewArea.setSource(d.width, d.height)
            // 横竖屏各记各的尺寸。
            if (cardAdded && !gestureOn) applyModeSize()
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

        // ---------- expand / collapse: m2.26 灵动岛式形变（[CapsuleMorph]） ----------

        private var morphAnim: android.animation.ValueAnimator? = null
        /** 形变进度：0 = 球，1 = 卡片（弹簧过冲时略大于 1）。 */
        private var morphP = 1f
        private var morphVelocity = 0f
        private var morphing = false
        private var morphOpening = true
        /** 每次形变加一；超时兜底只处理自己那一次。 */
        private var morphGen = 0
        private val linear = android.view.animation.LinearInterpolator()

        /** 球的可见圆（舞台坐标）。 */
        private fun ballBox(): Box {
            val cx = BallGeometry.centerX(dotParams.x, ballD, ballRoom).toFloat() - originX
            val cy = (dotParams.y + ballRoom + ballD / 2).toFloat() - originY
            return Box.circle(cx, cy, ballD / 2f)
        }

        /** 一帧形变：外形（位置、宽高、圆角、底色、球上的字）+ 内容透明度，全部由 p 算出；只改 RenderNode / 轮廓，不排版。 */
        /** m2.27：形变帧耗时自测（每次吐出 / 吸入结束写一行到 OverlayLog）。 */
        // 服务 Context 不能 getDisplay()（Android 11+ 抛 UnsupportedOperationException），走 DisplayManager 取默认屏刷新率。
        private val morphFrames by lazy {
            val hz = runCatching { ctx.getSystemService(android.hardware.display.DisplayManager::class.java).getDisplay(android.view.Display.DEFAULT_DISPLAY).refreshRate }.getOrNull()?.takeIf { it >= 30f } ?: 60f
            FrameStats((1_000_000_000L / hz).toLong())
        }
        private fun applyMorph(p: Float) {
            morphFrames.frame(System.nanoTime())
            morphP = p
            val ball = ballBox()
            val s = CapsuleMorph.shape(ball, cardLocalBox(), p)
            shell.setShape(s, CapsuleMorph.radius(cardCorner, p, s), CapsuleMorph.fill(st.ball, st.card, p), dot.labelText, CapsuleMorph.labelAlpha(p))
            val a = CapsuleMorph.contentAlpha(p)
            card.alpha = a; grips.alpha = a
        }

        private fun springMorph(target: Float, initialVelocity: Float, end: () -> Unit) {
            val opening = target == 1f
            val from = if (morphing) morphP else 1f
            val velocity = if (morphAnim?.isRunning == true) morphVelocity else initialVelocity
            morphAnim?.cancel()
            val response = CapsuleMorph.response(st.motion) * if (opening) 1f else 0.75f
            if (response <= 0f || !cardFrame.isAttachedToWindow) {
                end()
                return
            }
            val damping = if (opening) CapsuleMorph.DAMPING else 0.96f
            val spring = CapsuleMorph.Spring(from, target, velocity, response, damping)
            val seconds = spring.settleSeconds().coerceAtLeast(0.016f)
            val millis = (seconds * 1000).toLong()
            morphing = true
            morphOpening = opening
            updateTouchRegion()
            val generation = ++morphGen
            fun finish() {
                morphVelocity = 0f
                applyMorph(target)
                end()
            }
            morphAnim = android.animation.ValueAnimator.ofFloat(0f, seconds).apply {
                duration = millis
                interpolator = linear
                addUpdateListener {
                    val time = it.animatedValue as Float
                    morphVelocity = spring.velocity(time)
                    applyMorph(spring.value(time).coerceIn(0f, 1.05f))
                }
                addListener(object : android.animation.AnimatorListenerAdapter() {
                    private var cancelled = false
                    override fun onAnimationCancel(a: android.animation.Animator) { cancelled = true }
                    override fun onAnimationEnd(a: android.animation.Animator) {
                        if (!cancelled && generation == morphGen) finish()
                    }
                })
                start()
            }
            scope.launch {
                delay(millis + 500)
                if (generation == morphGen && morphing && morphAnim?.isRunning != true) finish()
            }
        }

        private fun endExpand() {
            if (morphFrames.frames > 0) { OverlayLog.add(morphFrames.summary("morph out")); morphFrames.reset() }
            overlay.on(OverlayState.Event.Settled)
            morphing = false
            morphP = 1f
            card.alpha = 1f
            grips.alpha = 1f
            stageSettle()
        }

        private fun removeStage() {
            if (morphFrames.frames > 0) { OverlayLog.add(morphFrames.summary("morph in")); morphFrames.reset() }
            if (overlay.phase == OverlayState.Phase.Collapsing) overlay.on(OverlayState.Event.Swallowed)
            morphAnim?.cancel(); morphAnim = null
            morphing = false; gestureOn = false
            if (cardFrame.isAttachedToWindow) runCatching { wm.removeView(cardFrame) }
        }

        private fun expand(withControls: Boolean = false) {
            if (cardAdded) { if (withControls && !controlsShown) showControls(true); return }
            if (model.mode == BallPanelModel.Mode.Ball) model.tapBall()
            if (model.mode != BallPanelModel.Mode.Panel) return
            OverlayLog.add("card: expand")
            overlay.on(OverlayState.Event.Expand)
            // m2.25：控制行按状态常驻，「更多」默认收起；withControls 不再打开「更多」（球单击就是展开卡片）。
            controlsShown = false
            moreScroll.visibility = View.GONE
            attachMenuShown(false)
            applyChatMode()
            placePanel()
            val animate = st.motion > 0f
            // 收起还没吸完又展开：原地反向（同一个窗口、同一个形状），不摘窗口、不闪。
            val reuse = cardFrame.isAttachedToWindow
            hideBall()
            stageFullOn()
            if (reuse) {
                cardAdded = true
                if (animate) springMorph(1f, 0f, ::endExpand) else endExpand()
            } else {
                if (animate) { morphing = true; morphOpening = true; applyMorph(0f) } else { morphing = false; card.alpha = 1f; grips.alpha = 1f; layoutCard() }
                runCatching { wm.addView(cardFrame, cardParams); cardAdded = true }
                if (!cardAdded) { showBall(instant = true); return }
                if (animate) {
                    // 新窗口第一帧（形状 = 球，与球重合）画完，再把球藏起、开始吐出：交接那一帧看不出两样东西。
                    cardFrame.post { cardFrame.postOnAnimation { if (cardAdded && morphing && morphOpening && morphAnim?.isRunning != true) { dot.face = 0f; springMorph(1f, CapsuleMorph.EXPAND_V0, ::endExpand) } } }
                } else { dot.face = 0f; endExpand() }
            }
            // 窗口挂上后第一时间把可触摸区收到卡片（Android 14+，否则铺满的透明舞台会挡住下面的 App）。
            cardFrame.post { updateTouchRegion() }
            bindPreview()
            tickJob?.cancel()
            tickJob = scope.launch { while (isActive) { tick(); delay(100) } }
        }

        /**
         * Minimize to the ball (✕ / double tap / 下滑标题栏 / 点卡片外 / 「更多」里的收起): every entry is swallowed into the
         * ball. An automatic takeover (自由操作) is handed back first; a takeover the user made sticky with 「接管」 is refused.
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
            attachMenuShown(false)
            tickJob?.cancel(); tickJob = null
            mcpPane.show(null)
            unbindPreview()
            // m2.27：挂起中被收起（如锁屏）：先撤掉隐藏，结果回来时 attachResult 会把卡片重新吐出来。
            if (hiddenForPick) setHiddenForPick(false)
            if (cardAdded) {
                OverlayLog.add("card: close")
                overlay.on(OverlayState.Event.Collapse)
                cardAdded = false
                updateTouchRegion()
                // 吸进球心；形状正好变成球的那一帧，球原地出现（不淡入），下一帧摘掉卡片窗口。
                if (st.motion > 0f && cardFrame.isAttachedToWindow) {
                    stageFullOn()
                    springMorph(0f, -2f) { if (!cardAdded) { showBall(instant = true); cardFrame.postOnAnimation { if (!cardAdded) removeStage() } } }
                } else { removeStage(); showBall(instant = true) }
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
            if (text.isEmpty() && pendingFiles.isEmpty) return
            if (!pendingFiles.isEmpty) return sendWithAttachments(text)
            input.setText("")
            focusable(false)
            deliver(text, voice = false)
        }

        /**
         * m2.26 带附件发送：与主对话页同一条链路——任务在跑就插话（dsh `session/prompt mode=steer`，内容里带 image / file 块），
         * 否则作为新消息发出。发出成功才清掉这些附件和输入框（失败时都还在，可以重试）。附件不回答「待回答的问题」。
         */
        private fun sendWithAttachments(text: String) {
            val sid = currentSid() ?: return toast("先在 Hoshino 里开一个对话")
            val files = pendingFiles.list
            if (pendingFiles.hasImages && !modelSeesImages()) return toast("当前模型未开启视觉：去掉图片，或在 Hoshino 的模型设置里开启")
            val body = CapsuleAttachments.textFor(text, files)
            focusable(false)
            scope.launch(Dispatchers.IO) {
                val running = Hoshino.client.sessions.value.firstOrNull { it.id == sid }?.running == true
                runCatching { if (running) Hoshino.client.steer(sid, body, files) else Hoshino.client.send(sid, body, files, options(sid)) }
                    .onSuccess { withContext(Dispatchers.Main) { pendingFiles.sent(files); if (input.text?.toString()?.trim() == text) input.setText(""); renderChips() } }
                    .onFailure { withContext(Dispatchers.Main) { toast("没有发出去：" + (it.message ?: "")) } }
            }
        }

        private fun modelSeesImages(): Boolean = runCatching {
            val ref = Hoshino.client.routing.value.main ?: return@runCatching true
            Hoshino.client.providers.value.firstOrNull { it.id == ref.providerId }?.models?.firstOrNull { it.id == ref.modelId }?.vision ?: true
        }.getOrDefault(true)

        // ---------- m2.26 添加图片或文件 ----------

        /** 选择器开着时卡片隐藏且不可触摸（选择器在悬浮层下面），选完原样回来。 */
        private var hiddenForPick = false

        private fun toggleAttachMenu() = attachMenuShown(attachMenu.visibility != View.VISIBLE)

        private fun attachMenuShown(on: Boolean) {
            if ((attachMenu.visibility == View.VISIBLE) == on) return
            attachMenu.visibility = if (on) View.VISIBLE else View.GONE
            if (on && st.motion > 0f) { attachMenu.alpha = 0f; attachMenu.animate().alpha(1f).setDuration(OverlayMotion.duration(OverlayMotion.FADE_MS, st.motion)).setInterpolator(decel).start() }
        }

        private fun pick(source: CapsuleAttachInbox.Source) {
            attachMenuShown(false)
            if (pendingFiles.list.size >= CapsuleAttachments.MAX) return toast("最多 ${CapsuleAttachments.MAX} 个附件")
            focusable(false)
            OverlayLog.add("card: pick ${source.key}")
            if (!CapsuleAttachInbox.start(ctx, source)) return toast("打不开系统选择器")
            // 隐藏 / 恢复与超时都由 applyPickState 按状态机处理（蹦床没起来 4s 超时；不再按选择器包名猜）。
        }

        private var pickTick: Job? = null

        private fun applyPickState() {
            val hide = CapsuleAttachInbox.picking
            if (hide && overlay.phase == OverlayState.Phase.Card) overlay.on(OverlayState.Event.PickStart)
            if (!hide) overlay.on(OverlayState.Event.PickEnd)
            if (hide != hiddenForPick) { if (cardAdded || !hide) setHiddenForPick(hide && cardAdded) }
            pickTick?.cancel(); pickTick = null
            CapsuleAttachInbox.nextCheckAt()?.let { at -> pickTick = scope.launch { delay((at - System.currentTimeMillis()).coerceAtLeast(0) + 16); CapsuleAttachInbox.tick(ctx) } }
            refreshVisibility()
        }

        private fun setHiddenForPick(on: Boolean) {
            hiddenForPick = on
            cardFrame.visibility = if (on) View.INVISIBLE else View.VISIBLE
            cardParams.flags = if (on) cardParams.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE else cardParams.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
            if (cardFrame.isAttachedToWindow) runCatching { wm.updateViewLayout(cardFrame, cardParams) }
            updateTouchRegion()
        }

        private fun attachResult(r: CapsuleAttachInbox.Result) {
            OverlayLog.add("card: pick result ${r.attachments.size}${if (r.error != null) " error" else ""} cardAdded=$cardAdded")
            if (hiddenForPick) setHiddenForPick(false)
            refreshVisibility()
            // 进程被杀重建、或卡片在挂起期间被别的原因收掉了：球在就把卡片重新吐出来，附件放回去。
            if (!cardAdded && dotAdded && r.attachments.isNotEmpty()) expand()
            r.error?.let { toast(it) }
            if (r.attachments.isEmpty()) return
            val added = pendingFiles.add(r.attachments)
            if (added < r.attachments.size) toast("最多 ${CapsuleAttachments.MAX} 个附件，多出的没加")
            if (r.attachments.any { it.kind == AttachmentKind.Image } && !modelSeesImages()) toast("当前模型未开启视觉，图片发不出去")
            renderChips()
        }

        /** 输入框上方的附件 chip：图片 = 缩略图 + 名字，文件 = 文件图标 + 名字；右侧 ✕ 删除。 */
        private fun renderChips() {
            chipList.removeAllViews()
            val items = pendingFiles.list
            chipsRow.visibility = if (items.isEmpty()) View.GONE else View.VISIBLE
            for ((i, a) in items.withIndex()) {
                val image = a.kind == AttachmentKind.Image || a.kind == AttachmentKind.Camera
                val thumb: View = if (image) ImageView(ctx).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    background = GradientDrawable().apply { cornerRadius = px(8).toFloat(); setColor(st.stroke) }
                    clipToOutline = true; outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
                    loadThumb(this, a.id)
                } else GlyphView(ctx, Glyph.File, st.ink2, 0)
                val chip = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                    setPadding(px(6), 0, 0, 0)
                    background = glass.background(st.fill, px(CHIP_DP).toFloat())
                    contentDescription = (if (image) "图片 " else "文件 ") + a.name
                    addView(thumb, LinearLayout.LayoutParams(px(28), px(28)))
                    addView(TextView(ctx).apply {
                        text = CapsuleAttachments.chipLabel(a.name); textSize = 13f; setTextColor(st.ink); maxLines = 1
                        setPadding(px(6), 0, 0, 0)
                    }, LinearLayout.LayoutParams(-2, -2))
                    addView(GlyphView(ctx, Glyph.CloseSmall, st.ink3, 0, glass, st.card).apply {
                        contentDescription = "移除 " + a.name; isClickable = true
                        setOnClickListener { pendingFiles.remove(a.id); runCatching { File(File(ctx.cacheDir, "imports"), a.id).delete() }; renderChips() }
                    }, LinearLayout.LayoutParams(px(CHIP_DP), px(CHIP_DP)))
                }
                chipList.addView(chip, LinearLayout.LayoutParams(-2, px(CHIP_DP)).apply { if (i > 0) leftMargin = px(CapsuleStyle.GAP_DP) })
            }
            updateSendButton()
            if (items.isNotEmpty()) chipsRow.post { chipsRow.fullScroll(View.FOCUS_RIGHT) }
        }

        private fun loadThumb(v: ImageView, id: String) {
            scope.launch {
                val bmp = withContext(Dispatchers.IO) {
                    runCatching {
                        val f = File(File(ctx.cacheDir, "imports"), id)
                        val o = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                        android.graphics.BitmapFactory.decodeFile(f.path, o)
                        var sample = 1; while (maxOf(o.outWidth, o.outHeight) / sample > px(56)) sample *= 2
                        android.graphics.BitmapFactory.decodeFile(f.path, android.graphics.BitmapFactory.Options().apply { inSampleSize = sample })
                    }.getOrNull()
                }
                if (bmp != null) v.setImageBitmap(bmp)
            }
        }

        private fun updateSendButton() {
            val show = !pendingFiles.isEmpty || !input.text.isNullOrBlank()
            if ((sendButton.visibility == View.VISIBLE) != show) sendButton.visibility = if (show) View.VISIBLE else View.GONE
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
            val sid = currentSid() ?: return toast("先在 Hoshino 里开一个对话")
            scope.launch {
                // m2.26：卡片不收起，只在截屏那两帧藏起来（截完原样回来）。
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

        /** 输入框有焦点（键盘开着）：点卡片外不收起（点键盘也算外面）。 */
        private var typing = false
        private var liftAnim: android.animation.ValueAnimator? = null
        private var liftVelocity = 0f
        private var liftTarget = 0f

        private fun imeTarget(keyboard: Int): Float {
            val screen = ctx.resources.displayMetrics.heightPixels
            val bottom = cardY + if (card.height > 0) card.height else cardH
            val available = if (keyboard > 0) (screen - keyboard).toFloat() else screen * IME_TOP
            return (bottom - available).coerceIn(0f, (cardY - edge).coerceAtLeast(0f))
        }

        private fun focusable(on: Boolean) {
            if (!cardAdded) {
                typing = false
                liftAnim?.cancel()
                liftTarget = 0f
                liftVelocity = 0f
                if (imeLift != 0f) { imeLift = 0f; layoutCard() }
                return
            }
            typing = on
            cardParams.flags = if (on) cardParams.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv() else cardParams.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
            cardParams.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
            runCatching { wm.updateViewLayout(cardFrame, cardParams) }
            val keyboard = if (on && android.os.Build.VERSION.SDK_INT >= 30)
                cardFrame.rootWindowInsets?.getInsets(android.view.WindowInsets.Type.ime())?.bottom ?: 0 else 0
            slideForIme(if (on) imeTarget(keyboard) else 0f)
            if (on) cardFrame.requestApplyInsets()
        }

        private fun slideForIme(target: Float) {
            if (target == liftTarget && liftAnim?.isRunning == true || target == imeLift && liftAnim?.isRunning != true) return
            liftTarget = target
            val velocity = if (liftAnim?.isRunning == true) liftVelocity else 0f
            liftAnim?.cancel()
            val response = CapsuleMorph.response(st.motion)
            if (response <= 0f) {
                imeLift = target
                if (gestureOn || alwaysFull) layoutCard() else fitWindow()
                return
            }
            val spring = CapsuleMorph.Spring(imeLift, target, velocity, response, damping = 0.95f)
            val seconds = spring.settleSeconds(eps = 0.5f).coerceAtLeast(0.016f)
            stageFullOn()
            liftAnim = android.animation.ValueAnimator.ofFloat(0f, seconds).apply {
                duration = (seconds * 1000).toLong(); interpolator = linear
                addUpdateListener {
                    val time = it.animatedValue as Float
                    imeLift = spring.value(time).coerceAtLeast(0f)
                    liftVelocity = spring.velocity(time)
                    layoutCard()
                }
                addListener(object : android.animation.AnimatorListenerAdapter() {
                    private var cancelled = false
                    override fun onAnimationCancel(a: android.animation.Animator) { cancelled = true }
                    override fun onAnimationEnd(a: android.animation.Animator) {
                        if (cancelled) return
                        imeLift = target
                        liftVelocity = 0f
                        stageSettle()
                    }
                })
                start()
            }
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
            background = glass.background(st.fill, px(CapsuleStyle.TOUCH_DP).toFloat())
            inputType = InputType.TYPE_CLASS_TEXT; isFocusable = true
        }
        private fun toast(text: String) { Toast.makeText(ctx, text, Toast.LENGTH_SHORT).show() }

        fun dispose() {
            appearancePrefs.unregisterOnSharedPreferenceChangeListener(appearanceListener)
            tuckAnim?.cancel()
            capsuleVoice.abort()
            hideJob?.cancel()
            visibility.reset()
            if (controller.manual.active.value != null) controller.endManualTakeover()
            model.takeoverChanged(false)
            closePanel()
            // 服务要走了：不等收起动画，立即摘掉卡片窗口。
            morphAnim?.cancel(); liftAnim?.cancel(); faceAnim?.cancel(); snapAnim?.cancel()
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
            /** 附件 chip 高度。 */
            const val CHIP_DP = 40
            /** 标题栏往下一甩（≥ 这个速度，dp/s）= 收起。 */
            const val FLING_DOWN_DP = 1400
            /** 打字时卡片底边不低于屏幕这个比例（输入法大约占下面 40%）。 */
            const val IME_TOP = 0.52f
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
