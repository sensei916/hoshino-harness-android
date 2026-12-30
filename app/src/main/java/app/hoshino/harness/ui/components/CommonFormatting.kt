package app.hoshino.harness.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.TextStyle
import app.hoshino.harness.ui.theme.HoshinoTheme
import java.util.Locale

@Composable
fun TextInputDialog(
    title: String,
    initial: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
    placeholder: String = "",
    mono: Boolean = false,
    hint: String? = null,
) {
    var text by remember { mutableStateOf(initial) }
    HDialog(title = title, onDismiss = onDismiss, onConfirm = { onConfirm(text.trim()) }, confirmEnabled = text.isNotBlank()) {
        HTextField(text, { text = it }, placeholder = placeholder, mono = mono, hint = hint)
    }
}

/** 运行中文字微光（全局唯一允许的渐变） */
@Composable
fun ShimmerText(text: String, style: TextStyle, modifier: Modifier = Modifier) {
    val c = HoshinoTheme.colors
    val transition = rememberInfiniteTransition(label = "shimmer")
    val x by transition.animateFloat(
        initialValue = -200f,
        targetValue = 600f,
        animationSpec = infiniteRepeatable(tween(1400, easing = LinearEasing), RepeatMode.Restart),
        label = "shimmerX",
    )
    val brush = Brush.linearGradient(
        colors = listOf(c.text3, c.text, c.text3),
        start = Offset(x, 0f),
        end = Offset(x + 200f, 0f),
    )
    Text(text, modifier = modifier, style = style.copy(brush = brush), maxLines = 1)
}

// ---------------------------------------------------------------- 工具函数

fun relativeTime(ts: Long, now: Long = System.currentTimeMillis()): String {
    if(ts<=0)return "未知"
    val d = (now - ts).coerceAtLeast(0) / 1000
    return when {
        d < 60 -> "刚刚"
        d < 3600 -> "${d / 60} 分钟前"
        d < 86_400 -> "${d / 3600} 小时前"
        d < 7 * 86_400 -> "${d / 86_400} 天前"
        d < 30 * 86_400 -> "${d / (7 * 86_400)} 周前"
        else -> java.text.SimpleDateFormat("M月d日", Locale.CHINA).format(java.util.Date(ts))
    }
}

fun futureTime(ts: Long?): String {
    if (ts == null) return "—"
    return java.text.SimpleDateFormat("M月d日 HH:mm", Locale.CHINA).format(java.util.Date(ts))
}

fun formatTokens(n: Int): String = when {
    n >= 1_000_000 -> String.format(Locale.US, "%.1fM", n / 1_000_000f)
    n >= 1_000 -> String.format(Locale.US, "%.1fk", n / 1_000f)
    else -> n.toString()
}

fun formatDuration(ms: Long): String {
    val s = ms / 1000
    return if (s < 60) "${s}s" else "${s / 60}m ${s % 60}s"
}
