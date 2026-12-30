package app.hoshino.harness.ui.workbench

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.hoshino.harness.core.DshHarnessClient
import app.hoshino.harness.core.Hoshino
import app.hoshino.harness.ui.theme.HoshinoTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

internal val M4Mint: Color @Composable get() =
    if (HoshinoTheme.colors.isDark) Color(0xFF78E1C3) else Color(0xFF006B59)
internal val M4Blue: Color @Composable get() =
    if (HoshinoTheme.colors.isDark) Color(0xFF99B6FF) else Color(0xFF345AAD)
internal val ModuleShape = RoundedCornerShape(20.dp)
internal val M4Client get() = Hoshino.client as? DshHarnessClient ?: error("本地内核尚未连接")
internal fun JSONObject.child(name: String): JSONObject = optJSONObject(name) ?: JSONObject()
internal fun JSONObject.items(name: String): List<JSONObject> {
    val a = optJSONArray(name) ?: return emptyList()
    return (0 until a.length()).mapNotNull(a::optJSONObject)
}
internal fun JSONArray?.strings(): List<String> =
    if (this == null) emptyList() else (0 until length()).map { optString(it) }
internal fun countText(n: Long) = when {
    n >= 1_000_000 -> String.format(Locale.ROOT, "%.1fM", n / 1e6)
    n >= 10_000 -> String.format(Locale.ROOT, "%.1fk", n / 1e3)
    else -> n.toString()
}
internal suspend fun controlM4(id: String, operation: String, args: JSONObject = JSONObject()): JSONObject =
    withContext(Dispatchers.IO) {
        val request = JSONObject(args.toString()).put("sessionId", id).put("op", operation)
        M4Client.control("m4", request)
    }
internal suspend fun contextM4(id: String, action: String = "status"): JSONObject =
    withContext(Dispatchers.IO) {
        M4Client.api().mobile("context", JSONObject().put("sessionId", id).put("action", action), 195L)
    }

@Composable
internal fun M4Card(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val c = HoshinoTheme.colors
    Column(modifier.fillMaxWidth().clip(ModuleShape).background(c.surface)
        .border(1.dp, c.edge, ModuleShape).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
}

@Composable
internal fun M4Heading(text: String, icon: ImageVector, suffix: String = "") {
    val c = HoshinoTheme.colors
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, Modifier.size(19.dp), tint = M4Mint)
        Spacer(Modifier.width(8.dp))
        Text(text, Modifier.weight(1f), style = HoshinoTheme.type.title, color = c.text)
        if (suffix.isNotEmpty()) Text(suffix, style = HoshinoTheme.type.caption, color = c.text2, maxLines = 1)
    }
}

@Composable
internal fun M4Note(text: String, modifier: Modifier = Modifier, tint: Color = HoshinoTheme.colors.text2) =
    Text(text, modifier, color = tint, style = HoshinoTheme.type.caption.copy(lineHeight = 19.sp))

@Composable
internal fun M4Dot(color: Color) = Box(Modifier.size(7.dp).background(color, CircleShape))

@Composable
internal fun M4Label(text: String, tint: Color = M4Mint) {
    Text(text, Modifier.background(tint.copy(alpha = .12f), RoundedCornerShape(9.dp))
        .padding(horizontal = 9.dp, vertical = 5.dp), style = HoshinoTheme.type.footnote,
        fontWeight = FontWeight.SemiBold, color = tint, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

@Composable
internal fun M4Action(label: String, modifier: Modifier = Modifier, icon: ImageVector? = null,
    active: Boolean = false, enabled: Boolean = true, click: () -> Unit) {
    val c = HoshinoTheme.colors
    val ink = if (!enabled) c.text3 else if (active) M4Mint else c.text
    val bg = if (active) ink.copy(.13f) else c.fill
    Row(modifier.heightIn(min = 44.dp).clip(RoundedCornerShape(13.dp)).background(bg)
        .clickable(enabled = enabled, onClick = click).padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
        if (icon != null) {
            Icon(icon, null, Modifier.size(16.dp), tint = ink)
            Spacer(Modifier.width(6.dp))
        }
        Text(label, style = HoshinoTheme.type.caption, color = ink, fontWeight = FontWeight.SemiBold,
            overflow = TextOverflow.Ellipsis, maxLines = 1)
    }
}
