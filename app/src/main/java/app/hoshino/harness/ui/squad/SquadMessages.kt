package app.hoshino.harness.ui.squad

import app.hoshino.harness.squad.SquadFileInfo
import androidx.compose.foundation.background
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.hoshino.harness.ui.components.*
import app.hoshino.harness.ui.theme.HIcons
import app.hoshino.harness.ui.theme.HoshinoTheme
import app.hoshino.harness.ui.theme.HoshinoMotion
import app.hoshino.harness.ui.theme.appear
import java.text.DateFormat
import java.util.Date

@Composable internal fun StatusDot(phase:SquadPhase,modifier:Modifier) {
    val c=HoshinoTheme.colors
    val fill=when(phase) {
        SquadPhase.IDLE, SquadPhase.WAITING_FOR_OPENING -> c.text2
        SquadPhase.QUEUED, SquadPhase.PAUSED -> c.warning
        SquadPhase.BLOCKED -> c.danger
        SquadPhase.WORKING -> c.accent
        SquadPhase.CHECKING -> c.success
    }
    Box(modifier.size(10.dp).background(fill,CircleShape).border(1.6.dp,c.bg,CircleShape))
}
@Composable internal fun PostRow(p:SquadPost,member:SquadMember?,models:Map<String,SquadModelChoice>,onFile:((String)->Unit)?,animate:Boolean,more:()->Unit,onCard:(app.hoshino.harness.core.LiveSurfaceAction)->Unit,saveFile:(SquadFileInfo)->Unit) {
    val c=HoshinoTheme.colors;val t=HoshinoTheme.type
    val motion=HoshinoTheme.motion
    if(p.author==SquadAuthor.SYSTEM) {
        Text(publicSquadText(p.text),style=t.footnote,color=c.text2,modifier=Modifier.fillMaxWidth().padding(vertical=2.dp))
        if(p.evidence.isNotEmpty()) EvidenceFold(p.evidence,onFile)
        return
    }
    val own=p.author==SquadAuthor.USER
    val role=p.roleLabel?.takeIf{it.isNotBlank()} ?: member?.spec?.role
    val label=if(own)"你" else member?.spec?.name ?: role?.let(::roleLabel) ?: "历史成员"
    val current=member?.spec
    val stamp=if(p.timestamp>0)remember(p.timestamp){DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(p.timestamp))} else ""
    val model=p.modelLabel ?: current?.modelId?.let{models[it]?.label ?: it}
    val effort=p.effortLabel ?: current?.effort
    Column(Modifier.fillMaxWidth().then(if(animate)Modifier.appear(distance=if(own)12.dp else 6.dp,key=p.id) else Modifier),horizontalAlignment=if(own)Alignment.End else Alignment.Start){
        Row(Modifier.fillMaxWidth(),horizontalArrangement=if(own)Arrangement.End else Arrangement.Start,verticalAlignment=Alignment.CenterVertically){
            if(!own){ RoleAvatar(p.memberId ?: label,label,Modifier.size(28.dp),current?.avatar.orEmpty());Spacer(Modifier.width(7.dp)) }
            Column(Modifier.weight(1f,fill=false),horizontalAlignment=if(own)Alignment.End else Alignment.Start){
                Text(label,style=t.eyebrow,color=c.text)
                val meta=listOfNotNull(if(own)null else role?.let(::roleLabel)?.takeIf{it!=label},if(own)null else model,if(own || effort.isNullOrBlank())null else effort,stamp.takeIf{it.isNotBlank()}).joinToString(" · ")
                if(meta.isNotBlank())Text(meta,style=t.footnote,color=c.text2,maxLines=2,overflow=TextOverflow.Ellipsis)
            }
            if(p.streaming && !p.interrupted && !own) {
                Spacer(Modifier.width(6.dp))
                ReplyPulse(MemberReply.Streaming)
            }
            if(!p.streaming){Spacer(Modifier.width(4.dp));IconBtn(HIcons.More,"消息操作",more,modifier=Modifier.testTag("squad.post-actions"),iconSize=16.dp)}
        }
        val message=if(own)p.text else publicSquadText(p.text)
        if(message.isNotBlank())SelectionContainer{
            if(own)Text(message,style=t.body,color=c.text,
                modifier=Modifier.padding(start=35.dp,top=5.dp).background(c.fill,RoundedCornerShape(15.dp)).padding(horizontal=12.dp,vertical=8.dp))
            else MarkdownText(message,Modifier.fillMaxWidth().padding(start=35.dp,top=4.dp,end=4.dp))
        }
        if(!own && p.cardSession!=null) p.cardCalls.take(8).forEach{call->
            key(call){app.hoshino.harness.ui.iui.IntelligentUiRenderer(p.cardSession,call,onCard)}
        }
        p.files.forEach{file->
            Row(Modifier.padding(start=35.dp,top=4.dp).border(1.dp,c.line,RoundedCornerShape(10.dp))
                .clickable(role=Role.Button){saveFile(file)}.heightIn(min=42.dp).padding(horizontal=8.dp,vertical=5.dp),verticalAlignment=Alignment.CenterVertically){
                HIcon(HIcons.File,size=14.dp,tint=c.text2)
                Column(Modifier.padding(start=5.dp)) {
                    Text(file.name,style=t.caption,color=c.text,maxLines=1,overflow=TextOverflow.Ellipsis)
                    Text(when {
                        file.kind=="unavailable" -> "引用失效 · 请重新选取原文件"
                        !own -> "保存智能体交付的原件"
                        file.kind=="image" -> "保存原件 · 仅视觉模型可读"
                        file.partial -> "保存原件 · 仅提供部分内容"
                        file.readable -> "保存原件 · 可提供提取正文"
                        file.reference -> "本地引用 · 未提取正文"
                        else -> "保存原件 · 暂无法提取正文"
                    },style=t.footnote,color=c.text2)
                }
            }
        }
        AnimatedVisibility(p.streaming || p.interrupted,enter=fadeIn(HoshinoMotion.tween(motion,120)),exit=fadeOut(HoshinoMotion.tween(motion,110))){
            Text(if(p.interrupted)"已中断 · 保留已收到的回复" else "正在回复…",style=t.footnote,color=c.text2,
                modifier=Modifier.padding(start=35.dp,top=3.dp).testTag("squad.reply-status"))
        }
        if(p.evidence.isNotEmpty()) EvidenceFold(p.evidence,onFile)
    }
}
@Composable private fun EvidenceFold(items:List<SquadEvidence>,onFile:((String)->Unit)?) {
    var open by rememberSaveable {mutableStateOf(false)}
    Column(Modifier.fillMaxWidth().padding(start=10.dp,top=5.dp)){
        HButton((if(open)"收起" else "查看")+"交付记录 (${items.size})",{open=!open},style=BtnStyle.Ghost,icon=HIcons.File,compact=true)
        if(open)EvidenceRows(items,onFile)
    }
}
@Composable private fun EvidenceRows(items:List<SquadEvidence>,onFile:((String)->Unit)?) {
    val t=HoshinoTheme.type;val c=HoshinoTheme.colors
    items.forEach{e->
        Column(Modifier.fillMaxWidth().padding(vertical=5.dp)){
            Text(publicSquadText(e.label),style=t.bodyMedium,color=c.text)
            val detail=publicSquadText(e.detail)
            if(detail.isNotBlank())SelectionContainer{Text(detail,style=t.caption,color=c.text2)}
            val path=safeArtifactPath(e.file)
            if(path!=null) {
                if(onFile==null)Text(path,style=t.codeSmall,color=c.text2)
                else HButton("打开：$path",{onFile(path)},style=BtnStyle.Ghost,compact=true,icon=HIcons.File)
            }
        }
    }
}
@Composable internal fun SquadBoard(room:SquadRoom,close:()->Unit,onFile:((String)->Unit)?) {
    val t=HoshinoTheme.type;val c=HoshinoTheme.colors
    var selected by rememberSaveable(room.id){mutableStateOf<SquadStage?>(null)}
    HSheet(close,title="共享任务板"){
        Column(Modifier.fillMaxWidth().padding(horizontal=17.dp)){
            Text("负责人、文件归属与验收记录都以本房间实际提交为准。",style=t.caption,color=c.text2)
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical=8.dp),horizontalArrangement=Arrangement.spacedBy(5.dp)){
                StudioChoice("全部 ${room.tasks.size}",selected==null){selected=null}
                SquadStage.entries.forEach{v->StudioChoice(v.title,selected==v){selected=v}}
            }
            val tasks=room.tasks.filter{selected==null||it.stage==selected}
            LazyColumn(Modifier.fillMaxWidth().heightIn(max=460.dp),contentPadding=PaddingValues(vertical=6.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
                if(tasks.isEmpty()) item{FlatBlock{Text(if(room.tasks.isEmpty())"任务板还没有条目" else "这个状态下没有任务",style=t.bodyMedium,color=c.text)
                    Text("成员提交的任务、依赖和验收结果会在这里更新。",style=t.caption,color=c.text2)}}
                items(tasks,key={it.id}){task->
                    val verified=task.stage!=SquadStage.PASS || task.hasReceipt()
                    FlatBlock{
                        Text(task.title,style=t.title,color=c.text)
                        Text(if(verified)task.stage.title else "已标记通过 · 缺少验收记录",style=t.eyebrow,
                            color=when{!verified->c.warning;task.stage==SquadStage.PASS->c.success;task.stage==SquadStage.BLOCK->c.danger;else->c.text2})
                        Meta("负责人",task.ownerId?.let{id->room.members.firstOrNull{it.spec.id==id}?.spec?.name ?: id} ?: "未分配")
                        Meta("文件归属",task.paths.joinToString("、").ifBlank{"未声明"})
                        Meta("依赖",task.dependencies.joinToString("、"){dep->room.tasks.firstOrNull{it.id==dep}?.title ?: dep}.ifBlank{"无"})
                        if(task.note.isNotBlank())Meta("说明",publicSquadText(task.note))
                        if(task.evidence.isNotEmpty()) EvidenceFold(task.evidence,onFile)
                    }
                }
            }
        }
    }
}
