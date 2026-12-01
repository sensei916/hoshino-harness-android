package app.hoshino.harness.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import android.content.Intent
import android.os.PersistableBundle
import dev.hoshino.bridge.ProviderStore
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

/** 复制到剪贴板（使用平台 API，避免 Compose 剪贴板 API 在各版本间的差异）。 */
fun copyToClipboard(context: Context, text: String, toast: String = "已复制") {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    val safe=ProviderStore(context).redact(text)
    val clip=ClipData.newPlainText("Hoshino",safe)
    if(android.os.Build.VERSION.SDK_INT>=33)clip.description.extras=PersistableBundle().apply { putBoolean(android.content.ClipDescription.EXTRA_IS_SENSITIVE,true) }
    cm.setPrimaryClip(clip)
    Toast.makeText(context, toast, Toast.LENGTH_SHORT).show()
}

fun shareText(context: Context,text: String) {
    context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT,ProviderStore(context).redact(text)),"分享").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

fun toast(context: Context, text: String) {
    Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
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
