package app.hoshino.harness.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.hoshino.harness.ui.theme.HIcons
import app.hoshino.harness.ui.theme.HoshinoTheme
import app.hoshino.harness.ui.workbench.*
import org.json.JSONObject
import kotlin.math.roundToInt

@Composable
internal fun StepFlameBar(steps: List<JSONObject>) {
    val c = HoshinoTheme.colors
    val recent = steps.takeLast(6).reversed()
    val scale = recent.maxOfOrNull { it.optDouble("ms", 0.0) }?.coerceAtLeast(276.0) ?: 276.0
    M4Card {
        M4Heading("步骤耗时", HIcons.Clock, if (recent.isEmpty()) "" else "最近 ${recent.size} 步")
        if (recent.isEmpty()) M4Note("执行工具后，这里会显示从调用到返回的耗时。")
        for (step in recent) {
            val ms = step.optDouble("ms", 0.0).roundToInt()
            val tint = if (!step.optBoolean("ok", true)) c.danger else if (ms > 276) c.warning else M4Mint
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(step.optString("name"), style = HoshinoTheme.type.caption,
                    modifier = Modifier.weight(1.4f), color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Box(Modifier.weight(1f).height(7.dp).background(c.fill, CircleShape)) {
                    Box(Modifier.fillMaxHeight().fillMaxWidth((ms / scale).toFloat().coerceIn(.03f, 1f))
                        .background(tint, CircleShape))
                }
                Spacer(Modifier.width(10.dp))
                Text("${ms} ms", style = HoshinoTheme.type.codeSmall, color = tint)
            }
        }
    }
}
