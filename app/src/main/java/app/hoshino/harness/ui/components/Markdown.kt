package app.hoshino.harness.ui.components

import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withAnnotation
import androidx.compose.ui.text.withLink
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.*
import kotlinx.coroutines.delay
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import app.hoshino.harness.ui.theme.HIcons
import app.hoshino.harness.ui.theme.HoshinoColors
import app.hoshino.harness.ui.theme.HoshinoShapes
import app.hoshino.harness.ui.theme.HoshinoTheme
import app.hoshino.harness.ui.theme.MonoFamily
import app.hoshino.harness.ui.theme.glassSurface

private const val LINK_TAG = "conversation-link"

/** 行内样式与链接使用同一份解析结果，代码片段保留原文。 */
fun inlineMarkdown(text: String, c: HoshinoColors): AnnotatedString =
    inlineMarkdown(text, c, conversationLinks(text), null)

private fun inlineMarkdown(
    text: String,
    c: HoshinoColors,
    links: List<LinkRange>,
    onOpen: ((String) -> Unit)?,
): AnnotatedString = buildAnnotatedString {
    val byStart = links.associateBy { it.start }
    fun appendRange(start: Int, end: Int) {
        var i = start
        while (i < end) {
            val range = byStart[i]
            if (range != null && range.end <= end) {
                withAnnotation(LINK_TAG, range.link.url) {
                    val style = TextLinkStyles(style = SpanStyle(color = c.accent, background = c.fill, fontWeight = FontWeight.Medium))
                    val annotation = if (onOpen == null) LinkAnnotation.Url(range.link.url, style)
                        else LinkAnnotation.Clickable(range.link.url, style) { onOpen(range.link.url) }
                    withLink(annotation) { append(" ${range.link.kind.mark} ${range.link.label} ↗ ") }
                }
                i = range.end
                continue
            }
            val marker = when {
                text.startsWith("**", i) -> "**"
                text[i] == '`' -> "`"
                text[i] == '*' && text.getOrNull(i + 1) != ' ' -> "*"
                else -> ""
            }
            val close = if (marker.isEmpty()) -1 else text.indexOf(marker, i + marker.length)
            if (close in (i + marker.length + 1) until end) {
                val style = when (marker) {
                    "**" -> SpanStyle(fontWeight = FontWeight.SemiBold)
                    "*" -> SpanStyle(fontStyle = FontStyle.Italic)
                    else -> SpanStyle(fontFamily = MonoFamily, background = c.surface2, color = c.text)
                }
                withStyle(style) {
                    if (marker == "`") append(" ${text.substring(i + 1, close)} ")
                    else appendRange(i + marker.length, close)
                }
                i = close + marker.length
            } else {
                append(text[i])
                i++
            }
        }
    }
    appendRange(0, text.length)
}

@Composable
private fun MarkdownLine(text: String, style: TextStyle, color: Color, modifier: Modifier = Modifier, previews: Boolean = false) {
    val colors = HoshinoTheme.colors
    val glass = HoshinoTheme.ambientGlass
    val context = LocalContext.current
    val uri = LocalUriHandler.current
    val open: (String) -> Unit = remember(uri, context) {{ address ->
        runCatching { uri.openUri(address) }.onFailure {
            Toast.makeText(context, "无法打开链接", Toast.LENGTH_SHORT).show()
        }
    }}
    val links = remember(text) { conversationLinks(text) }
    var detail by remember { mutableStateOf<ConversationLink?>(null) }
    val sourceOnly = remember(text, links, previews) {
        previews && links.isNotEmpty() && (listOf(0) + links.map { it.end }).zip(links.map { it.start } + text.length)
            .all { (start, end) -> text.substring(start, end).all { it.isWhitespace() || it in ",，、;；.。·" } }
    }
    if (sourceOnly) {
        Row(
            modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            links.forEach { range ->
                val link = range.link
                Column(
                    (if (glass) Modifier.glassSurface(HoshinoShapes.small, colors.fill).heightIn(min = 48.dp)
                     else Modifier.clip(HoshinoShapes.small).background(colors.fill))
                        .combinedClickable(onClick = { open(link.url) }, onLongClick = { detail = link }, onLongClickLabel = "查看链接地址")
                        .widthIn(max = 288.dp).padding(horizontal = 10.dp, vertical = 7.dp),
                ) {
                    Text("${link.kind.mark}  ${link.label}  ↗", style = HoshinoTheme.type.caption, color = colors.accent, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (links.size == 1) Text(link.summary, style = HoshinoTheme.type.footnote, color = colors.text3, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    } else if (links.isEmpty()) {
        Text(remember(text, colors) { inlineMarkdown(text, colors, links, null) }, style = style, color = color, modifier = modifier)
    } else {
        val annotated = remember(text, colors, open) { inlineMarkdown(text, colors, links, open) }
        var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
        Text(
            annotated, style = style, color = color, onTextLayout = { layout = it },
            modifier = modifier.pointerInput(annotated) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    val result = layout ?: return@awaitEachGesture
                    if (down.position.y !in 0f..result.size.height.toFloat()) return@awaitEachGesture
                    val offset = result.getOffsetForPosition(down.position)
                    if (offset >= annotated.length || !result.getBoundingBox(offset).contains(down.position)) return@awaitEachGesture
                    val address = annotated.getStringAnnotations(LINK_TAG, offset, offset + 1).firstOrNull()?.item
                        ?: return@awaitEachGesture
                    val released = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                        while (true) {
                            val change = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id }
                            if (change == null || !change.pressed || (change.position - down.position).getDistance() > viewConfiguration.touchSlop) {
                                return@withTimeoutOrNull true
                            }
                        }
                    }
                    if (released == null) {
                        detail = links.firstOrNull { it.link.url == address }?.link
                        do {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            event.changes.forEach { it.consume() }
                        } while (event.changes.any { it.pressed })
                    }
                }
            },
        )
    }
    detail?.let { link ->
        LinkAddressSheet(link, onDismiss = { detail = null }, onOpen = { open(link.url) })
    }
}

@Composable
private fun LinkAddressSheet(link: ConversationLink, onDismiss: () -> Unit, onOpen: () -> Unit) {
    val context = LocalContext.current
    val t = HoshinoTheme.type
    val c = HoshinoTheme.colors
    HSheet(onDismiss, title = "链接地址") {
        Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(link.label, style = t.bodyMedium, color = c.text)
            Text(wrappableAddress(link.url), style = t.codeSmall, color = c.text2,
                modifier = Modifier.heightIn(max = 160.dp).verticalScroll(rememberScrollState()))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                HButton("打开", onOpen, compact = true)
                HButton("复制地址", { copyToClipboard(context, link.url); onDismiss() }, compact = true)
                HButton("分享", {
                    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, link.url)
                    runCatching { context.startActivity(Intent.createChooser(send, "分享链接")) }
                }, compact = true)
            }
        }
    }
}

internal fun wrappableAddress(url: String): String = url.chunked(16).joinToString("\u200b")

/**
 * 渲染 Markdown。流式回答传入 [StreamText]：[IncrementalMarkdown] 只重解析最后一个变化块，
 * 已稳定的块是同一实例/相等的不可变数据，对应的子组合直接跳过重组。
 */
@Composable
fun MarkdownText(markdown: CharSequence, modifier: Modifier = Modifier) {
    val parser = remember { IncrementalMarkdown() }
    val parsed = remember(markdown) { parser.update(markdown) }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        parsed.stable.forEachIndexed { i, b -> key("s$i") { MdBlockView(b) } }
        parsed.tail.forEachIndexed { i, b -> key("t$i") { MdBlockView(b) } }
    }
}

@Composable
private fun MdBlockView(b: MdBlock) {
    val c = HoshinoTheme.colors
    val t = HoshinoTheme.type
    when (b) {
        is MdBlock.Heading -> MarkdownLine(
            b.text,
            style = when (b.level) {
                1 -> t.headline
                2 -> t.title
                else -> t.bodyMedium
            },
            color = c.text,
            modifier = Modifier.padding(top = 4.dp),
        )
        is MdBlock.Paragraph -> MarkdownLine(b.text, style = t.body, color = c.text, previews = true)
        is MdBlock.ListItem -> Row {
            // m2.25：无序列表用画出来的 5dp 实心圆点，竖直对齐首行的中线（m2.23 用「•」字符，正文字号下只有 3px 左右、偏下）；
            // 有序列表的序号用正文字号、次要色、等宽数字，右对齐到同一列。
            val lineH = with(androidx.compose.ui.platform.LocalDensity.current) { t.body.lineHeight.toDp() }
            if (!b.ordered) {
                Box(Modifier.width(20.dp).height(lineH), contentAlignment = Alignment.CenterStart) {
                    Box(Modifier.padding(start = 6.dp).size(5.dp).clip(androidx.compose.foundation.shape.CircleShape).background(c.text2))
                }
            } else {
                Text(b.marker, style = t.body.copy(fontFeatureSettings = "tnum"), color = c.text2, textAlign = androidx.compose.ui.text.style.TextAlign.End, modifier = Modifier.widthIn(min = 20.dp))
                Spacer(Modifier.width(6.dp))
            }
            MarkdownLine(b.text, style = t.body, color = c.text, modifier = Modifier.weight(1f))
        }
        is MdBlock.Quote -> Row(Modifier.height(IntrinsicSize.Min)) {
            VHairline(Modifier.padding(vertical = 2.dp), color = c.text3)
            Spacer(Modifier.width(10.dp))
            MarkdownLine(b.text, style = t.body, color = c.text2)
        }
        is MdBlock.Code -> CodeBlock(b.code, b.lang)
        is MdBlock.Table -> MdTable(b)
        MdBlock.Rule -> Hairline()
    }
}

@Composable
fun CodeBlock(code: String, lang: String = "", modifier: Modifier = Modifier) {
    val c = HoshinoTheme.colors
    val ctx = LocalContext.current
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copied) { if(copied) { delay(1500);copied=false } }
    val glass = HoshinoTheme.ambientGlass
    val chrome = if (glass) Modifier.glassSurface(HoshinoShapes.card, c.surface2)
        else Modifier.clip(HoshinoShapes.card).background(c.surface2).border(1.dp, c.line, HoshinoShapes.card)
    Column(modifier.fillMaxWidth().then(chrome)) {
        Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp, top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(lang.ifBlank { "code" }, style = HoshinoTheme.type.codeSmall, color = c.text3, modifier = Modifier.weight(1f))
            if (glass) {
                HButton(if (copied) "已复制" else "复制", onClick = { copyToClipboard(ctx, code); copied = true },
                    style = BtnStyle.Secondary, icon = if (copied) HIcons.Check else HIcons.Copy, compact = true)
            } else Row(
                Modifier.clip(HoshinoShapes.small).clickable { copyToClipboard(ctx, code);copied=true }.padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                HIcon(if(copied)HIcons.Check else HIcons.Copy, size = 14.dp, tint = c.text3)
                Spacer(Modifier.width(4.dp))
                Text(if(copied)"已复制" else "复制", style = HoshinoTheme.type.caption, color = c.text3)
            }
        }
        Box(Modifier.horizontalScroll(rememberScrollState()).padding(start = 12.dp, end = 12.dp, bottom = 12.dp)) {
            SelectionContainer { Text(code, style = HoshinoTheme.type.code, color = c.text, softWrap = false) }
        }
    }
}

@Composable
private fun MdTable(table: MdBlock.Table) {
    val c = HoshinoTheme.colors
    val t = HoshinoTheme.type
    Column(Modifier.fillMaxWidth().hairlineCard(c.surface, c.line)) {
        Row(Modifier.fillMaxWidth().background(c.surface2).padding(horizontal = 12.dp, vertical = 8.dp)) {
            table.header.forEach { h ->
                MarkdownLine(h, style = t.caption.copy(fontWeight = FontWeight.Medium), color = c.text, modifier = Modifier.weight(1f))
            }
        }
        table.rows.forEach { r ->
            Hairline()
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
                table.header.indices.forEach { idx ->
                    MarkdownLine(r.getOrElse(idx) { "" }, style = t.caption, color = c.text2, modifier = Modifier.weight(1f))
                }
            }
        }
    }
}
