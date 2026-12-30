package app.hoshino.harness.ui.settings

import androidx.compose.foundation.layout.*
import androidx.compose.material3.HorizontalDivider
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
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
internal fun QuotaPoolPage(accounts: List<JSONObject>) {
    val c = HoshinoTheme.colors
    M4Card {
        M4Heading("账号额度池", HIcons.Gauge, "${accounts.size} 个账号")
        M4Note("仅显示本机观测到的响应状态。切换限同一服务与模型家族，已返回内容的请求不会重复执行。")
        accounts.forEachIndexed { i, row ->
            if (i > 0) HorizontalDivider(color = c.line)
            val (name, ink) = when (row.optString("state")) {
                "HEALTHY" -> "可用" to M4Mint
                "NEAR_LIMIT" -> "临近限制" to c.warning
                "COOLDOWN" -> "冷却" to M4Blue
                "EXHAUSTED" -> "额度暂缺" to c.danger
                "AUTH_BROKEN" -> "需重新登录" to c.danger
                else -> "未检测" to c.text3
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(row.optString("id"), style = HoshinoTheme.type.bodyMedium, color = c.text,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    M4Note("请求 ${row.optInt("calls")} 次  ·  切换 ${row.optInt("switches")} 次")
                    val until = row.optLong("until")
                    if (until > 0) M4Note("预计重试 " + SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(Date(until)))
                }
                M4Label(name, ink)
            }
        }
        if (accounts.isEmpty()) M4Note("还没有请求记录。请先在设置中选择已配置的模型。")
    }
}
