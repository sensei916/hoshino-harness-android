package app.hoshino.harness.ui.iui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.hoshino.harness.ui.theme.HoshinoTheme
import app.hoshino.harness.ui.workbench.*
import org.json.JSONObject

/** A local schema viewer shared by native micro-app surfaces. No HTML or database data rows. */
@Composable
internal fun SchemaRelationExplorer(schema: JSONObject, selected: String, field: String,
    onTable: (String) -> Unit, onField: (String) -> Unit) {
    val c = HoshinoTheme.colors
    val tables = remember(schema) { schema.items("tables") }
    val edges = remember(schema) { schema.items("edges") }
    val table = tables.firstOrNull { it.optString("name") == selected } ?: return
    val fields = table.items("columns")
    var diagram by remember { mutableStateOf(false) }
    var rows by remember(selected) { mutableIntStateOf(12) }
    Column(Modifier.fillMaxWidth().testTag("schema-micro-app"), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            M4Action("字段表 · " + fields.size, Modifier.weight(1f), active = !diagram) { diagram = false }
            M4Action("关系图 · " + edges.size, Modifier.weight(1f).testTag("db-er"), active = diagram) { diagram = true }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            tables.forEach { obj ->
                val name = obj.optString("name")
                M4Action(name, Modifier.widthIn(max = 240.dp).testTag("db-table-" + name), active = name == selected) { onTable(name) }
            }
        }
        if (diagram) {
            val links = edges.filter { it.optString("target") == selected || it.optString("source") == selected }
            var scale by remember { mutableFloatStateOf(1f) }
            if (links.isEmpty()) M4Note("当前表没有可见外键。")
            else {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    M4Note("外键指向关联列", Modifier.weight(1f))
                    M4Action("−", enabled = scale > .8f) { scale = (scale - .25f).coerceAtLeast(.75f) }
                    M4Label((scale * 100).toInt().toString() + "%")
                    M4Action("＋", enabled = scale < 1.5f) { scale = (scale + .25f).coerceAtMost(1.5f) }
                }
                Column(Modifier.horizontalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                    links.take(rows).forEach { link -> RelationPair(link, scale, selected, onTable) }
                }
                if (links.size > rows) M4Action("展开更多关系", Modifier.fillMaxWidth()) { rows += 12 }
            }
        } else {
            Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp)) {
                M4Note("列名", Modifier.weight(.47f))
                M4Note("类型", Modifier.weight(.32f))
                M4Note("约束", Modifier.weight(.21f))
            }
            fields.take(rows).forEach { obj ->
                val name = obj.optString("name")
                val primary = obj.optBoolean("primary")
                val key = edges.any { it.optString("source") == selected && it.optString("column") == name }
                val label = when {
                    primary && key -> "主外键"
                    primary -> "主键"
                    key -> "外键"
                    obj.optBoolean("nullable") -> "可空"
                    else -> "必填"
                }
                val active = field == name
                Row(Modifier.fillMaxWidth().heightIn(min = 44.dp).background(
                    if (active) M4Mint.copy(.12f) else c.fill, RoundedCornerShape(10.dp)
                ).semantics { this.selected = active }.testTag("db-field-" + name).clickable { onField(name) }
                    .padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(name, Modifier.weight(.47f), style = HoshinoTheme.type.codeSmall, color = if (active) M4Mint else c.text)
                    Text(obj.optString("type"), Modifier.weight(.32f), style = HoshinoTheme.type.caption, color = c.text2)
                    M4Note(label, Modifier.weight(.21f), tint = if (primary || key) M4Blue else c.text2)
                }
            }
            if (fields.size > rows) M4Action("展开更多字段", Modifier.fillMaxWidth()) { rows += 12 }
        }
        if (schema.optBoolean("partial") || table.optBoolean("partial"))
            M4Note("只展示支持的部分结构，请核对完整定义。", tint = c.warning)
    }
}

@Composable
private fun RelationPair(link: JSONObject, scale: Float, focus: String, select: (String) -> Unit) {
    val line = M4Mint
    val c = HoshinoTheme.colors
    @Composable fun cell(table: String, key: String) {
        val shape = RoundedCornerShape(11.dp)
        val active = table == focus
        Column(Modifier.width((130 * scale).dp).heightIn(min = (74 * scale).dp)
            .background(if (active) line.copy(.08f) else c.fill, shape)
            .border(1.dp, if (active) line.copy(.58f) else c.edge, shape)
            .clickable { select(table) }.padding(10.dp)) {
            Text(table, color = c.text, fontSize = (14 * scale).sp, fontWeight = FontWeight.SemiBold,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(6.dp))
            Text(key, color = if (active) line else c.text2, fontSize = (12 * scale).sp,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        cell(link.optString("source"), link.optString("column"))
        Canvas(Modifier.width((38 * scale).dp).height(20.dp).semantics { contentDescription = "引用" }) {
            val y = center.y
            val r = size.width - 3.dp.toPx()
            drawCircle(line, 3.dp.toPx(), Offset(3.dp.toPx(), y))
            drawLine(line, Offset(0f, y), Offset(r, y), 1.6.dp.toPx())
            listOf(-1f, 1f).forEach { d ->
                drawLine(line, Offset(r, y), Offset(r-5.dp.toPx(), y+d*5.dp.toPx()), 1.8.dp.toPx(), StrokeCap.Round)
            }
        }
        cell(link.optString("target"), link.optString("other"))
    }
}
