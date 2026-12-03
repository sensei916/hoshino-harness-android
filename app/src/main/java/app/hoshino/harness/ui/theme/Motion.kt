package app.hoshino.harness.ui.theme

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/**
 * m2.21 动效强度（设置 → 外观 → 动效强度；AI 也可通过界面定制工具写 tokens.motion = off/subtle/standard/rich）。
 * 系统「移除动画」（动画时长缩放 0）时一律按 [Off]。
 */
enum class MotionLevel(val label: String, val key: String) {
    Off("关闭", "off"), Subtle("简洁", "subtle"), Standard("标准", "standard"), Rich("丰富", "rich");

    val enabled: Boolean get() = this != Off
    /** 时长倍率：简洁更短，丰富稍长。 */
    val durationScale: Float get() = when (this) { Off -> 0f; Subtle -> 0.7f; Standard -> 1f; Rich -> 1.15f }
    /** 入场位移倍率（淡入上移的距离）。 */
    val distanceScale: Float get() = when (this) { Off -> 0f; Subtle -> 0.5f; Standard -> 1f; Rich -> 1.4f }
    /** 按压缩放的深度。 */
    val pressScale: Float get() = when (this) { Off -> 1f; Subtle -> 0.985f; Standard -> 0.97f; Rich -> 0.955f }

    companion object {
        fun parse(v: String?): MotionLevel? = entries.firstOrNull { it.key.equals(v?.trim(), true) || it.name.equals(v?.trim(), true) || it.label == v?.trim() }
    }
}

val LocalMotion = staticCompositionLocalOf { MotionLevel.Standard }

/**
 * 动效曲线与时长（参考 Mika MikaMotion 的减速曲线 + 苹果官网的弹簧感）。
 * 只用 graphicsLayer 做位移/缩放/透明度，不触发布局，长列表里也只动新出现的行。
 */
object HoshinoMotion {
    /** 苹果式减速：起步快、落地慢（Mika Decelerate 同款）。 */
    val Decelerate: Easing = CubicBezierEasing(0f, 0f, 0.2f, 1f)
    /** apple.com 滚动渐入常用的 ease-out-quint。 */
    val EaseOutQuint: Easing = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)
    /** 标准进出（Material/iOS 都接近这条）。 */
    val Standard: Easing = CubicBezierEasing(0.4f, 0f, 0.2f, 1f)

    const val PAGE_MS = 300
    const val SHORT_MS = 180
    const val ENTER_MS = 420

    val current: MotionLevel
        @Composable @ReadOnlyComposable get() = LocalMotion.current

    fun ms(level: MotionLevel, base: Int): Int = (base * level.durationScale).toInt()

    /** m2.22 统一弹簧：低弹跳（阻尼 0.86–0.92）、中高刚度——页面/容器用 [PAGE_STIFFNESS]，控件用 [CONTROL_STIFFNESS]。 */
    const val PAGE_STIFFNESS = 520f
    const val CONTROL_STIFFNESS = 900f
    const val PAGE_DAMPING = 0.92f

    /** 页面推入推出用的弹簧（偏移量是 IntOffset，按动效档缩放：丰富稍软、简洁更硬）。关闭档直接 snap。 */
    fun <T> pageSpring(level: MotionLevel): androidx.compose.animation.core.FiniteAnimationSpec<T> =
        if (!level.enabled) snap() else spring(
            dampingRatio = if (level == MotionLevel.Rich) 0.86f else PAGE_DAMPING,
            stiffness = when (level) { MotionLevel.Subtle -> 800f; MotionLevel.Rich -> 420f; else -> PAGE_STIFFNESS },
        )

    /** 弹簧：阻尼 0.8 左右，带一点点回弹但不晃（iOS 默认弹簧的手感）。 */
    fun <T> spring(level: MotionLevel, stiffness: Float = Spring.StiffnessMediumLow, damping: Float = 0.82f): androidx.compose.animation.core.FiniteAnimationSpec<T> =
        if (!level.enabled) snap() else spring(dampingRatio = if (level == MotionLevel.Rich) damping - 0.08f else damping, stiffness = stiffness)

    fun <T> tween(level: MotionLevel, base: Int = SHORT_MS, easing: Easing = Decelerate, delay: Int = 0): androidx.compose.animation.core.FiniteAnimationSpec<T> =
        if (!level.enabled) snap() else tween(ms(level, base), delayMillis = ms(level, delay), easing = easing)
}

/**
 * 按压反馈：按下时缩到 [MotionLevel.pressScale]，松手弹簧回弹。传入的 [interaction] 要和 clickable 用同一个。
 */
fun Modifier.pressScale(interaction: MutableInteractionSource, scaleOverride: Float? = null): Modifier = composed {
    val level = LocalMotion.current
    if (!level.enabled) return@composed this
    val pressed by interaction.collectIsPressedAsState()
    val target = if (pressed) scaleOverride ?: level.pressScale else 1f
    val s by animateFloatAsState(target, HoshinoMotion.spring(level, stiffness = Spring.StiffnessMedium, damping = 0.7f), label = "press")
    graphicsLayer { scaleX = s; scaleY = s }
}

/**
 * 容器换内容（侧栏点开另一个会话 → 对话页）：轻缩放 0.97→1 + 淡入 + 自左向右 12dp 的位移，像从侧栏里「展开」出来。
 * [key] 变化时重播；只动 graphicsLayer，消息列表本身不重组。
 */
fun Modifier.containerEnter(key: Any?): Modifier = composed {
    val level = LocalMotion.current
    if (!level.enabled) return@composed this
    val p = remember(key) { Animatable(0f) }
    LaunchedEffect(key) { p.animateTo(1f, HoshinoMotion.pageSpring(level)) }
    graphicsLayer {
        val v = p.value.coerceIn(0f, 1.02f)
        alpha = v.coerceAtMost(1f)
        val sc = 0.97f + 0.03f * v; scaleX = sc; scaleY = sc
        translationX = (1f - v) * 12.dp.toPx() * level.distanceScale
        transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0f, 0.5f)
    }
}

/**
 * 首次出现时淡入 + 上移（apple.com 的滚动渐入）。[index] 用于错峰（每个 +45ms，最多 8 个）。
 * 只在第一次组合时播一次（rememberSaveable：返回页面不重播）。
 */
fun Modifier.appear(index: Int = 0, distance: Dp = 14.dp, key: Any? = null): Modifier = composed {
    val level = LocalMotion.current
    if (!level.enabled) return@composed this
    val played = rememberSaveable(key) { androidx.compose.runtime.mutableStateOf(false) }
    val progress = remember(key) { Animatable(if (played.value) 1f else 0f) }
    LaunchedEffect(key) {
        if (!played.value) {
            delay((45L * index.coerceIn(0, 8) * level.durationScale).toLong())
            progress.animateTo(1f, HoshinoMotion.pageSpring(level))
            played.value = true
        }
    }
    val dy = distance * level.distanceScale
    graphicsLayer {
        val p = progress.value
        alpha = p.coerceIn(0f, 1f)
        translationY = (1f - p) * dy.toPx()
        if (level == MotionLevel.Rich) { val sc = 0.97f + 0.03f * p; scaleX = sc; scaleY = sc }
    }
}

/**
 * m2.29 统一运动令牌：全 App 只用这几档时长与曲线（动效强度四档只缩放时长）。
 * 规则：只动 graphicsLayer（alpha / translation / scale / rotation）或 draw 阶段；不做高度动画、不做 animateContentSize；
 * 每个过渡回答一个问题（出现了什么 / 从哪来），能不动就不动。
 */
object MotionTokens {
    /** 按压、勾选、图标旋转。 */
    const val QUICK = 120
    /** 淡入淡出、展开内容出现。 */
    const val SHORT = 180
    /** 面板与卡片出现。 */
    const val MEDIUM = 240
    /** 页面推入推出（弹簧时长参考值）。 */
    const val LONG = 320
    /** 出现用减速（快进慢停）。 */
    val Enter: Easing = HoshinoMotion.Decelerate
    /** 离开用加速（慢起快走）。 */
    val Exit: Easing = CubicBezierEasing(0.4f, 0f, 1f, 1f)
    /** 展开内容出现时的下移距离。 */
    val RevealDistance: Dp = 4.dp
}

/**
 * 展开内容出现：淡入 + 自上 4dp 落下（[MotionTokens.SHORT]，减速）。每次进入组合以弹簧播放，只动 graphicsLayer，不动高度。
 */
fun Modifier.reveal(): Modifier = composed {
    val level = LocalMotion.current
    if (!level.enabled) return@composed this
    val p = remember { Animatable(0f) }
    LaunchedEffect(Unit) { p.animateTo(1f, HoshinoMotion.spring(level, stiffness = HoshinoMotion.CONTROL_STIFFNESS, damping = 0.92f)) }
    graphicsLayer {
        val v = p.value
        alpha = v.coerceIn(0f, 1f)
        translationY = (v - 1f) * MotionTokens.RevealDistance.toPx()
    }
}

/** 展开箭头：0°（收起，朝右）→ 90°（展开，朝下），在 draw 阶段读角度，不重组。 */
fun Modifier.disclosure(open: Boolean): Modifier = composed {
    val level = LocalMotion.current
    val angle by animateFloatAsState(if (open) 90f else 0f, HoshinoMotion.spring(level, stiffness = HoshinoMotion.CONTROL_STIFFNESS, damping = 0.92f), label = "disclosure")
    graphicsLayer { rotationZ = angle }
}
