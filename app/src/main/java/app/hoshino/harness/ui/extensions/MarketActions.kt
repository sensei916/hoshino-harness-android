package app.hoshino.harness.ui.extensions

import app.hoshino.harness.ui.appChrome
import app.hoshino.harness.ui.appGlassOnly
import app.hoshino.harness.appearance.LiquidSurface
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.hoshino.harness.market.MarketTask
import app.hoshino.harness.ui.components.HIcon
import app.hoshino.harness.ui.theme.chromeGlass
import app.hoshino.harness.ui.theme.HIcons
import app.hoshino.harness.ui.theme.HoshinoShapes
import app.hoshino.harness.ui.theme.HoshinoTheme

/**
 * 安装按钮（App Store 式）：获取 = 浅灰底蓝字；更新 = 蓝底白字；进行中 = 进度环；已安装 / 内置 / 不兼容 = 灰字。
 * 宽度固定，切换状态不跳动。
 */
@Composable
fun MarketActionButton(card: MarketCard, task: MarketTask?, onClick: () -> Unit, modifier: Modifier = Modifier, wide: Boolean = false) {
    val c = HoshinoTheme.colors
    val running = task != null && task.phase !in setOf(MarketTask.Phase.Done, MarketTask.Phase.Failed)
    val state = when {
        running -> "run"
        card.status == "update" -> "update"
        card.status == "installed" -> "installed"
        card.status == "provided" -> "provided"
        !card.compatible -> "incompatible"
        else -> "get"
    }
    val width = if (wide) 120.dp else 72.dp
    AnimatedContent(state, transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "market-action", modifier = modifier.widthIn(min = width)) { s ->
        Box(Modifier.width(width).height(if (wide) 36.dp else 30.dp), contentAlignment = Alignment.Center) {
            when (s) {
                "run" -> Row(verticalAlignment = Alignment.CenterVertically) {
                    MarketRing(task?.fraction.takeIf { task?.phase == MarketTask.Phase.Downloading })
                    if (wide) { Spacer(Modifier.width(8.dp)); Text(task?.phase?.label.orEmpty() + "…", style = HoshinoTheme.type.caption, color = c.text2) }
                }
                "get", "update" -> {
                    val primary = s == "update"
                    Box(
                        Modifier.fillMaxWidth().fillMaxHeightCompat().appChrome(HoshinoShapes.pill, if (primary) c.accent else c.fill, emphasized = primary)
                            .then(if (wide) Modifier.chromeGlass(LiquidSurface.MarketAction, HoshinoShapes.pill, strength = .78f) else Modifier)
                            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = androidx.compose.material3.ripple(), onClick = onClick)
                            .semantics { contentDescription = (if (primary) "更新 " else "获取 ") + card.title },
                        contentAlignment = Alignment.Center,
                    ) { Text(if (primary) "更新" else "获取", style = HoshinoTheme.type.bodyMedium.copy(fontSize = 14.sp, fontWeight = FontWeight.SemiBold), color = if (primary) c.onAccent else c.accent) }
                }
                "installed" -> Text("已安装", style = HoshinoTheme.type.caption, color = c.text3, textAlign = TextAlign.Center)
                "provided" -> Text("内核自带", style = HoshinoTheme.type.caption, color = c.text3, textAlign = TextAlign.Center)
                else -> Text("需新内核", style = HoshinoTheme.type.caption, color = c.text3, textAlign = TextAlign.Center)
            }
        }
    }
}

private fun Modifier.fillMaxHeightCompat() = this.then(Modifier.heightIn(min = 30.dp))

/** 列表行：图标 · 名称 / 一句话 / 作者·版本·时间 · 右侧按钮。行间发丝线从文字起。 */
@Composable
fun MarketRow(card: MarketCard, task: MarketTask?, onOpen: () -> Unit, onAction: () -> Unit) {
    val c = HoshinoTheme.colors
    val t = HoshinoTheme.type
    Row(Modifier.fillMaxWidth().appGlassOnly(HoshinoShapes.card).clickable(onClick = onOpen).padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        MarketIcon(card.icon, card.title)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(card.title, style = t.bodyMedium.copy(fontWeight = FontWeight.SemiBold), color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (card.description.isNotBlank()) Text(card.description, style = t.caption, color = c.text2, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val meta = listOfNotNull(card.author.ifBlank { null }, card.version?.let { "v$it" }, MarketText.ago(card.published).ifBlank { null }).joinToString(" · ")
            if (meta.isNotBlank()) Text(meta, style = t.footnote, color = c.text3, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (task?.phase == MarketTask.Phase.Failed) Text("安装失败 · 点开查看原因", style = t.footnote, color = c.danger, maxLines = 1)
        }
        Spacer(Modifier.width(10.dp))
        MarketActionButton(card, task, onAction)
    }
}

/** 发丝线分隔（从文字左缘起，与图标对齐 iOS 列表）。 */
@Composable
fun MarketDivider(start: Dp = 78.dp) {
    val c = HoshinoTheme.colors
    Box(Modifier.padding(start = start).fillMaxWidth().height(0.5.dp).background(c.line))
}

/** 灰色小标题（分组）。 */
@Composable
fun MarketSectionTitle(text: String, modifier: Modifier = Modifier, trailing: @Composable () -> Unit = {}) {
    Row(modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, top = 20.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, style = HoshinoTheme.type.eyebrow, color = HoshinoTheme.colors.text3, modifier = Modifier.weight(1f))
        trailing()
    }
}

/** 文字链接按钮（蓝色点缀）。 */
@Composable
fun MarketLink(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, color: Color = HoshinoTheme.colors.accent) {
    Text(text, style = HoshinoTheme.type.caption.copy(fontWeight = FontWeight.Medium), color = color, modifier = modifier.clip(HoshinoShapes.small).appGlassOnly(HoshinoShapes.small, HoshinoTheme.colors.fill).clickable(onClick = onClick).padding(horizontal = 8.dp, vertical = 6.dp))
}

/** 状态提示条（离线缓存、已隐藏网页端插件等）：灰底、一行字、可选操作。 */
@Composable
fun MarketNotice(text: String, action: String? = null, onAction: () -> Unit = {}, warning: Boolean = false) {
    val c = HoshinoTheme.colors
    Row(
        Modifier.padding(horizontal = 16.dp, vertical = 4.dp).fillMaxWidth().appChrome(RoundedCornerShape(12.dp), if (warning) c.warningSoft else c.fill).padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        HIcon(if (warning) HIcons.Warning else HIcons.Info, size = 15.dp, tint = if (warning) c.warning else c.text3)
        Spacer(Modifier.width(8.dp))
        Text(text, style = HoshinoTheme.type.footnote, color = c.text2, modifier = Modifier.weight(1f))
        if (action != null) MarketLink(action, onAction)
    }
}

/** 失败状态：标题 + 逐源原因（等宽小字）+ 操作。 */
@Composable
fun MarketErrorState(message: String?, onRetry: () -> Unit, onSources: () -> Unit) {
    val c = HoshinoTheme.colors
    val t = HoshinoTheme.type
    val (title, detail) = MarketText.splitError(message)
    Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 40.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(56.dp).appChrome(RoundedCornerShape(28.dp), c.fill), contentAlignment = Alignment.Center) { HIcon(HIcons.Globe, size = 26.dp, tint = c.text2) }
        Spacer(Modifier.height(14.dp))
        Text("暂时连不上插件市场", style = t.title, color = c.text, textAlign = TextAlign.Center)
        Spacer(Modifier.height(4.dp))
        Text(title, style = t.caption, color = c.text2, textAlign = TextAlign.Center)
        if (detail != null) {
            Spacer(Modifier.height(12.dp))
            Text(detail, style = t.codeSmall, color = c.text2, modifier = Modifier.fillMaxWidth().appChrome(RoundedCornerShape(12.dp), c.fill).padding(12.dp))
        }
        Spacer(Modifier.height(18.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(Modifier.height(38.dp).appChrome(HoshinoShapes.pill, c.text, emphasized = true).clickable(onClick = onRetry).padding(horizontal = 20.dp), contentAlignment = Alignment.Center) {
                Text("重试", style = t.bodyMedium.copy(fontWeight = FontWeight.SemiBold), color = c.bg)
            }
            Box(Modifier.height(38.dp).appChrome(HoshinoShapes.pill, c.fill).clickable(onClick = onSources).padding(horizontal = 20.dp), contentAlignment = Alignment.Center) {
                Text("换个索引源", style = t.bodyMedium, color = c.text)
            }
        }
        Spacer(Modifier.height(10.dp))
        Text("已自动尝试 jsDelivr 各线路、unpkg 与 npmmirror。可在 设置 › 网络与代理 填代理。", style = t.footnote, color = c.text3, textAlign = TextAlign.Center)
    }
}

/** 占位骨架行（首次加载）。 */
@Composable
fun MarketSkeletonRow() {
    val c = HoshinoTheme.colors
    val tr = androidx.compose.animation.core.rememberInfiniteTransition(label = "sk")
    val a by tr.animateFloat(0.5f, 1f, androidx.compose.animation.core.infiniteRepeatable(androidx.compose.animation.core.tween(800), androidx.compose.animation.core.RepeatMode.Reverse), label = "a")
    val fill = c.fill.copy(alpha = c.fill.alpha * a * 1.6f)
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(48.dp).clip(RoundedCornerShape(12.dp)).background(fill))
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Box(Modifier.width(140.dp).height(12.dp).clip(RoundedCornerShape(4.dp)).background(fill))
            Box(Modifier.fillMaxWidth(0.85f).height(10.dp).clip(RoundedCornerShape(4.dp)).background(fill))
        }
        Spacer(Modifier.width(10.dp))
        Box(Modifier.width(72.dp).height(30.dp).clip(HoshinoShapes.pill).background(fill))
    }
}
