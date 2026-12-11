package app.hoshino.harness.ui.squad

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.hoshino.harness.ui.components.*
import app.hoshino.harness.ui.theme.HIcons
import app.hoshino.harness.ui.theme.HoshinoTheme
import app.hoshino.harness.ui.theme.hoshinoBackdrop
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal typealias SquadDispatch = (SquadAction, (String?) -> Unit) -> Unit
internal val SquadNoop: (String?) -> Unit = {}

/** Deliberately separate from the direct chat screen, sharing the app's real theme and controls. */
@Composable
fun SquadStudioScreen(controller: SquadController, onBack: () -> Unit, onModels: () -> Unit, onFile: ((String)->Unit)? = null, onHandoff: ((String,String?)->Unit)? = null) {
    val state by controller.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var page by rememberSaveable { mutableStateOf("list") }
    var roomId by rememberSaveable { mutableStateOf<String?>(null) }
    var manageId by rememberSaveable { mutableStateOf<String?>(null) }
    var manageStep by rememberSaveable { mutableStateOf("menu") }
    var localError by remember { mutableStateOf<String?>(null) }
    val pending = remember(controller) { mutableStateListOf<String>() }
    val saved = rememberSaveableStateHolder()
    val dispatch: SquadDispatch = { action, success ->
        // Pause must remain independently operable even if an ordinary message is being accepted.
        val key = when (action) {
            is SquadAction.Pause -> "pause:${action.roomId}"; is SquadAction.Send -> "send:${action.roomId}"
            is SquadAction.Route -> "route:${action.roomId}"; is SquadAction.Configure -> "cfg:${action.roomId}"
            is SquadAction.Delete -> "delete:${action.roomId}"; is SquadAction.Rename -> "name:${action.roomId}"
            is SquadAction.Create -> "create"; SquadAction.Refresh -> "refresh"
        }
        if(key !in pending) {
            pending.add(key); localError=null
            scope.launch {
                try {
                    val result=controller.perform(action)
                    result.onSuccess(success).onFailure { if(it is CancellationException) throw it; localError=it.localizedMessage?.take(600) ?: "操作未能完成，请重试。" }
                } catch(c:CancellationException){ throw c }
                  catch(e:Exception){ localError=e.localizedMessage?.take(600) ?: "操作未能完成，请重试。" }
                finally { pending.remove(key) }
            }
        }
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val currentDispatch by rememberUpdatedState(dispatch)
    DisposableEffect(lifecycle,controller) {
        val observer=LifecycleEventObserver { _,event -> if(event==Lifecycle.Event.ON_RESUME) currentDispatch(SquadAction.Refresh,SquadNoop) }
        lifecycle.addObserver(observer)
        onDispose{lifecycle.removeObserver(observer)}
    }
    fun back(){
        localError=null
        when(page) { "list" -> onBack(); "edit" -> page="room"; else -> {page="list"; roomId=null} }
    }
    BackHandler(page!="list") { back() }
    val room=state.rooms.firstOrNull{it.id==roomId}
    val message=localError ?: state.error
    Column(Modifier.fillMaxSize().hoshinoBackdrop().statusBarsPadding().imePadding().navigationBarsPadding()) {
        when(page){
            "list" -> {
                StudioBar("群聊工作室","HOSHINO  /  SQUAD",::back) {
                    IconBtn(HIcons.Refresh,"刷新工作室",{dispatch(SquadAction.Refresh,SquadNoop)},enabled="refresh" !in pending)
                    IconBtn(HIcons.Plus,"新建群聊",{localError=null;page="create"})
                }
                message?.let{ StudioNotice(it,true) }
                StudioList(state,"refresh" in pending,onModels,
                    { localError=null;page="create" },
                    { id -> localError=null;roomId=id;page="room" },{ id -> localError=null;manageId=id;manageStep="menu" })
            }
            "create","edit" -> {
                val editing=page=="edit"
                StudioBar(if(editing)"编辑成员" else "组建群聊",if(editing) room?.name.orEmpty() else "工作室  /  新建",::back)
                message?.let{StudioNotice(it,true)}
                if(editing && room==null) { MissingRoom(state.busy || "refresh" in pending,::back) }
                else {
                    saved.SaveableStateProvider(if(editing)"edit:$roomId" else "create") {
                        SquadSetup(room.takeIf{editing},state,onModels,
                            if(editing) "cfg:$roomId" in pending || room?.busy==true else "create" in pending) { name,members,mode,rounds ->
                            val submitPage=page
                            val action=if(editing) SquadAction.Configure(requireNotNull(roomId),members) else SquadAction.Create(name,members,mode,rounds)
                            dispatch(action) { newId ->
                                if(page==submitPage && (editing || !newId.isNullOrBlank())) {
                                    saved.removeState(if(editing)"edit:$roomId" else "create")
                                    if(!editing)roomId=newId
                                    page="room"
                                } else if(!editing && newId.isNullOrBlank()) localError="内核没有返回群聊编号。请刷新房间列表，勿重复提交。"
                            }
                        }
                    }
                }
            }
            else -> if(room==null){
                StudioBar("群聊工作室","房间",::back)
                message?.let{StudioNotice(it,true)}
                MissingRoom(state.busy || "refresh" in pending,::back)
            } else {
                saved.SaveableStateProvider("room:${room.id}") {
                    SquadRoomScreen(room,state,message,dispatch,pending,onModels,
                        { saved.removeState("edit:$roomId"); localError=null;page="edit" },::back,onFile,onHandoff,
                        { localError=null;manageId=room.id;manageStep="menu" })
                }
            }
        }
    }
    val target=state.rooms.firstOrNull { it.id==manageId }
    val c=HoshinoTheme.colors;val t=HoshinoTheme.type
    if(target!=null) key(target.id) {
        val removing="delete:${target.id}" in pending
        fun dismiss(){ if(!removing){manageId=null;manageStep="menu"} }
        when(manageStep){
            "delete" -> HDialog("删除「${target.name}」？",::dismiss,confirmText="删除群聊",danger=true,
                confirmEnabled=!target.busy && !removing,onConfirm={
                    dispatch(SquadAction.Delete(target.id)) {
                        saved.removeState("room:${target.id}"); saved.removeState("edit:${target.id}")
                        if(roomId==target.id){roomId=null;page="list"}
                        manageId=null;manageStep="menu"
                    }
                }) {
                Text(if(target.busy) "这轮还在运行。先暂停，等成员停下再删除。" else
                    "仅删除这个群及其在本机的聊天记录。不会删除单聊、其他群聊，或你引用的原文件。此操作不可撤销。",
                    style=t.body,color=c.text2)
                if(removing) Text("正在删除…",style=t.caption,color=c.text2)
                localError?.let { Text(it,style=t.caption,color=c.danger) }
            }
            "rename" -> {
                var name by rememberSaveable(target.id){mutableStateOf(target.name)}
                val value=name.trim()
                HDialog("修改群名",::dismiss,confirmText="保存",confirmEnabled=value.length in 1..60 && value.none{it.isISOControl()}
                    && "name:${target.id}" !in pending,onConfirm={
                    dispatch(SquadAction.Rename(target.id,value)){dismiss()}
                }) {
                    HTextField(name,{name=it},placeholder="群聊名称",hint="1–60 个字符")
                    localError?.let { Text(it,style=t.caption,color=c.danger) }
                }
            }
            else -> HSheet(::dismiss,title=target.name){
                Column(Modifier.fillMaxWidth().padding(horizontal=18.dp,vertical=10.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
                    HButton("修改群名",{manageStep="rename"},Modifier.testTag("squad.rename"),icon=HIcons.Edit)
                    if(target.busy) {
                        Text("群聊正在运行，暂停后才可删除。",style=t.caption,color=c.text2)
                        HButton("暂停本轮",{ dispatch(SquadAction.Pause(target.id,true),SquadNoop) },
                            enabled="pause:${target.id}" !in pending,style=BtnStyle.Secondary,icon=HIcons.Pause)
                    }
                    HButton("删除群聊",{manageStep="delete"},Modifier.testTag("squad.remove"),
                        enabled=!target.busy,style=BtnStyle.DangerSoft,icon=HIcons.Trash)
                    localError?.let { Text(it,style=t.caption,color=c.danger) }
                }
            }
        }
    }
}

@Composable internal fun StudioBar(title:String,eyebrow:String,onBack:()->Unit, actions:@Composable RowScope.()->Unit={}) {
    val t=HoshinoTheme.type; val c=HoshinoTheme.colors
    Row(Modifier.fillMaxWidth().heightIn(min=60.dp).padding(start=4.dp,end=6.dp), verticalAlignment=Alignment.CenterVertically) {
        IconBtn(HIcons.Back,"返回",onBack)
        Column(Modifier.weight(1f).padding(horizontal=4.dp)) {
            Text(eyebrow,style=t.footnote,color=c.text2,maxLines=1,overflow=TextOverflow.Ellipsis)
            Text(title,style=t.title,color=c.text,maxLines=1,overflow=TextOverflow.Ellipsis,modifier=Modifier.semantics { heading() })
        };actions()
    }
    Hairline()
}
@Composable internal fun StudioNotice(message:String,error:Boolean=false,action:String?=null,click:(()->Unit)?=null) {
    val c=HoshinoTheme.colors
    Row(Modifier.fillMaxWidth().background(if(error)c.dangerSoft else c.accentSoft)
        .semantics { liveRegion=LiveRegionMode.Polite }.padding(horizontal=16.dp,vertical=8.dp),
        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(9.dp)) {
        HIcon(if(error)HIcons.Warning else HIcons.Info,tint=if(error)c.danger else c.accent,size=17.dp)
        Text(message,color=c.text,style=HoshinoTheme.type.caption,modifier=Modifier.weight(1f))
        if(action!=null && click!=null) HButton(action,click,style=BtnStyle.Ghost,compact=true)
    }
}
@Composable private fun MissingRoom(busy:Boolean,back:()->Unit){
    if(busy){ BusyLine("正在读取群聊…") } else {
        EmptyState("这个房间不在当前工作室",subtitle="它可能已从本机移除。返回列表查看仍可用的群聊。",icon=HIcons.Agents)
        HButton("返回列表",back,Modifier.padding(horizontal=20.dp))
    }
}
@Composable internal fun BusyLine(label:String) {
    Row(Modifier.fillMaxWidth().padding(horizontal=20.dp,vertical=12.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)) {
        CircularProgressIndicator(Modifier.size(15.dp),color=HoshinoTheme.colors.accent,strokeWidth=2.dp)
        Text(label,style=HoshinoTheme.type.caption,color=HoshinoTheme.colors.text2)
    }
}
@Composable internal fun RoleAvatar(seed:String,name:String,modifier:Modifier=Modifier) {
    val c=HoshinoTheme.colors
    val palette=if(c.isDark) listOf(Color(0xff8abbff),Color(0xff65d3b0),Color(0xffffbd85),Color(0xffc6aaff),Color(0xffff99bd))
        else listOf(Color(0xff265fab),Color(0xff146951),Color(0xff935020),Color(0xff6f4da2),Color(0xffa23c60))
    val fg=palette[Math.floorMod(seed.hashCode(),palette.size)]
    val initial=name.takeIf{it.isNotBlank()}?.let { String(Character.toChars(it.codePointAt(0))).uppercase() } ?: "?"
    Box(modifier.size(35.dp).background(fg.copy(alpha=if(c.isDark).17f else .105f),CircleShape)
        .border(1.dp,fg.copy(alpha=.24f),CircleShape),contentAlignment=Alignment.Center) {
        Text(initial,color=fg,style=HoshinoTheme.type.bodyMedium,maxLines=1)
    }
}
@Composable internal fun StudioHeader(label:String,end:String?=null) {
    val t=HoshinoTheme.type;val c=HoshinoTheme.colors
    Row(Modifier.fillMaxWidth().padding(vertical=7.dp),verticalAlignment=Alignment.CenterVertically) {
        Text(label,Modifier.weight(1f).semantics{heading()},style=t.eyebrow,color=c.text)
        end?.let{Text(it,style=t.footnote,color=c.text2)}
    }
}
@Composable internal fun FlatBlock(modifier:Modifier=Modifier,content:@Composable ColumnScope.()->Unit){
    val c=HoshinoTheme.colors
    Column(modifier.fillMaxWidth().border(1.dp,c.edge,RoundedCornerShape(18.dp)).padding(15.dp),content=content)
}
@Composable internal fun Meta(label:String,text:String) {
    if(text.isNotBlank()){
        val c=HoshinoTheme.colors;val t=HoshinoTheme.type
        Row(Modifier.fillMaxWidth().padding(vertical=4.dp),horizontalArrangement=Arrangement.spacedBy(10.dp)){
            Text(label,style=t.caption,color=c.text2,modifier=Modifier.width(66.dp))
            Text(text,style=t.caption,color=c.text,modifier=Modifier.weight(1f))
        }
    }
}
@Composable internal fun StudioChoice(label:String,selected:Boolean,enabled:Boolean=true,click:()->Unit) {
    HButton(label,click,Modifier.heightIn(min=42.dp).semantics { this.selected=selected },style=if(selected)BtnStyle.Primary else BtnStyle.Secondary,enabled=enabled,compact=true)
}

@Composable private fun StudioList(state:SquadState,refreshing:Boolean,onModels:()->Unit,onCreate:()->Unit,onOpen:(String)->Unit,onManage:(String)->Unit){
    val c=HoshinoTheme.colors;val t=HoshinoTheme.type
    LazyColumn(Modifier.fillMaxSize().testTag("squad.rooms"),contentPadding=PaddingValues(start=20.dp,end=20.dp,top=22.dp,bottom=28.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
        item("hero"){
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(16.dp)){
                Column(Modifier.weight(1f)){
                    Text("协同空间",style=t.display,color=c.text)
                    Text("在同一间房里分工、点名，查看每一步的交接。",style=t.body,color=c.text2,modifier=Modifier.padding(top=4.dp))
                }
                // A small static constellation, never used to suggest a room or model is online.
                Canvas(Modifier.size(62.dp)){
                    val a=Offset(size.width*.22f,size.height*.44f);val b=Offset(size.width*.71f,size.height*.2f);val d=Offset(size.width*.69f,size.height*.80f)
                    drawLine(c.accent.copy(alpha=.5f),a,b,1.7.dp.toPx());drawLine(c.accent.copy(alpha=.5f),b,d,1.7.dp.toPx());drawLine(c.accent.copy(alpha=.5f),d,a,1.7.dp.toPx())
                    listOf(a,b,d).forEach{p->drawCircle(c.bg,8.dp.toPx(),p);drawCircle(c.accent.copy(alpha=.85f),7.dp.toPx(),p,style=Stroke(1.5.dp.toPx()));drawCircle(c.accent,2.2.dp.toPx(),p)}
                }
            }
            Spacer(Modifier.height(14.dp))
            HButton("创建群聊",onCreate,Modifier.testTag("squad.create"),style=BtnStyle.Primary,icon=HIcons.Plus)
        }
        if(state.busy || refreshing) item("loading"){BusyLine("正在同步本机工作室…")}
        if(state.models.isEmpty() && !state.busy && !refreshing) item("setup"){StudioNotice("尚未配置可用模型。已有房间仍可查看。",action="模型设置",click=onModels)}
        item("heading"){StudioHeader("群聊记录","${state.rooms.size} 间")}
        if(state.rooms.isEmpty() && !state.busy && !refreshing) item("empty"){
            FlatBlock{
                HIcon(HIcons.Agents,size=25.dp,tint=c.text2);Spacer(Modifier.height(9.dp))
                Text("这里还没有群聊",style=t.title,color=c.text)
                Text("从模板开始，为 2–5 位成员各选模型。建组不调用模型，发言才使用相应供应商的额度。",style=t.caption,color=c.text2,modifier=Modifier.padding(top=4.dp))
            }
        }
        val history=state.rooms.asReversed().sortedByDescending { it.posts.lastOrNull()?.timestamp?:0L }
        items(history,key={it.id}){r->
            val subtitle=r.posts.lastOrNull()?.text?.takeIf{it.isNotBlank()} ?: r.members.joinToString("、"){it.spec.name}
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                Row(Modifier.weight(1f).testTag("room.${r.id}").clip(RoundedCornerShape(16.dp))
                    .clickable(role=Role.Button){onOpen(r.id)}.padding(vertical=11.dp,horizontal=2.dp),
                    verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)){
                    Box(Modifier.size(46.dp).background(c.fill,RoundedCornerShape(14.dp)),contentAlignment=Alignment.Center){HIcon(HIcons.Agents,tint=c.text,size=24.dp)}
                    Column(Modifier.weight(1f)){
                        Text(r.name,style=t.title,color=c.text,maxLines=1,overflow=TextOverflow.Ellipsis)
                        Text("${r.members.size} 人 · ${r.mode.title}"+when{r.paused->" · 已暂停";r.blockedReason!=null->" · 受阻";r.busy->" · 运行中";else->""},style=t.footnote,color=c.text2)
                        if(subtitle.isNotBlank()) Text(publicSquadText(subtitle),style=t.caption,color=c.text2,maxLines=1,overflow=TextOverflow.Ellipsis)
                    }
                }
                IconBtn(HIcons.More,"管理群聊：${r.name}",{onManage(r.id)},modifier=Modifier.size(48.dp).testTag("room.manage.${r.id}"))
            }
            Hairline()
        }
    }
}
