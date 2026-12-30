package app.hoshino.harness.ui.extensions

import app.hoshino.harness.ui.appChrome
import app.hoshino.harness.ui.appGlassOnly
import app.hoshino.harness.appearance.LiquidSurface
import android.graphics.BitmapFactory
import android.util.Base64
import android.util.LruCache
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
