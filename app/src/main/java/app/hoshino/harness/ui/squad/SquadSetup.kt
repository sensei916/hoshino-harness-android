package app.hoshino.harness.ui.squad

import android.os.Bundle
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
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
import java.util.UUID

private val seatsSaver=listSaver<List<SquadMemberSpec>,Bundle>(save={seats->seats.map{s->Bundle().apply{
    putString("id",s.id);putString("name",s.name);putString("role",s.role);putString("model",s.modelId);putString("effort",s.effort)
    putString("profileId",s.profileId);putString("avatar",s.avatar);putString("brief",s.brief);putStringArrayList("tools",ArrayList(s.tools))
}}},restore={rows->rows.map{b->SquadMemberSpec(b.getString("id").orEmpty(),b.getString("name").orEmpty(),b.getString("role").orEmpty(),
    b.getString("model").orEmpty(),b.getString("effort").orEmpty(),b.getString("brief").orEmpty(),b.getStringArrayList("tools").orEmpty(),avatar=b.getString("avatar").orEmpty(),profileId=b.getString("profileId"))}})

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun SquadSetup(room:SquadRoom?,state:SquadState,onModels:()->Unit,busy:Boolean,submit:(String,List<SquadMemberSpec>,SquadMode,Int)->Unit) {
    val c=HoshinoTheme.colors;val t=HoshinoTheme.type
    var name by rememberSaveable(room?.id) { mutableStateOf(room?.name ?: "") }
    var members by rememberSaveable(room?.id,stateSaver=seatsSaver) { mutableStateOf(room?.members?.map{it.spec} ?: squadTemplates.first().members(state.models)) }
    var picker by remember{mutableStateOf(false)}
    var catalog by remember{mutableStateOf(emptyList<app.hoshino.harness.core.StudioChoice>())}
    var catalogError by remember{mutableStateOf<String?>(null)}
    LaunchedEffect(picker){if(picker)runCatching { app.hoshino.harness.core.readStudioChoices(app.hoshino.harness.core.Hoshino.client) }.onSuccess{catalog=it}.onFailure{catalogError="智能体目录未能打开"}}
    var preset by rememberSaveable { mutableIntStateOf(0) }
    var pendingPreset by rememberSaveable { mutableStateOf<Int?>(null) }
    var touched by rememberSaveable { mutableStateOf(false) }
    var mode by rememberSaveable { mutableStateOf(room?.mode ?: SquadMode.MANAGED) }
    var rounds by rememberSaveable { mutableIntStateOf(room?.rounds ?: 2) }
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    var modelFor by rememberSaveable { mutableStateOf<String?>(null) }
    fun applyTemplate(index:Int){ preset=index;members=squadTemplates[index].members(state.models);touched=false }
    val problem=validateSquad(name,members,state.models,state.tools)
    if(state.models.isEmpty()) StudioNotice("需要先添加模型，群成员不会自动使用未经配置的服务。",action="模型设置",click=onModels)
    if(room?.busy==true) StudioNotice("本轮仍在运行。请先暂停全群，再改成员。")
    Column(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxWidth().weight(1f), contentPadding=PaddingValues(start=18.dp,end=18.dp,top=14.dp,bottom=16.dp),verticalArrangement=Arrangement.spacedBy(10.dp)){
            if(room==null) {
                item("name"){ HTextField(name,{name=it.take(60)},Modifier.testTag("squad.name"),label="群聊名称",placeholder="例如：移动端改版") }
                item("preset"){
                    StudioHeader("工作模板")
                    FlowRow(horizontalArrangement=Arrangement.spacedBy(6.dp),verticalArrangement=Arrangement.spacedBy(4.dp)){
                        squadTemplates.forEachIndexed{i,p->StudioChoice(p.label,i==preset,enabled=!busy){if(i!=preset){if(touched)pendingPreset=i else applyTemplate(i)}}}
                    }
                    Text(squadTemplates[preset].description,style=t.caption,color=c.text2,modifier=Modifier.padding(vertical=6.dp))
                }
            }
            item("section"){ StudioHeader("群成员","${members.size} / 5") }
            items(members,key={it.id}){m->
                Row(Modifier.fillMaxWidth().testTag("squad.seat.${m.id}").clickable(enabled=!busy,role=Role.Button){editing=m.id}.padding(vertical=9.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)){
                    RoleAvatar(m.id,m.name,avatar=m.avatar)
                    Column(Modifier.weight(1f)){
                        Text(m.name.ifBlank{"未命名成员"},style=t.bodyMedium,color=c.text,maxLines=1,overflow=TextOverflow.Ellipsis)
                        val model=state.models.firstOrNull{it.id==m.modelId}
                        Text("${roleLabel(m.role)} · ${model?.let{it.provider+" / "+it.label} ?: "未选可用模型"}",style=t.caption,color=if(model==null)c.danger else c.text2,maxLines=2,overflow=TextOverflow.Ellipsis)
                    }
                    HIcon(HIcons.ChevronRight,tint=c.text2,size=16.dp)
                };Hairline()
            }
            if(members.size<5)item("append"){
                HButton("从我的智能体添加",{picker=true;catalogError=null},style=BtnStyle.Secondary,icon=HIcons.Sparkle,enabled=!busy)
                HButton("添加成员",{
                    var n=members.size+1
                    while(members.any{it.name=="成员$n"}) n++
                    val member=SquadMemberSpec("member-"+UUID.randomUUID().toString().take(10),"成员$n","custom",state.models.firstOrNull()?.id.orEmpty())
                    members=members+member;touched=true;editing=member.id
                },style=BtnStyle.Ghost,icon=HIcons.Plus,enabled=!busy)
            }
            if(room==null)item("mode"){
                StudioHeader("发言方式")
                ModePicker(mode,rounds,!busy,{m,r->mode=m;rounds=r})
            }
            item("contracts"){
                Text("当前群聊只读，成员不能独立改写文件。发送后使用所选供应商的现有额度；建组本身不调用模型，也不增加系统权限。",style=t.footnote,color=c.text2,modifier=Modifier.padding(vertical=3.dp))
            }
        }
        Hairline()
        Column(Modifier.padding(horizontal=18.dp,vertical=8.dp)){
            if(problem!=null && (name.isNotBlank() || state.models.isEmpty())) {
                Text(problem,style=t.footnote,color=c.text2,modifier=Modifier.padding(bottom=5.dp))
            }
            HButton(if(busy)"处理中…" else if(room==null)"建立群聊" else "保存成员",{
                if(problem==null) submit(name.trim(),members.map{it.copy(name=it.name.trim(),role=it.role.trim(),brief=it.brief.trim())},mode,rounds)
            },Modifier.fillMaxWidth().testTag("squad.commit"),style=BtnStyle.Primary,enabled=problem==null && !busy)
        }
    }
    if(picker) HSheet(onDismiss={picker=false},title="从我的智能体添加"){
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(18.dp),verticalArrangement=Arrangement.spacedBy(7.dp)){
            Text("只带入身份、语气和输出风格；不会向群里共享其私有记忆、文件或工具权限。",style=t.caption,color=c.text2)
            if(catalog.isEmpty())Text(catalogError?:"还没有已保存的智能体，请先到侧栏的「我的智能体」创建。",color=c.text2,style=t.body)
            catalog.forEach{choice->
                HButton(choice.name,{
                    val key=choice.primary?.let{ref->android.util.Base64.encodeToString(org.json.JSONArray(listOf(ref.providerId,ref.modelId)).toString().encodeToByteArray(),
                        android.util.Base64.NO_WRAP or android.util.Base64.NO_PADDING or android.util.Base64.URL_SAFE)}
                    val available=state.models.firstOrNull{it.id==key} ?: if(key==null)state.models.firstOrNull() else null
                    val member=SquadMemberSpec("member-"+UUID.randomUUID().toString().take(10),choice.name.filter{it.isLetterOrDigit()||it=='-'||it=='_'}.take(24).ifBlank{"工坊成员"},"custom",available?.id.orEmpty(),
                        choice.reasoning.takeIf { it in available?.efforts.orEmpty() }.orEmpty(),profileId=choice.id)
                    members=members+member;touched=true;editing=member.id;picker=false
                },modifier=Modifier.fillMaxWidth(),style=BtnStyle.Secondary,enabled=members.size<5)
            }
        }
    }
    val editor=members.firstOrNull{it.id==editing}
    fun update(s:SquadMemberSpec){members=members.map{if(it.id==s.id)s else it};touched=true}
    if(editor!=null && modelFor==null) {
        HSheet({editing=null},title="成员设置"){
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal=18.dp,vertical=8.dp),verticalArrangement=Arrangement.spacedBy(10.dp)){
                HTextField(editor.name,{update(editor.copy(name=it.take(24)))},label="群内称呼",placeholder="用于 @ 点名")
                MemberPortraitPicker(editor.id,editor.name,editor.avatar){update(editor.copy(avatar=it))}
                StudioHeader("分工")
                FlowRow(horizontalArrangement=Arrangement.spacedBy(5.dp),verticalArrangement=Arrangement.spacedBy(4.dp)){
                    squadRoles.forEach{v-> StudioChoice(if(v=="custom")"自定义" else roleLabel(v),editor.role==v){update(editor.copy(role=v))} }
                }
                HTextField(editor.brief,{update(editor.copy(brief=it.take(1000)))},label="职责与边界",placeholder="这个成员负责什么，不负责什么",singleLine=false,minLines=2)
                StudioHeader("执行配置")
                val model=state.models.firstOrNull{it.id==editor.modelId}
                HButton(model?.let{"${it.provider} / ${it.label}"} ?: "选择模型",{modelFor=editor.id},modifier=Modifier.testTag("squad.member-model"),icon=HIcons.Cpu)
                MemberEffortPicker(editor.effort,model){update(editor.copy(effort=it))}
                StudioHeader("工具白名单")
                if(state.tools.isEmpty() && editor.tools.isEmpty())Text("没有可分配的工具。此成员不能因此获得额外能力。",style=t.caption,color=c.text2)
                FlowRow(horizontalArrangement=Arrangement.spacedBy(5.dp),verticalArrangement=Arrangement.spacedBy(4.dp)){
                    (state.tools+editor.tools).distinct().forEach{tool->
                        val checked=tool in editor.tools
                        StudioChoice((if(checked)"✓ " else "")+tool+(if(tool !in state.tools)"（已失效）" else ""),checked){
                            update(editor.copy(tools=if(checked)editor.tools-tool else editor.tools+tool))
                        }
                    }
                }
                HButton("完成设置",{editing=null},Modifier.fillMaxWidth(),style=BtnStyle.Primary)
                if(members.size>2) HButton("移除此成员",{members=members.filterNot{it.id==editor.id};editing=null;touched=true},Modifier.fillMaxWidth(),style=BtnStyle.Ghost)
                Spacer(Modifier.height(8.dp))
            }
        }
    } else if(editor!=null && modelFor==editor.id) {
        var query by rememberSaveable(modelFor){mutableStateOf("")}
        val choices=state.models.filter{query.isBlank() || (it.provider+" "+it.label+" "+it.id).contains(query,true)}
        HSheet({modelFor=null},title="选择已配置的模型"){
            HTextField(query,{query=it},Modifier.padding(horizontal=18.dp),placeholder="搜索供应商或模型",leading=HIcons.Search)
            LazyColumn(Modifier.fillMaxWidth().heightIn(max=395.dp),contentPadding=PaddingValues(horizontal=18.dp,vertical=8.dp)){
                if(choices.isEmpty())item{Text(if(state.models.isEmpty())"暂时没有可用模型" else "没有匹配的模型",style=t.body,color=c.text2,modifier=Modifier.padding(vertical=14.dp))}
                items(choices,key={it.id}) {choice->
                    Row(Modifier.fillMaxWidth().clickable(role=Role.Button){
                        update(editor.copy(modelId=choice.id,effort=editor.effort.takeIf{it in choice.efforts}.orEmpty()));modelFor=null
                    }.padding(vertical=13.dp),verticalAlignment=Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)){
                            Text(choice.label,style=t.bodyMedium,color=c.text);Text(choice.provider,style=t.caption,color=c.text2)
                        }
                        if(choice.id==editor.modelId)HIcon(HIcons.Check,tint=c.accent)
                    };Hairline()
                }
            }
            if(state.models.isEmpty()) HButton("打开模型设置",{modelFor=null;editing=null;onModels()},Modifier.padding(horizontal=18.dp))
        }
    }
    pendingPreset?.let { p->
        AlertDialog(onDismissRequest={pendingPreset=null},title={Text("替换当前成员配置？")},
            text={Text("切换为「${squadTemplates[p].label}」模板会重置名单和成员设置，群聊名称保持不变。")},
            confirmButton={HButton("替换",{applyTemplate(p);pendingPreset=null},style=BtnStyle.Primary)},
            dismissButton={HButton("保留当前",{pendingPreset=null},style=BtnStyle.Ghost)})
    }
}
@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun ModePicker(mode:SquadMode,rounds:Int,enabled:Boolean,change:(SquadMode,Int)->Unit) {
    val c=HoshinoTheme.colors;val t=HoshinoTheme.type
    FlowRow(horizontalArrangement=Arrangement.spacedBy(5.dp),verticalArrangement=Arrangement.spacedBy(3.dp)){
        SquadMode.entries.forEach{m->StudioChoice(m.title,m==mode,enabled){if(m!=mode)change(m,rounds)}}
    }
    Text(mode.description,style=t.caption,color=c.text2,modifier=Modifier.padding(vertical=6.dp))
    if(mode==SquadMode.DISCUSS){
        Text("每次讨论的轮数",style=t.footnote,color=c.text2)
        Row(horizontalArrangement=Arrangement.spacedBy(6.dp)){ (1..2).forEach{n->StudioChoice("$n 轮",rounds==n,enabled){if(rounds!=n)change(mode,n)}} }
    }
}
