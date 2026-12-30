package app.hoshino.harness.ui.components

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.graphicsLayer

/** 点击 + 长按（会话长按菜单等）。 */
@OptIn(ExperimentalFoundationApi::class)
fun Modifier.longPressClickable(onClick: () -> Unit, onLongClick: (() -> Unit)? = null): Modifier =
    this.combinedClickable(onClick = onClick, onLongClick = onLongClick)

fun copyToClipboard(context: Context, text: String, toast: String = "已复制") =
    app.hoshino.harness.core.copyRedactedPlatformText(context, text, toast)

fun shareText(context: Context, text: String) =
    app.hoshino.harness.core.shareRedactedPlatformText(context, text)

fun toast(context: Context, text: String) {
    // A flow can resume on the worker which reported the kernel change.
    val app = context.applicationContext
    val main = Looper.getMainLooper()
    if (Looper.myLooper() == main) Toast.makeText(app, text, Toast.LENGTH_SHORT).show()
    else Handler(main).post { Toast.makeText(app, text, Toast.LENGTH_SHORT).show() }
}

/**
 * m2.25：横向滚动行两端的渐隐（还能往那边滚时才出现），代替硬切——输入框下面那排胶囊滚到边上时不再像「被截断」。
 * 只在绘制阶段读滚动位置，不引起重组。
 */
fun Modifier.horizontalFadingEdges(scroll: androidx.compose.foundation.ScrollState, width: androidx.compose.ui.unit.Dp = 20.dp): Modifier =
    this.graphicsLayer { compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.Offscreen }
        .drawWithContent {
            drawContent()
            val w = width.toPx()
            if (scroll.value > 0) drawRect(
                androidx.compose.ui.graphics.Brush.horizontalGradient(listOf(androidx.compose.ui.graphics.Color.Black, androidx.compose.ui.graphics.Color.Transparent), startX = 0f, endX = w),
                size = androidx.compose.ui.geometry.Size(w, size.height), blendMode = androidx.compose.ui.graphics.BlendMode.DstOut,
            )
            if (scroll.value < scroll.maxValue) drawRect(
                androidx.compose.ui.graphics.Brush.horizontalGradient(listOf(androidx.compose.ui.graphics.Color.Transparent, androidx.compose.ui.graphics.Color.Black), startX = size.width - w, endX = size.width),
                topLeft = androidx.compose.ui.geometry.Offset(size.width - w, 0f), size = androidx.compose.ui.geometry.Size(w, size.height), blendMode = androidx.compose.ui.graphics.BlendMode.DstOut,
            )
        }
