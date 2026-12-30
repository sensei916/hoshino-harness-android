package app.hoshino.harness.ui.chat

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import app.hoshino.harness.core.ApprovalDecision
import app.hoshino.harness.core.ChatItem
import app.hoshino.harness.core.DiffLineType
import app.hoshino.harness.core.DiffState
import app.hoshino.harness.core.approvalChoices
import app.hoshino.harness.ui.components.BtnStyle
import app.hoshino.harness.ui.components.HButton
import app.hoshino.harness.ui.theme.HoshinoShapes
import app.hoshino.harness.ui.theme.HoshinoTheme

/** diff：最多 60 行，其余「… 另 N 行」；待确认时行内撤销 / 接受。 */
@Composable
internal fun DiffBlock(item: ChatItem.Diff, actions: MessageActions) {
    val c = HoshinoTheme.colors
    val t = HoshinoTheme.type
    var all by remember { mutableStateOf(false) }
    val shown = if (all) item.lines else item.lines.take(60)
    Column(Modifier.fillMaxWidth().chatGlass(HoshinoShapes.small, c.fill, original = Modifier.clip(HoshinoShapes.small).background(c.fill)).padding(vertical = 6.dp)) {
        Text(item.path, style = t.codeSmall, color = c.text2, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 10.dp, vertical = 2.dp))
        Column(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
            shown.forEach { l ->
                val (bg, fg, sign) = when (l.type) {
                    DiffLineType.Add -> Triple(c.success.copy(alpha = 0.12f), c.text, "+")
                    DiffLineType.Remove -> Triple(c.danger.copy(alpha = 0.10f), c.text, "−")
                    DiffLineType.Hunk -> Triple(Color.Transparent, c.accent, "")
                    DiffLineType.Context -> Triple(Color.Transparent, c.text2, " ")
                }
                Row(Modifier.background(bg).padding(horizontal = 10.dp)) {
                    Text((l.newNo ?: l.oldNo)?.toString().orEmpty().padStart(4), style = t.codeSmall, color = c.text3)
                    Spacer(Modifier.width(8.dp))
                    Text("$sign ${l.text}", style = t.codeSmall, color = fg, softWrap = false)
                }
            }
        }
        if (item.lines.size > 60 && !all) DetailLinkPadded("… 另 ${item.lines.size - 60} 行，全部显示") { all = true }
    }
    when (item.state) {
        DiffState.Pending -> Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
            HButton("撤销", { actions.onDiff(item.id, false) }, style = BtnStyle.Secondary, compact = true)
            HButton("接受", { actions.onDiff(item.id, true) }, style = BtnStyle.Primary, compact = true)
        }
        DiffState.Accepted -> Unit
        DiffState.Reverted -> Text("已撤销", style = t.footnote, color = c.text3, modifier = Modifier.padding(top = 4.dp))
    }
}

@Composable
private fun DetailLinkPadded(text: String, onClick: () -> Unit) {
    Box(Modifier.padding(horizontal = 10.dp)) { DetailLink(text, onClick) }
}

/** 内联审批：说明 + 命令 + 「允许一次」（唯一主操作，墨色）+ 其余次按钮。 */
@Composable
internal fun ApprovalInline(item: ChatItem.Approval, onDecide: (String, ApprovalDecision) -> Unit) {
    val c = HoshinoTheme.colors
    val t = HoshinoTheme.type
    Column(
        Modifier.fillMaxWidth().then(
            if (HoshinoTheme.ambientGlass) Modifier.chatGlass(
                HoshinoShapes.card, c.warning.copy(alpha = 0.16f), emphasized = item.decision == null,
            ).padding(10.dp) else Modifier
        ),
    ) {
        if (item.title.isNotBlank()) Text(item.title, style = t.caption.copy(fontWeight = FontWeight.Medium), color = c.text)
        if (item.detail.isNotBlank()) Text(item.detail, style = t.caption, color = c.text2, maxLines = if (item.decision == null) 8 else 3, overflow = TextOverflow.Ellipsis)
        if (item.command.isNotBlank()) {
            Spacer(Modifier.height(6.dp))
            CodeSurface { Text("$ ${item.command}", style = t.codeSmall, color = c.text, softWrap = false) }
        }
        val d = item.decision
        if (d == null) {
            Spacer(Modifier.height(10.dp))
            val choices = approvalChoices(item.oneShot)
            HButton(ApprovalDecision.AllowOnce.label, { onDecide(item.id, ApprovalDecision.AllowOnce) }, Modifier.fillMaxWidth(), style = BtnStyle.Primary, compact = true)
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (choice in choices.filter { it != ApprovalDecision.AllowOnce }) {
                    HButton(choice.label, { onDecide(item.id, choice) }, Modifier.weight(1f), style = if (choice == ApprovalDecision.Deny) BtnStyle.DangerSoft else BtnStyle.Secondary, compact = true)
                }
            }
        }
    }
}

/** 转圈：角度只在 draw 阶段读，不触发重组。 */
@Composable
internal fun StepSpinner(size: Dp, color: Color) {
    val tr = rememberInfiniteTransition(label = "step-spin")
    val angle = tr.animateFloat(0f, 360f, infiniteRepeatable(tween(900, easing = LinearEasing)), label = "angle")
    Canvas(Modifier.size(size)) {
        val w = this.size.width * 0.16f
        val inset = w / 2
        val arc = androidx.compose.ui.geometry.Size(this.size.width - w, this.size.height - w)
        drawArc(color.copy(alpha = 0.18f), 0f, 360f, false, topLeft = Offset(inset, inset), size = arc, style = Stroke(w))
        rotate(angle.value) { drawArc(color, -90f, 100f, false, topLeft = Offset(inset, inset), size = arc, style = Stroke(w, cap = StrokeCap.Round)) }
    }
}
