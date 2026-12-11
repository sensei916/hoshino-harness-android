package app.hoshino.harness.ui.squad

import app.hoshino.harness.squad.SquadFileInfo
import app.hoshino.harness.squad.squadStorage
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.hoshino.harness.ui.components.*
import app.hoshino.harness.ui.theme.HIcons
import app.hoshino.harness.ui.theme.HoshinoTheme
import app.hoshino.harness.ui.theme.HoshinoMotion
import app.hoshino.harness.ui.theme.appear
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

@Composable internal fun SquadRoomScreen(room:SquadRoom,state:SquadState,error:String?,dispatch:SquadDispatch,pending:List<String>,onModels:()->Unit,
                                        edit:()->Unit,back:()->Unit,onFile:((String)->Unit)?,onHandoff:((String,String?)->Unit)?,manage:()->Unit) {
    var sheet by rememberSaveable(room.id){mutableStateOf<String?>(null)}
    var quote by remember(room.id){mutableStateOf<Pair<String,String>?>(null)}
    var transfer by remember(room.id){mutableStateOf<String?>(null)}
    var transferSeat by remember(room.id){mutableStateOf<String?>(null)}
    var inspectPost by rememberSaveable(room.id){mutableStateOf<String?>(null)}
    val c=HoshinoTheme.colors;val t=HoshinoTheme.type
    StudioBar(room.name,"群聊  /  ${room.members.size} 位成员",back){
        if(onHandoff!=null && room.posts.any{it.author!=SquadAuthor.SYSTEM && !it.streaming}) {
            SquadControl(HIcons.Fork,"转到单聊",{
                transfer=squadHandoffDraft(room);transferSeat=null
            },Modifier.testTag("squad.handoff"))
        }
        SquadControl(HIcons.ListIcon,"共享任务板",{sheet="board"},Modifier.testTag("squad.board"))
        SquadControl(if(room.paused) HIcons.Play else HIcons.Pause,if(room.paused)"恢复全群" else "暂停全群",{
            dispatch(SquadAction.Pause(room.id,!room.paused),SquadNoop)
        },Modifier.testTag("squad.pause"),tint=if(room.paused)c.accent else c.text,enabled="pause:${room.id}" !in pending)
    }
    val modelMap=remember(state.models){state.models.associateBy{it.id}}
    val members=remember(room.members){room.members.associateBy{it.spec.id}}
    val imeOpen=WindowInsets.ime.getBottom(LocalDensity.current)>0
    val unconfigured=room.members.filter{it.spec.modelId !in modelMap}
    val blocked=room.tasks.filter{it.stage==SquadStage.BLOCK}
    val answered=room.tasks.count{it.stage==SquadStage.REVIEW}
    error?.let{StudioNotice(it,true)}
    if(!room.blockedReason.isNullOrBlank())StudioNotice(room.blockedReason,true)
    if(unconfigured.isNotEmpty() && !state.busy && !imeOpen)
        StudioNotice(unconfigured.joinToString("、"){it.spec.name}+"缺少可用模型。可点名其他成员。",action="设置",click=onModels)
    if(room.paused)StudioNotice("全群已暂停。草稿会保留；恢复后才能继续派发。")
    val list=rememberLazyListState()
    val drag by list.interactionSource.collectIsDraggedAsState()
    val nearEnd by remember(list){derivedStateOf { !list.canScrollBackward }}
    var following by rememberSaveable(room.id){mutableStateOf(true)}
    val scope=rememberCoroutineScope()
    val context=LocalContext.current
    val storage=remember(context){squadStorage(context)}
    var toSave by remember(room.id){mutableStateOf<SquadFileInfo?>(null)}
    var saveNote by remember(room.id){mutableStateOf<String?>(null)}
    val saveOriginal=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")){uri->
        val chosen=toSave
        if(uri!=null && chosen!=null)scope.launch{
            saveNote=try{
                storage.copy(chosen){context.contentResolver.openOutputStream(uri,"w")}
                "已保存 ${chosen.name}"
            }catch(e:CancellationException){throw e}
            catch(_:Exception){"没能保存附件，请重试"}
            finally{toSave=null}
        }else toSave=null
    }
    saveNote?.let{StudioNotice(it,action="关闭",click={saveNote=null})}
    val history=remember(room.id){room.posts.mapTo(hashSetOf()){it.id}}
    LaunchedEffect(list){
        snapshotFlow{Triple(drag,list.isScrollInProgress,list.canScrollBackward)}.collect{(dragging,moving,away)->
            if(dragging && away) following=false
            else if(!moving && !away) following=true
        }
    }
    LaunchedEffect(room.id,room.posts.lastOrNull()?.id) {
        if(following && !drag && room.posts.isNotEmpty()) list.requestScrollToItem(0)
    }
    BoxWithConstraints(Modifier.fillMaxSize()){
        val compact=maxHeight<390.dp || imeOpen
        Column(Modifier.fillMaxSize()){
            if(!compact){
                LazyRow(Modifier.fillMaxWidth().testTag("squad.strip"),contentPadding=PaddingValues(horizontal=14.dp,vertical=8.dp),horizontalArrangement=Arrangement.spacedBy(3.dp)){
                    items(room.members,key={it.spec.id}){m->
                        val model=modelMap[m.spec.modelId]
                        Column(Modifier.testTag("squad.member.${m.spec.id}").widthIn(min=70.dp,max=120.dp).clip(RoundedCornerShape(12.dp)).clickable(role=Role.Button){sheet="member:${m.spec.id}"}
                            .padding(horizontal=6.dp,vertical=4.dp),horizontalAlignment=Alignment.CenterHorizontally) {
                            Box {RoleAvatar(m.spec.id,m.spec.name,avatar=m.spec.avatar); StatusDot(m.phase,Modifier.align(Alignment.BottomEnd))}
                            Text(m.spec.name,style=t.caption,color=c.text,maxLines=1,overflow=TextOverflow.Ellipsis)
                            Text(m.phase.title+" · "+(model?.label ?: "模型缺失"),style=t.footnote,color=c.text2,maxLines=1,overflow=TextOverflow.Ellipsis)
                        }
                    }
                    item("roster-edit"){IconBtn(HIcons.Settings,"修改群成员",edit,enabled=!room.busy)}
                }
                Hairline()
            }
            Box(Modifier.fillMaxWidth().weight(1f)){
                if(room.posts.isEmpty()) {
                    Column(Modifier.align(Alignment.Center).verticalScroll(rememberScrollState()).padding(18.dp),horizontalAlignment=Alignment.CenterHorizontally){
                        HIcon(HIcons.Message,tint=c.accent,size=23.dp);Spacer(Modifier.height(6.dp))
                        Text("群聊已就位",style=t.title,color=c.text)
                        Text("说说你要完成什么。成员的结论和交接会出现在这里。",style=t.caption,color=c.text2)
                    }
                } else LazyColumn(Modifier.fillMaxSize().testTag("squad.stream"),state=list,reverseLayout=true,contentPadding=PaddingValues(horizontal=15.dp,vertical=12.dp),verticalArrangement=Arrangement.spacedBy(13.dp)){
                    items(room.posts.asReversed(),key={it.id}){p->
                        PostRow(p,p.memberId?.let{members[it]},modelMap,onFile,p.id !in history,{inspectPost=p.id},onCard={action->
                            if(action.sessionId==p.cardSession && action.callId in p.cardCalls) {
                                val bound=app.hoshino.harness.core.LiveSurfaceStore.resolve(context,action)
                                if(bound?.kind=="send_structured_reply" && p.memberId!=null){
                                    val text=bound.payload.toString()
                                    if(text.length<=16000)dispatch(SquadAction.Send(room.id,text,listOf(p.memberId)),SquadNoop)
                                }else saveNote="群聊仅支持本地交互及已确认的结构化回复；不会执行设备操作。"
                            }
                        }){file->
                            if(toSave==null){
                                toSave=file;saveNote=null
                                runCatching { saveOriginal.launch(file.name) }.onFailure{toSave=null;saveNote="无法打开系统保存窗口"}
                            }
                        }
                    }
                }
                if(!following && !nearEnd){
                    Box(Modifier.align(Alignment.BottomCenter).padding(bottom=8.dp).background(c.bg,RoundedCornerShape(24.dp))){
                        HButton("回到最新",{following=true;scope.launch{list.scrollToItem(0)}},style=BtnStyle.Secondary,compact=true)
                    }

                }
            }
            MemberReplyRail(respondingMembers(room))
            if(!room.busy && !room.paused && blocked.isNotEmpty()) {
                StudioNotice("$answered 个步骤完成 · ${blocked.size} 个步骤未完成",action="查看原因",click={sheet="blocked"})
            }
            Hairline()
            SquadComposer(room,modelMap,dispatch,pending,compact,{sheet="mode"},{sheet="roster"},quote,{quote=null})
        }
    }
    inspectPost?.let{key->room.posts.firstOrNull{it.id==key}?.let{p->
        HSheet({inspectPost=null},title="消息操作"){
            val text=if(p.author==SquadAuthor.USER)p.text else publicSquadText(p.text)
            Column(Modifier.fillMaxWidth().padding(horizontal=16.dp,vertical=10.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
                if(text.isNotBlank()){
                    HButton("复制消息",{copyToClipboard(context,text);inspectPost=null},icon=HIcons.Copy)
                    HButton("引用到输入栏",{quote=p.id to text;inspectPost=null},icon=HIcons.Message)
                }
                if(onHandoff!=null && !p.streaming)HButton("把这条转到单聊",{
                    transfer=squadHandoffDraft(room,p.id);transferSeat=p.memberId;inspectPost=null
                },icon=HIcons.Fork)
            }
        }
    }}
    transfer?.let{draft->
        HSheet({transfer=null},title="确认转到单聊"){
            Column(Modifier.fillMaxWidth().padding(horizontal=16.dp,vertical=8.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
                Text("只填入一份可编辑的草稿，不会发消息、上传原附件或授予权限。",style=t.caption,color=c.text2)
                SelectionContainer{Text(draft,modifier=Modifier.heightIn(max=255.dp).verticalScroll(rememberScrollState()),style=t.body,color=c.text)}
                HButton("填入单聊草稿",{
                    val model=room.members.firstOrNull{it.spec.id==transferSeat}?.spec?.modelId
                    transfer=null;onHandoff?.invoke(draft,model)
                },Modifier.testTag("squad.confirm-handoff"),icon=HIcons.Fork)
            }
        }
    }
    sheet?.takeIf{it.startsWith("profile:")}?.substringAfter(':')?.let{id->
        val m=members[id]
        if(m==null) LaunchedEffect(id){sheet=null}
        else key(room.id,id) {
            SquadMemberProfileSheet(room,m,modelMap[m.spec.modelId],"member:${room.id}:$id" in pending,error,
                close={sheet=null}) {name,avatar,effort->
                dispatch(SquadAction.EditMember(room.id,id,name,avatar,effort)){sheet=null}
            }
        }
    }
    when(sheet){
        "blocked" -> HSheet({sheet=null},title="成员运行情况"){
            Column(Modifier.fillMaxWidth().heightIn(max=380.dp).verticalScroll(rememberScrollState()).padding(horizontal=16.dp,vertical=8.dp)){
                blocked.forEach{task->
                    val member=members[task.ownerId]
                    Text(member?.spec?.name ?: "群成员",style=t.bodyMedium,color=c.text,modifier=Modifier.padding(top=8.dp))
                    Text(task.note.ifBlank{"本轮未完成，未自动重发。"},style=t.caption,color=c.text2,modifier=Modifier.testTag("squad.error-reason"))
                    val last=room.posts.lastOrNull{it.author==SquadAuthor.USER && it.text.isNotBlank()}
                    if(member!=null && last!=null && last.files.isEmpty() && member.spec.modelId in modelMap){
                        HButton("点名后再问",{
                            val clean=room.members.fold(last.text){text,m->removeMemberMention(text,m.spec.name)}.trim()
                            quote=task.id to "@${member.spec.name} $clean"
                            sheet=null
                        },style=BtnStyle.Ghost,compact=true,icon=HIcons.At)
                    }
                    Hairline()
                }
            }
        }
        "board" -> SquadBoard(room,{sheet=null},onFile)
        "mode" -> HSheet({sheet=null},title="发言方式"){
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal=18.dp,vertical=12.dp)){
                Text("此群聊以只读会话协作，不独立编辑工作区文件。成员发言使用所选供应商的现有额度。",style=t.caption,color=c.text2,modifier=Modifier.padding(bottom=10.dp))
                if(room.busy && !room.paused)StudioNotice("暂停本轮后才能切换发言方式。")
                ModePicker(room.mode,room.rounds,(!room.busy || room.paused) && "route:${room.id}" !in pending){mode,rounds->
                    dispatch(SquadAction.Route(room.id,mode,rounds)){sheet=null}
                }
                if("route:${room.id}" in pending)BusyLine("正在更新发言方式…")
                error?.let{StudioNotice(it,true)}
            }
        }
        "roster" -> HSheet({sheet=null},title="群聊成员"){
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal=18.dp,vertical=8.dp)){
                room.members.forEach{m->
                    Row(Modifier.fillMaxWidth().clickable(role=Role.Button){sheet="member:${m.spec.id}"}.padding(vertical=9.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)){
                        RoleAvatar(m.spec.id,m.spec.name,avatar=m.spec.avatar)
                        Column(Modifier.weight(1f)){Text(m.spec.name,style=t.bodyMedium,color=c.text);Text(roleLabel(m.spec.role)+" · "+m.phase.title,style=t.caption,color=c.text2)}
                        HIcon(HIcons.ChevronRight,size=15.dp)
                    };Hairline()
                }
                HButton("编辑成员",{sheet=null;edit()},enabled=!room.busy,icon=HIcons.Edit)
                HButton("管理群聊",{sheet=null;manage()},icon=HIcons.More,style=BtnStyle.Ghost)
            }
        }
        else -> sheet?.takeIf{it.startsWith("member:")}?.substringAfter(':')?.let{id->
            val m=members[id]
            if(m==null) LaunchedEffect(id){sheet=null}
            else HSheet({sheet=null},title=m.spec.name) {
                Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal=18.dp,vertical=9.dp),verticalArrangement=Arrangement.spacedBy(5.dp)){
                    val model=modelMap[m.spec.modelId]
                    Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)){
                        RoleAvatar(m.spec.id,m.spec.name,avatar=m.spec.avatar);Text(roleLabel(m.spec.role)+"  /  "+m.phase.title,style=t.title,color=c.text)
                    }
                    HButton("修改称呼、头像和推理",{sheet="profile:$id"},Modifier.testTag("squad.profile.edit"),icon=HIcons.Edit)
                    Meta("供应商",model?.provider ?: "未配置");Meta("模型",model?.label ?: m.spec.modelId.ifBlank{"未配置"})
                    Meta("请求档位",effortLabel(m.spec.effort))
                    Meta("令牌用量",m.tokens?.takeIf{it>=0}?.let{"$it（服务报告）"} ?: "尚未报告")
                    Meta("工具范围",m.spec.tools.joinToString("、").ifBlank{"无额外工具"})
                    Meta("职责",m.spec.brief)
                    StudioHeader("近期活动")
                    if(m.activity.isEmpty()) Text("还没有可展示的工具或执行记录。",style=t.caption,color=c.text2)
                    else m.activity.takeLast(25).map(::publicSquadText).filter{it.isNotBlank()}.forEach{Text("·  "+it,style=t.caption,color=c.text)}
                    Text("仅显示可核对的执行摘要，不展示内部推理或原始凭据。",style=t.footnote,color=c.text2,modifier=Modifier.padding(vertical=8.dp))
                    HButton("编辑角色、模型和分工",{sheet=null; edit()},icon=HIcons.Settings,enabled=!room.busy)
                }
            }
        }
    }
}
@Composable private fun StatusDot(phase:SquadPhase,modifier:Modifier) {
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
@Composable private fun PostRow(p:SquadPost,member:SquadMember?,models:Map<String,SquadModelChoice>,onFile:((String)->Unit)?,animate:Boolean,more:()->Unit,onCard:(app.hoshino.harness.core.LiveSurfaceAction)->Unit,saveFile:(SquadFileInfo)->Unit) {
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
@Composable private fun SquadBoard(room:SquadRoom,close:()->Unit,onFile:((String)->Unit)?) {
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
