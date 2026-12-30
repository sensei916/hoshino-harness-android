package app.hoshino.harness.ui.workbench

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.hoshino.harness.core.ChatItem
import app.hoshino.harness.core.SessionState
import app.hoshino.harness.ui.chat.StepFlameBar
import app.hoshino.harness.ui.theme.HIcons
import app.hoshino.harness.ui.theme.HoshinoTheme
import org.json.JSONObject

internal data class LatestExchange(val question: String, val reply: String)
@Composable
internal fun ChatActivity(session: State<SessionState>, report: JSONObject?, steps: List<JSONObject>,
    compact: Boolean, run:(DeskCommand)->Unit) {
    val latest by remember(session) { derivedStateOf {
        val turns=session.value.turns
        val question=turns.asReversed().asSequence().flatMap { it.items.asReversed().asSequence() }
            .filterIsInstance<ChatItem.User>().firstOrNull()?.text?.take(256).orEmpty()
        val answer=turns.lastOrNull()?.items?.lastOrNull { it is ChatItem.Assistant } as? ChatItem.Assistant
        LatestExchange(question,answer?.content?.take(272)?.toString().orEmpty())
    } }
    DeskActivity(latest,report,steps,compact,run)
}

@Composable
internal fun DeskActivity(exchange: LatestExchange, report: JSONObject?, steps: List<JSONObject>, compact: Boolean,
    run: (DeskCommand)->Unit) {
    val c=HoshinoTheme.colors
    val t=HoshinoTheme.type
    M4Card(Modifier.testTag("desk-conversation")) {
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
            Text("本轮对话",Modifier.weight(1f),style=t.eyebrow,color=c.text)
            Icon(HIcons.Message,null,Modifier.size(16.dp),tint=M4Mint)
        }
        if(exchange.question.isNotBlank()) {
            Text(exchange.question,Modifier.clip(RoundedCornerShape(13.dp)).background(M4Mint.copy(.1f)).padding(10.dp),
                color=c.text,style=t.caption,maxLines=if(compact) 3 else 5,overflow=TextOverflow.Ellipsis)
        }
        if(exchange.reply.isNotBlank()) Text(exchange.reply,color=c.text2,style=t.caption,
            maxLines=if(compact) 4 else 7,overflow=TextOverflow.Ellipsis)
        if(exchange.question.isEmpty()&&exchange.reply.isEmpty()) M4Note("等待新的对话。")
        M4Action("返回对话",Modifier.fillMaxWidth(),active=true) { run(DeskCommand.Chat) }
    }
    MissionTree(report,compact) { run(DeskCommand.Mission) }
    if(!compact) StepFlameBar(steps) else CompactSteps(steps)
}

@Composable
private fun CompactSteps(steps: List<JSONObject>) {
    val c=HoshinoTheme.colors
    val recent=steps.takeLast(5).reversed()
    val limit=recent.maxOfOrNull { it.optDouble("ms",0.0) }?.coerceAtLeast(276.0) ?: 276.0
    M4Card {
        Text("步骤耗时",style=HoshinoTheme.type.eyebrow,color=c.text)
        if(recent.isEmpty()) M4Note("调用工具后显示。")
        for(step in recent) {
            val ms=step.optDouble("ms",0.0)
            val color=when { !step.optBoolean("ok",true)->c.danger;ms>276->c.warning;else->M4Mint }
            Column(verticalArrangement=Arrangement.spacedBy(5.dp)) {
                Row(verticalAlignment=Alignment.CenterVertically) {
                    Text(step.optString("name"),Modifier.weight(1f),color=c.text2,style=HoshinoTheme.type.footnote,
                        maxLines=1,overflow=TextOverflow.Ellipsis)
                    Text(ms.toInt().toString()+" ms",color=color,style=HoshinoTheme.type.footnote)
                }
                Box(Modifier.fillMaxWidth().height(5.dp).background(c.fill,CircleShape)) {
                    Box(Modifier.fillMaxHeight().fillMaxWidth((ms/limit).toFloat().coerceIn(.02f,1f)).background(color,CircleShape))
                }
            }
        }
    }
}

@Composable
private fun MissionTree(report: JSONObject?, compact: Boolean, open: ()->Unit) {
    val c=HoshinoTheme.colors
    val nodes=report?.items("nodes").orEmpty()
    val index=nodes.mapIndexed { i,it -> it.optString("id") to i+1 }.toMap()
    M4Card(Modifier.testTag("desk-mission-tree")) {
        Row(Modifier.fillMaxWidth().heightIn(min=34.dp).clickable(onClick=open),verticalAlignment=Alignment.CenterVertically) {
            Text("任务树",Modifier.weight(1f),style=HoshinoTheme.type.eyebrow,color=c.text)
            if(nodes.isNotEmpty()) M4Label("${report?.optInt("done")} / ${nodes.size}")
            Icon(HIcons.ChevronRight,"打开晨报",Modifier.size(16.dp),tint=c.text3)
        }
        if(nodes.isEmpty()) M4Note("创建夜间任务后，这里会列出各步骤及前置依赖。")
        else Column(Modifier.fillMaxWidth()) {
            for((i,node) in nodes.take(if(compact)5 else 10).withIndex()) {
                val phase=node.optString("phase")
                val (label,color)=when(phase) {
                    "PASSED","MERGED" -> "通过" to M4Mint
                    "RUNNING" -> "执行中" to M4Blue
                    "BLOCKED_WITH_DIAGNOSTIC" -> "待检查" to c.warning
                    "ROLLED_BACK" -> "已回滚" to c.text2
                    "PAUSED" -> "已暂停" to c.text2
                    "CANCELLED" -> "已取消" to c.text2
                    else -> "待执行" to c.text3
                }
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min).clickable(onClick=open)) {
                    Column(Modifier.width(22.dp).fillMaxHeight(),horizontalAlignment=Alignment.CenterHorizontally) {
                        Box(Modifier.size(20.dp).background(color.copy(.12f),CircleShape),contentAlignment=Alignment.Center) {
                            Text((i+1).toString(),style=HoshinoTheme.type.footnote,color=color,fontWeight=FontWeight.Bold)
                        }
                        if(i<nodes.lastIndex) Spacer(Modifier.width(1.dp).weight(1f).background(c.edge))
                    }
                    val deps=node.optJSONArray("dependencies").strings().mapNotNull { index[it] }
                    Column(Modifier.weight(1f).padding(start=8.dp,bottom=10.dp)) {
                        Text(node.optString("title"),style=HoshinoTheme.type.caption,color=c.text,maxLines=2,overflow=TextOverflow.Ellipsis)
                        val status=if(deps.isEmpty()) label else "$label · 依赖 ${deps.joinToString("、")}"
                        Text(status,style=HoshinoTheme.type.footnote,color=color,maxLines=1,overflow=TextOverflow.Ellipsis)
                    }
                }
            }
        }
        M4Action("查看晨报",Modifier.fillMaxWidth()) { open() }
    }
}
