package app.hoshino.harness.ui.theme

import android.app.Activity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat

/**
 * 设计 Token（m2.21 重做）：配色参考 Mika（Colors.kt：近白页面 + 纯白卡片 + 三级墨色 + 淡强调底）与 apple.com
 * （#F5F5F7 页面、#1D1D1F 正文、#6E6E73 次要、#0071E3 链接蓝）。插件 UI 也应通过 HoshinoTheme.colors 取色。
 * 新增的 token 都有默认值，旧代码的 copy()/构造不受影响。
 */
@Immutable
data class HoshinoColors(
    val bg: Color,
    val surface: Color,
    val surface2: Color,
    val line: Color,
    val text: Color,
    val text2: Color,
    val text3: Color,
    val accent: Color,
    val accentSoft: Color,
    val onAccent: Color,
    val success: Color,
    val warning: Color,
    val danger: Color,
    val isDark: Boolean,
    /** 浅填充：次按钮、分段控件底、输入框底（Mika fill）。 */
    val fill: Color = if (isDark) Color(0x14FFFFFF) else Color(0x0A000000),
    /** 卡片细描边（比 line 更淡；深色下卡片只靠它）。 */
    val edge: Color = if (isDark) Color(0x12FFFFFF) else Color(0x0B000000),
    /** 卡片/悬浮元素的阴影色；深色下透明（只用描边）。 */
    val shadow: Color = if (isDark) Color.Transparent else Color(0xFF000000),
    /** 助手回答气泡底（Mika answer）。 */
    val answer: Color = if (isDark) Color(0xFF1C1C1F) else Color(0xFFF2F2F5),
    val successSoft: Color = success.copy(alpha = if (isDark) 0.16f else 0.12f),
    val warningSoft: Color = warning.copy(alpha = if (isDark) 0.18f else 0.12f),
    val dangerSoft: Color = danger.copy(alpha = if (isDark) 0.16f else 0.10f),
)

val LightHoshinoColors = HoshinoColors(
    bg = Color(0xFFF5F5F7),
    surface = Color(0xFFFFFFFF),
    surface2 = Color(0xFFEFEFF2),
    line = Color(0xFFE8E8ED),
    text = Color(0xFF1D1D1F),
    text2 = Color(0xFF6E6E73),
    text3 = Color(0xFF9E9EA4),
    accent = Color(0xFF0071E3),
    accentSoft = Color(0x120071E3),
    onAccent = Color(0xFFFFFFFF),
    success = Color(0xFF248A3D),
    warning = Color(0xFFB25000),
    danger = Color(0xFFD70015),
    isDark = false,
)

val DarkHoshinoColors = HoshinoColors(
    bg = Color(0xFF0B0B0C),
    surface = Color(0xFF1C1C1E),
    surface2 = Color(0xFF2C2C2E),
    line = Color(0xFF2C2C2E),
    text = Color(0xFFF5F5F7),
    text2 = Color(0xFFA1A1A6),
    text3 = Color(0xFF7C7C80),
    accent = Color(0xFF0A84FF),
    accentSoft = Color(0x240A84FF),
    onAccent = Color(0xFFFFFFFF),
    success = Color(0xFF30D158),
    warning = Color(0xFFFF9F0A),
    danger = Color(0xFFFF453A),
    isDark = true,
)

/**
 * 字号层级（apple.com：大标题粗、紧字距；正文舒展；说明小一级、次要色）。Android 用系统字体（中文思源/小米兰亭等），
 * 只用字重和字距拉开层级：largeTitle 34 Bold -0.02em → display 28 Bold → headline 22 SemiBold → title 17 SemiBold →
 * body 15.5 → caption 13 → footnote 12。
 */
@Immutable
data class HoshinoType(
    val caption: TextStyle,
    val body: TextStyle,
    val bodyMedium: TextStyle,
    val title: TextStyle,
    val headline: TextStyle,
    val display: TextStyle,
    val code: TextStyle,
    val codeSmall: TextStyle,
    val largeTitle: TextStyle = TextStyle(fontSize = 34.sp, lineHeight = 41.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.02f).em),
    val footnote: TextStyle = TextStyle(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Normal),
    /** 分组小标题 / 眉题：小号、中粗、略加字距。 */
    val eyebrow: TextStyle = TextStyle(fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.02f.em),
)

/** 等宽字体。若在 res/font 放入 jetbrains_mono_regular.ttf，可替换为 FontFamily(Font(R.font.jetbrains_mono_regular))。 */
val MonoFamily: FontFamily = FontFamily.Monospace

fun hoshinoType(bodyScale: Float = 1f, codeScale: Float = 1f): HoshinoType {
    fun s(v: Float) = (v * bodyScale).sp
    fun c(v: Float) = (v * codeScale).sp
    return HoshinoType(
        caption = TextStyle(fontSize = s(13f), lineHeight = s(18f), fontWeight = FontWeight.Normal),
        body = TextStyle(fontSize = s(15.5f), lineHeight = s(23.5f), fontWeight = FontWeight.Normal),
        bodyMedium = TextStyle(fontSize = s(15.5f), lineHeight = s(22f), fontWeight = FontWeight.Medium),
        title = TextStyle(fontSize = s(17f), lineHeight = s(23f), fontWeight = FontWeight.SemiBold, letterSpacing = (-0.005f).em),
        headline = TextStyle(fontSize = s(22f), lineHeight = s(28f), fontWeight = FontWeight.SemiBold, letterSpacing = (-0.015f).em),
        display = TextStyle(fontSize = s(28f), lineHeight = s(34f), fontWeight = FontWeight.Bold, letterSpacing = (-0.02f).em),
        code = TextStyle(fontSize = c(13f), lineHeight = c(19f), fontFamily = MonoFamily),
        codeSmall = TextStyle(fontSize = c(12f), lineHeight = c(17f), fontFamily = MonoFamily),
        largeTitle = TextStyle(fontSize = s(32f), lineHeight = s(39f), fontWeight = FontWeight.Bold, letterSpacing = (-0.022f).em),
        footnote = TextStyle(fontSize = s(12f), lineHeight = s(16f), fontWeight = FontWeight.Normal),
        eyebrow = TextStyle(fontSize = s(13f), lineHeight = s(18f), fontWeight = FontWeight.SemiBold, letterSpacing = 0.02f.em),
    )
}

/** 圆角（Mika Tokens + iOS 连续圆角感）：小控件 10，卡片/输入框 18，大容器 24，弹层顶 28，胶囊 999。 */
object HoshinoShapes {
    val small = RoundedCornerShape(10.dp)
    val card = RoundedCornerShape(18.dp)
    val sheet = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
    val large = RoundedCornerShape(24.dp)
    val pill = RoundedCornerShape(999.dp)
    /** 用户气泡：右下尾角（Mika UserBubble）。 */
    val userBubble = RoundedCornerShape(20.dp, 20.dp, 6.dp, 20.dp)
    /** 列表图标块（Mika Tile 圆角 9 → 这里 9）。 */
    val tile = RoundedCornerShape(9.dp)
    /** m2.25 虚拟屏画面：悬浮卡、对话小窗、虚拟屏页统一 16（= CapsuleStyle.SCREEN_CORNER_DP）。 */
    val screen = RoundedCornerShape(app.hoshino.harness.phone.CapsuleStyle.SCREEN_CORNER_DP.dp)
    /** 对话小窗外框：画面圆角 16 + 内边距 4 → 同心 20。 */
    val pip = RoundedCornerShape((app.hoshino.harness.phone.CapsuleStyle.SCREEN_CORNER_DP + 4).dp)
}

/** 间距（Mika MikaSpace）。页面左右 [page]，分组之间 [group]。 */
object HoshinoSpace {
    val xs = 4.dp
    val s = 8.dp
    val m = 12.dp
    val l = 16.dp
    val xl = 24.dp
    val page = 16.dp
    val group = 20.dp
}

enum class ThemeMode(val label: String) { System("跟随系统"), Light("浅色"), Dark("深色") }

val LocalHoshinoColors = staticCompositionLocalOf { LightHoshinoColors }
val LocalHoshinoType = staticCompositionLocalOf { hoshinoType() }

object HoshinoTheme {
    val colors: HoshinoColors
        @Composable @ReadOnlyComposable get() = LocalHoshinoColors.current
    val type: HoshinoType
        @Composable @ReadOnlyComposable get() = LocalHoshinoType.current
    val motion: MotionLevel
        @Composable @ReadOnlyComposable get() = LocalMotion.current
}

@Composable
fun HoshinoTheme(
    mode: ThemeMode = ThemeMode.System,
    bodyScale: Float = 1f,
    codeScale: Float = 1f,
    accent: Color? = null,
    tokens: org.json.JSONObject? = null,
    motion: MotionLevel = MotionLevel.Standard,
    content: @Composable () -> Unit,
) {
    val dark = when (mode) {
        ThemeMode.System -> isSystemInDarkTheme()
        ThemeMode.Light -> false
        ThemeMode.Dark -> true
    }
    val base = if (dark) DarkHoshinoColors else LightHoshinoColors
    val original = if(accent==null)base else base.copy(accent=accent,accentSoft=accent.copy(alpha=if(dark)0.12f else 0.08f),onAccent=if(accent.luminance()>0.5f)Color.Black else Color.White)
    val colors=tokens?.optJSONObject("colors")
    fun color(key:String,fallback:Color)=runCatching{Color(android.graphics.Color.parseColor(colors?.optString(key)))}.getOrDefault(fallback)
    val c=original.copy(bg=color("bg",original.bg),surface=color("surface",original.surface),surface2=color("surface2",original.surface2),line=color("line",original.line),text=color("text",original.text),text2=color("text2",original.text2),text3=color("text3",original.text3),accent=color("accent",original.accent),accentSoft=color("accentSoft",original.accentSoft),onAccent=color("onAccent",original.onAccent),success=color("success",original.success),warning=color("warning",original.warning),danger=color("danger",original.danger))
    val type = hoshinoType((tokens?.optDouble("bodyScale",bodyScale.toDouble())?.toFloat()?:bodyScale).coerceIn(0.8f,1.5f),(tokens?.optDouble("codeScale",codeScale.toDouble())?.toFloat()?:codeScale).coerceIn(0.8f,1.5f))

    val scheme = if (dark) {
        darkColorScheme(
            primary = c.accent, onPrimary = c.onAccent,
            primaryContainer = c.accentSoft, onPrimaryContainer = c.accent,
            secondary = c.text2, onSecondary = c.bg,
            background = c.bg, onBackground = c.text,
            surface = c.surface, onSurface = c.text,
            surfaceVariant = c.surface2, onSurfaceVariant = c.text2,
            surfaceTint = Color.Transparent,
            surfaceContainerLowest = c.bg, surfaceContainerLow = c.surface,
            surfaceContainer = c.surface, surfaceContainerHigh = c.surface,
            surfaceContainerHighest = c.surface2,
            outline = c.line, outlineVariant = c.line,
            error = c.danger, onError = c.onAccent,
            scrim = Color(0x99000000),
        )
    } else {
        lightColorScheme(
            primary = c.accent, onPrimary = c.onAccent,
            primaryContainer = c.accentSoft, onPrimaryContainer = c.accent,
            secondary = c.text2, onSecondary = c.bg,
            background = c.bg, onBackground = c.text,
            surface = c.surface, onSurface = c.text,
            surfaceVariant = c.surface2, onSurfaceVariant = c.text2,
            surfaceTint = Color.Transparent,
            surfaceContainerLowest = c.surface, surfaceContainerLow = c.surface,
            surfaceContainer = c.surface, surfaceContainerHigh = c.surface,
            surfaceContainerHighest = c.surface2,
            outline = c.line, outlineVariant = c.line,
            error = c.danger, onError = c.onAccent,
            scrim = Color(0x66000000),
        )
    }

    val view = LocalView.current
    // 动效：AI 写的 tokens.motion 优先；系统「移除动画」时一律关闭。
    val systemOff = remember(view) { runCatching { android.provider.Settings.Global.getFloat(view.context.contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f }.getOrDefault(false) }
    val motionLevel = if (systemOff) MotionLevel.Off else MotionLevel.parse(tokens?.optString("motion")) ?: motion
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window ?: return@SideEffect
            val controller = WindowCompat.getInsetsController(window, view)
            controller.isAppearanceLightStatusBars = !dark
            controller.isAppearanceLightNavigationBars = !dark
            @Suppress("DEPRECATION")
            window.navigationBarColor = c.bg.toArgb()
        }
    }

    CompositionLocalProvider(
        LocalHoshinoColors provides c,
        LocalHoshinoType provides type,
        LocalMotion provides motionLevel,
    ) {
        MaterialTheme(
            colorScheme = scheme,
            typography = Typography(
                bodyLarge = type.body, bodyMedium = type.body, bodySmall = type.caption,
                titleMedium = type.title, titleLarge = type.headline, labelLarge = type.bodyMedium,
                labelMedium = type.caption,
            ),
            shapes = Shapes(
                extraSmall = RoundedCornerShape(14.dp), small = HoshinoShapes.small,
                medium = HoshinoShapes.card, large = HoshinoShapes.large, extraLarge = HoshinoShapes.large,
            ),
            content = content,
        )
    }
}
