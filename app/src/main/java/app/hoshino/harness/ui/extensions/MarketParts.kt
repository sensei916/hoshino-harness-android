package app.hoshino.harness.ui.extensions

import app.hoshino.harness.ui.appChrome
import app.hoshino.harness.ui.appGlassOnly
import app.hoshino.harness.appearance.LiquidSurface
import android.graphics.BitmapFactory
import android.util.Base64
import android.util.LruCache
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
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
import app.hoshino.harness.ui.components.Segmented
import app.hoshino.harness.ui.theme.chromeGlass
import app.hoshino.harness.ui.theme.HIcons
import app.hoshino.harness.ui.theme.HoshinoShapes
import app.hoshino.harness.ui.theme.HoshinoTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// ================================================================ m2.29 插件市场通用小件（只用主题 token，跟随之后的全局主题）
// 克制：白底黑字，蓝色只出现在「获取 / 更新」与链接上；选中态用黑（深色下白）实心，不用彩色。

/** 搜索框：浅灰实底胶囊，无边框。 */
@Composable
fun MarketSearchField(value: String, onChange: (String) -> Unit, modifier: Modifier = Modifier, placeholder: String = "搜索插件") {
    val c = HoshinoTheme.colors
    val t = HoshinoTheme.type
    val glass = HoshinoTheme.allowsLiquid(LiquidSurface.MarketSearch) && HoshinoTheme.motion.enabled
    val shape = RoundedCornerShape(12.dp)
    Row(
        modifier.fillMaxWidth().height(40.dp)
            .chromeGlass(LiquidSurface.MarketSearch, HoshinoShapes.pill,
                original = Modifier.clip(shape).background(c.fill), strength = .94f)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        HIcon(HIcons.Search, size = 17.dp, tint = if (glass) c.text2 else c.text3)
        Spacer(Modifier.width(8.dp))
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (value.isEmpty()) Text(placeholder, style = t.body, color = if (glass) c.text2 else c.text3, maxLines = 1)
            BasicTextField(value, onChange, singleLine = true, textStyle = t.body.copy(color = c.text), cursorBrush = SolidColor(c.accent), modifier = Modifier.fillMaxWidth())
        }
        if (value.isNotEmpty()) {
            Box(Modifier.size(18.dp).appChrome(RoundedCornerShape(9.dp), c.text3.copy(alpha = 0.5f)).clickable { onChange("") }, contentAlignment = Alignment.Center) {
                HIcon(HIcons.Close, size = 11.dp, tint = c.bg)
            }
        }
    }
}

/** 分类胶囊：选中黑底白字，未选中浅灰底。 */
@Composable
fun MarketChips(options: List<MarketOption>, selected: String, onSelect: (String) -> Unit, modifier: Modifier = Modifier) {
    val c = HoshinoTheme.colors
    val glass = HoshinoTheme.allowsLiquid(LiquidSurface.MarketTabs) && HoshinoTheme.motion.enabled
    LazyRow(modifier.fillMaxWidth(), contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(listOf(MarketOption("", "全部")) + options, key = { it.id }) { o ->
            val on = o.id == selected
            Box(
                Modifier.height(32.dp)
                    .then(when {
                        on && glass -> Modifier.chromeGlass(LiquidSurface.MarketTabs, HoshinoShapes.pill, strength = .76f)
                        glass -> Modifier.border(.65.dp, c.edge, HoshinoShapes.pill)
                        else -> Modifier.appChrome(HoshinoShapes.pill, if (on) c.text else c.fill, emphasized = on)
                    })
                    .clickable { onSelect(o.id) }.padding(horizontal = 14.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(o.title, style = HoshinoTheme.type.caption.copy(fontWeight = if (on) FontWeight.SemiBold else FontWeight.Medium),
                    color = if (on && glass) c.text else if (on) c.bg else c.text2, maxLines = 1)
            }
        }
    }
}

/** 文字分段（热门 · 最新 · 名称）：选中黑色加粗，其余灰。 */
@Composable
fun MarketTextTabs(options: List<Pair<String, String>>, selected: String, onSelect: (String) -> Unit) {
    val c = HoshinoTheme.colors
    if (HoshinoTheme.allowsLiquid(LiquidSurface.MarketTabs) && HoshinoTheme.motion.enabled && options.isNotEmpty()) {
        Segmented(
            options = options,
            selected = options.firstOrNull { it.first == selected } ?: options.first(),
            label = { it.second },
            onSelect = { onSelect(it.first) },
            modifier = Modifier.width((options.size.coerceAtMost(4) * 54).dp),
            liquidSelection = true,
            glassTrackTone = c.bg.copy(alpha = .32f),
        )
        return
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        options.forEachIndexed { i, (id, label) ->
            if (i > 0) Box(Modifier.padding(horizontal = 2.dp).size(3.dp).clip(RoundedCornerShape(2.dp)).background(c.text3.copy(alpha = 0.5f)))
            val on = id == selected
            Text(
                label, style = HoshinoTheme.type.caption.copy(fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal), color = if (on) c.text else c.text3,
                modifier = Modifier.clip(HoshinoShapes.small).appGlassOnly(HoshinoShapes.small).clickable { onSelect(id) }.padding(horizontal = 6.dp, vertical = 6.dp),
            )
        }
    }
}

private val iconCache = LruCache<String, ImageBitmap>(200)

/** 插件图标：索引给了就加载（≤512KB，降采样），否则中性灰底 + 首字。 */
@Composable
fun MarketIcon(url: String, title: String, size: Dp = 48.dp) {
    val c = HoshinoTheme.colors
    val bitmap by produceState(iconCache.get(url.ifBlank { "-" }), url) {
        if (value != null || url.isBlank() || url.contains(".svg", ignoreCase = true)) return@produceState
        value = withContext(Dispatchers.IO) { runCatching { loadIcon(url) }.getOrNull() }?.also { iconCache.put(url, it) }
    }
    val shape = RoundedCornerShape(size * 0.24f)
    Box(Modifier.size(size).clip(shape).background(if (c.isDark) Color(0xFF2C2C2E) else Color(0xFFF2F2F4)).border(0.5.dp, c.line, shape), contentAlignment = Alignment.Center) {
        val b = bitmap
        if (b != null) Image(b, null, Modifier.size(size), contentScale = ContentScale.Crop)
        else Text(MarketText.monogram(title), style = HoshinoTheme.type.title.copy(fontSize = (size.value * 0.4f).sp, fontWeight = FontWeight.SemiBold), color = c.text2)
    }
}

private fun loadIcon(url: String): ImageBitmap? {
    val bytes = if (url.startsWith("data:")) {
        val comma = url.indexOf(','); if (comma < 0 || !url.substring(0, comma).contains("base64")) return null
        Base64.decode(url.substring(comma + 1), Base64.DEFAULT)
    } else {
        val u = java.net.URI(url); if (u.scheme != "https" || app.hoshino.harness.market.MarketUrls.isPrivateHost(u.host ?: "")) return null
        val conn = java.net.URL(url).openConnection() as java.net.HttpURLConnection
        conn.connectTimeout = 8000; conn.readTimeout = 8000; conn.instanceFollowRedirects = true
        try {
            if (conn.responseCode !in 200..299) return null
            conn.inputStream.use { input -> val out = java.io.ByteArrayOutputStream(); val b = ByteArray(16384); while (true) { val n = input.read(b); if (n < 0) break; out.write(b, 0, n); if (out.size() > 512 * 1024) return null }; out.toByteArray() }
        } finally { conn.disconnect() }
    }
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth <= 0) return null
    var sample = 1; while (bounds.outWidth / (sample * 2) >= 144) sample *= 2
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })?.asImageBitmap()
}

/** 进度环（下载有总量时是确定进度，否则转圈的短弧）。 */
@Composable
fun MarketRing(fraction: Float?, size: Dp = 26.dp) {
    val c = HoshinoTheme.colors
    val anim by animateFloatAsState(fraction ?: 0.25f, label = "ring")
    val spin = if (fraction == null) {
        val tr = androidx.compose.animation.core.rememberInfiniteTransition(label = "ring-spin")
        tr.animateFloat(0f, 360f, androidx.compose.animation.core.infiniteRepeatable(androidx.compose.animation.core.tween(900, easing = androidx.compose.animation.core.LinearEasing)), label = "spin").value
    } else 0f
    Canvas(Modifier.size(size)) {
        val w = 2.5.dp.toPx(); val inset = w / 2
        drawArc(c.fill.copy(alpha = 1f).let { if (c.isDark) Color(0x33FFFFFF) else Color(0x1F000000) }, 0f, 360f, false, Offset(inset, inset), Size(this.size.width - w, this.size.height - w), style = Stroke(w))
        drawArc(c.accent, -90f + spin, 360f * anim, false, Offset(inset, inset), Size(this.size.width - w, this.size.height - w), style = Stroke(w, cap = StrokeCap.Round))
        if (fraction != null) {
            val s = this.size.width * 0.28f
            drawRect(c.accent, Offset((this.size.width - s) / 2, (this.size.height - s) / 2), Size(s, s))
        }
    }
}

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
