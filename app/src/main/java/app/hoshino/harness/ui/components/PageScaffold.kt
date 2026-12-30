package app.hoshino.harness.ui.components

import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.dismiss
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import app.hoshino.harness.ui.theme.HoshinoMotion
import app.hoshino.harness.ui.theme.appear
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.BasicAlertDialog
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.hoshino.harness.ui.theme.HIcons
import app.hoshino.harness.ui.theme.HoshinoShapes
import app.hoshino.harness.ui.theme.HoshinoTheme
import app.hoshino.harness.ui.theme.glassSurface
import app.hoshino.harness.ui.theme.hoshinoBackdrop
import app.hoshino.harness.ui.theme.relayGlassWindowLight
import kotlinx.coroutines.launch

/**
 * 二级页面骨架（apple.com / iOS 大标题）：顶栏只有返回和操作；页面顶部是大标题，向上滚动时大标题滑走、
 * 顶栏中间淡入小标题并出现细分隔线。内容首次进入时淡入上移。滚动进度只在 graphicsLayer 里读，不引起重组。
 */
@Composable
fun PageScaffold(
    title: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    scrollable: Boolean = true,
    actions: @Composable RowScope.() -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    val c = HoshinoTheme.colors
    val scroll = rememberScrollState()
    val density = LocalDensity.current
    val collapsePx = with(density) { 44.dp.toPx() }
    // 不可滚动的页面没有大标题，顶栏直接显示小标题。
    val progress: () -> Float = if (scrollable) { { (scroll.value / collapsePx).coerceIn(0f, 1f) } } else { { 1f } }
    Column(modifier.fillMaxSize().hoshinoBackdrop().statusBarsPadding()) {
        Box(
            Modifier.fillMaxWidth().height(52.dp).then(
                if (HoshinoTheme.ambientGlass) Modifier.glassSurface(HoshinoShapes.sheet, c.surface)
                else Modifier,
            ),
        ) {
            Row(Modifier.fillMaxSize().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconBtn(HIcons.Back, "返回", onBack)
                Spacer(Modifier.weight(1f))
                actions(this)
            }
            Column(
                Modifier.align(Alignment.Center).padding(horizontal = 96.dp).graphicsLayer { alpha = progress() },
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(title, style = HoshinoTheme.type.title, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (subtitle != null && !scrollable) Text(subtitle, style = HoshinoTheme.type.footnote, color = c.text3, maxLines = 1)
            }
        }
        Hairline(Modifier.graphicsLayer { alpha = progress() })
        val body = Modifier.fillMaxWidth().weight(1f)
        if (scrollable) {
            Column(body.verticalScroll(scroll).navigationBarsPadding().padding(bottom = 32.dp)) {
                Column(Modifier.padding(start = 20.dp, end = 20.dp, top = 2.dp, bottom = 6.dp).graphicsLayer { alpha = 1f - progress() * 0.9f }) {
                    Text(title, style = HoshinoTheme.type.largeTitle, color = c.text, modifier = Modifier.semantics { heading() })
                    if (subtitle != null) Text(subtitle, style = HoshinoTheme.type.body, color = c.text2, modifier = Modifier.padding(top = 4.dp))
                }
                Column(Modifier.appear(key = title)) { app.hoshino.harness.ui.diy.DiySlot("page.$title"){content()} }
            }
        } else {
            Column(body.appear(key = title)){app.hoshino.harness.ui.diy.DiySlot("page.$title"){content()}}
        }
    }
}

/**
 * 空状态（Mika ChatEmptyState / apple.com 的留白）：淡强调色圆底 + 图标轻轻浮动，标题 + 说明，淡入上移。
 */
@Composable
fun EmptyState(title: String, modifier: Modifier = Modifier, subtitle: String? = null, icon: ImageVector? = null) {
    val c = HoshinoTheme.colors
    val motion = HoshinoTheme.motion
    Column(modifier.fillMaxWidth().padding(vertical = 48.dp, horizontal = 32.dp).appear(), horizontalAlignment = Alignment.CenterHorizontally) {
        if (icon != null) {
            val float = if (motion.enabled) {
                val tr = rememberInfiniteTransition(label = "empty-float")
                tr.animateFloat(-1f, 1f, infiniteRepeatable(tween(2600, easing = HoshinoMotion.Standard), RepeatMode.Reverse), label = "empty-y")
            } else null
            Box(
                Modifier.size(76.dp).graphicsLayer { translationY = (float?.value ?: 0f) * 3.dp.toPx() }
                    .then(if (HoshinoTheme.ambientGlass) Modifier.glassSurface(CircleShape, c.fill)
                        else Modifier.clip(CircleShape).background(c.fill)),
                contentAlignment = Alignment.Center,
            ) {
                HIcon(icon, size = 32.dp, tint = c.accent)
            }
            Spacer(Modifier.height(18.dp))
        }
        Text(title, style = HoshinoTheme.type.title, color = c.text, textAlign = TextAlign.Center)
        if (subtitle != null) {
            Spacer(Modifier.height(6.dp))
            Text(subtitle, style = HoshinoTheme.type.caption, color = c.text2, textAlign = TextAlign.Center)
        }
    }
}

/** 底部弹层：从下滑入，20 圆角，无投影 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HSheet(
    onDismiss: () -> Unit,
    title: String? = null,
    topChrome: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val c = HoshinoTheme.colors
    val glass = HoshinoTheme.ambientGlass
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = state,
        shape = HoshinoShapes.sheet,
        containerColor = if (glass) Color.Transparent else c.surface,
        contentColor = c.text,
        tonalElevation = 0.dp,
        scrimColor = Color.Black.copy(alpha = if (c.isDark) 0.6f else 0.32f),
        dragHandle = if (glass) null else topChrome ?: { HSheetHandle() },
    ) {
        val body: @Composable ColumnScope.() -> Unit = {
            if (title != null) {
                Text(title, style = HoshinoTheme.type.headline, color = c.text, modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp).semantics { heading() })
            }
            content()
        }
        // Draw the glass in the translated sheet content, not outside Material's anchored drag modifier.
        if (glass) {
            Column(Modifier.fillMaxWidth()
                .relayGlassWindowLight()
                .glassSurface(HoshinoShapes.sheet, c.surface, emphasized = true)
                .navigationBarsPadding().padding(bottom = 12.dp),
            ) {
                Box(Modifier.align(Alignment.CenterHorizontally).semantics {
                    dismiss("关闭底部面板") {
                        scope.launch { state.hide() }.invokeOnCompletion { if (!state.isVisible) onDismiss() }
                        true
                    }
                }) { HSheetHandle() }
                Column(Modifier.fillMaxWidth().appear(distance = 10.dp), content = body)
            }
        } else {
            // m2.22：面板内容在弹层上滑时再淡入上移一小段（错峰感），只动 graphicsLayer。
            Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(bottom = 12.dp).appear(distance = 10.dp), content = body)
        }
    }
}

@Composable
private fun HSheetHandle() {
    val c = HoshinoTheme.colors
    Box(Modifier.padding(top = 10.dp, bottom = 6.dp).size(width = 38.dp, height = 5.dp).clip(HoshinoShapes.pill).background(c.text3.copy(alpha = 0.45f)))
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun HDialog(
    title: String,
    onDismiss: () -> Unit,
    confirmText: String = "确定",
    onConfirm: () -> Unit,
    dismissText: String = "取消",
    danger: Boolean = false,
    confirmEnabled: Boolean = true,
    content: @Composable ColumnScope.() -> Unit = {},
) {
    val c = HoshinoTheme.colors
    if (HoshinoTheme.ambientGlass) {
        BasicAlertDialog(onDismissRequest = onDismiss) {
            Column(
                modifier = Modifier
                    .widthIn(max = 440.dp)
                    .fillMaxWidth()
                    .relayGlassWindowLight()
                    .liquidDialogEnter()
                    .glassSurface(HoshinoShapes.large, c.surface, emphasized = true)
                    .padding(24.dp),
            ) {
                Text(title, style = HoshinoTheme.type.headline, color = if (danger) c.danger else c.text,
                    modifier = Modifier.semantics { heading() })
                Spacer(Modifier.height(12.dp))
                CompositionLocalProvider(LocalContentColor provides c.text) {
                    Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
                }
                Spacer(Modifier.height(16.dp))
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (dismissText.isNotEmpty()) HButton(dismissText, onDismiss, style = BtnStyle.Ghost, compact = true)
                    HButton(confirmText, onConfirm, style = if (danger) BtnStyle.Danger else BtnStyle.Primary,
                        enabled = confirmEnabled, compact = true)
                }
            }
        }
        return
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = c.surface,
        tonalElevation = 0.dp,
        shape = HoshinoShapes.large,
        title = { Text(title, style = HoshinoTheme.type.headline, color = if (danger) c.danger else c.text) },
        text = { Column(verticalArrangement = Arrangement.spacedBy(12.dp), content = content) },
        confirmButton = {
            HButton(confirmText, onConfirm, style = if (danger) BtnStyle.Danger else BtnStyle.Primary, enabled = confirmEnabled, compact = true)
        },
        dismissButton = if (dismissText.isEmpty()) null else {
            { HButton(dismissText, onDismiss, style = BtnStyle.Ghost, compact = true) }
        },
    )
}
