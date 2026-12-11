package app.hoshino.harness.ui.studio

import android.net.Uri
import android.util.Base64
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import app.hoshino.harness.ui.components.*
import app.hoshino.harness.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

@Composable internal fun CustomAiStudioScreen(api:StudioService,existing:String?,initial:JSONObject?,models:List<StudioModel>,triggers:List<StudioTrigger>,initialKey:String?,onBack:()->Unit,onLaunch:(String)->Unit) {
    val c=HoshinoTheme.colors;val t=HoshinoTheme.type;val scope=rememberCoroutineScope();val resolver=LocalContext.current.contentResolver
    val id=existing?:initial?.optString("id")?:return
    var saved by rememberSaveable(id){mutableStateOf<String?>(null)}
    var raw by rememberSaveable(id){mutableStateOf(initial?.toString())}
    val profile=remember(raw){raw?.let{JSONObject(it)}}
    val baseline=remember(saved){saved?.let{JSONObject(it)}}
    var history by remember {mutableStateOf(listOf<Int>())};var pending by remember{mutableStateOf(listOf<JSONObject>())}
    var revision by remember{mutableIntStateOf(0)};var busy by remember{mutableStateOf(false)}
    var issue by remember{mutableStateOf<String?>(null)}
    var page by rememberSaveable(id){mutableIntStateOf(0)}
    var rename by remember{mutableStateOf(false)};var exit by remember{mutableStateOf(false)};var trial by remember{mutableStateOf<Boolean?>(null)}
    var review by remember{mutableStateOf<JSONObject?>(null)};var leadOpened by rememberSaveable(id){mutableStateOf<String?>(null)}
    var rollback by remember{mutableStateOf<JSONObject?>(null)}
    var compile by remember{mutableStateOf<JSONObject?>(null)};var compiledDraft by remember{mutableStateOf<String?>(null)};var compileError by remember{mutableStateOf(false)}
    var note by remember{mutableStateOf<String?>(null)}
    val dirty=raw!=saved&&raw!=null
    fun back(){if(!busy){if(dirty)exit=true else onBack()}}
    BackHandler(onBack=::back)
    val change:Change={fn->if(!busy) {
        val current=raw?.let(::JSONObject)
        if(current!=null){current.fn();raw=current.toString();note=null}
    }}
    fun setPersisted(p:JSONObject){saved=p.toString();raw=saved}
    suspend fun load(keepDraft:Boolean){
        val details=api.call("get",obj("id" to id))
        val p=details.getJSONObject("profile")
        // Do not discard/copy over another writer's revision when preserving a local draft.
        if(!keepDraft)setPersisted(p)
        val a=details.optJSONArray("history");history=(0 until (a?.length()?:0)).mapNotNull{i->a?.optInt(i)?.takeIf{it>0}}
        pending=details.objects("pending")
        val wanted=initialKey?.takeIf{it.isNotBlank() && it!=leadOpened}
        if(wanted!=null){val proposed=pending.firstOrNull{it.optString("key")==wanted}
            if(proposed!=null){review=proposed;page=5}else note="这项修改已经处理或不再有效。"
            leadOpened=wanted
        }
    }
    LaunchedEffect(id,revision){
        if(existing!=null || saved!=null){busy=true
            try {load(keepDraft=raw!=null && saved!=null && raw!=saved);issue=null}
            catch(e:Exception){bypassCancellation(e);issue="未能读取当前角色。请检查本机内核，草稿仍保留。"}finally{busy=false}
        }
    }
    LaunchedEffect(raw){
        compiledDraft=null;compileError=false
        if(profile!=null && profile.optString("name").isNotBlank()){
            delay(90)
            try{compile=api.call("compile",obj("profile" to profile));compiledDraft=raw}
            catch(e:Exception){bypassCancellation(e);compileError=true}
        }
    }
    fun mutate(operation:suspend ()->JSONObject, committed:String){
        if(busy)return;busy=true;issue=null
        scope.launch{
            try{val result=operation();setPersisted(result.getJSONObject("profile"));review=null;rollback=null;note=committed
                try{load(keepDraft=false)}catch(e:Exception){bypassCancellation(e);issue="变更已保存，但版本列表尚未刷新。"}
            }catch(e:Exception){bypassCancellation(e);issue="没有确认写入。请核对版本和输入后重试；草稿仍保留。"}
            finally{busy=false}
        }
    }
    fun save(){if(profile!=null && !busy)mutate({api.call("save",obj("profile" to profile,"expected" to (baseline?.optInt("version")?:0)))},"已保存到本机")}
    fun exportTo(uri:Uri){
        if(busy)return;busy=true;scope.launch{
            try{val packet=api.call("export",obj("id" to id));val bytes=Base64.decode(packet.getString("data"),Base64.DEFAULT)
                require(bytes.size in 1..CAPSULE_MAX)
                withContext(Dispatchers.IO){requireNotNull(resolver.openOutputStream(uri,"wt")).use{it.write(bytes)}}
                note="角色胶囊已写入所选文件。"
            }catch(e:Exception){bypassCancellation(e);issue="角色胶囊未成功导出，请重新选择位置。"}finally{busy=false}
        }
    }
    val export=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")){uri:Uri?->if(uri!=null)exportTo(uri)}

    PageScaffold("角色工坊",::back,scrollable=false,actions={
        HButton(if(busy)"请稍候" else "保存",::save,Modifier.testTag("studio.save"),style=BtnStyle.Primary,compact=true,
            enabled=!busy && dirty && profile?.optString("name")?.isNotBlank()==true && compile!=null && compiledDraft==raw && !compileError)
        Spacer(Modifier.width(7.dp))
    }){
        Column(Modifier.fillMaxSize().navigationBarsPadding().imePadding()){
            issue?.let{msg->Row(Modifier.fillMaxWidth().padding(horizontal=14.dp),verticalAlignment=Alignment.CenterVertically){
                Text(msg,Modifier.weight(1f),style=t.caption,color=c.danger)
                HButton("重读",{revision++},compact=true,style=BtnStyle.Ghost,enabled=!busy)
            }}
            if(profile==null){if(busy)StudioHint("读取配置中…");return@Column}
            Row(Modifier.fillMaxWidth().padding(horizontal=16.dp,vertical=9.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(9.dp)){
                IdentityMark(profile.optString("name"),id.hashCode())
                Column(Modifier.weight(1f)){Text(profile.optString("name").ifBlank{"未命名角色"},style=t.title,color=c.text,maxLines=1)
                    Text(if(dirty)"未保存的草稿" else "v${profile.optInt("version")} · 已保存到本机",style=t.caption,color=if(dirty)c.warning else c.text2)
                }
                IconBtn(HIcons.Edit,"编辑角色身份",{rename=true})
                if(!dirty && profile.optInt("version")>0)IconBtn(HIcons.Message,"以此角色对话",{onLaunch(id)})
            }
            val pages=listOf("人格","提示词","模型","权限","知识","实验室")
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal=12.dp,vertical=3.dp),horizontalArrangement=Arrangement.spacedBy(4.dp)){
                pages.forEachIndexed { i,label ->Pill(label,Modifier.testTag("studio.tab."+i),selected=page==i,onClick={page=i})}
            }
            Hairline()
            key(page){
                Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),verticalArrangement=Arrangement.spacedBy(10.dp)){
                    when(page){
                        0->PersonaModule(profile,compile,change){trial=true}
                        1->PromptStackEditor(profile,compile,change)
                        2->ModelModule(profile,models,change)
                        3->CapabilityMatrixSheet(profile,change)
                        4->KnowledgeModule(profile,triggers,api,change,baseline?.optString("memory"))
                        else->StudioHistory(profile.optInt("version"),history,pending,{p->if(dirty)issue="请先保存或舍弃当前草稿，再审阅模型提议。" else review=p},
                            {v->scope.launch{try{rollback=api.call("version",obj("id" to id,"version" to v)).getJSONObject("profile")}catch(e:Exception){bypassCancellation(e);issue="未能读取快照，当前版本不变。"}}},
                            {trial=false},{export.launch(id+".hoshino-agent.zip")},dirty)
                    }
                }
            }
            Hairline()
            Column(Modifier.fillMaxWidth().background(c.bg).padding(horizontal=16.dp,vertical=6.dp),verticalArrangement=Arrangement.spacedBy(3.dp)){
                val bound=profile.optJSONObject("primary")?.ref()
                TokenBudget(compile,models.find{it.ref==bound}?.context)
                if(compileError)StudioHint("草稿未通过本地编译；核对参数或恢复上一次保存的版本。",true)
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                    Text(note?:if(profile.optInt("version")>0)"v${profile.optInt("version")} · 本地工坊" else "新角色 · 仅在本机保存",Modifier.weight(1f),style=t.footnote,color=c.text2)
                    HButton("试跑",{trial=false},Modifier.testTag("studio.playground"),icon=HIcons.Play,compact=true,enabled=!busy && compile!=null && compiledDraft==raw)
                }
            }
        }
    }
    if(rename && profile!=null){
        var name by remember{mutableStateOf(profile.optString("name"))};var desc by remember{mutableStateOf(profile.optString("description"))}
        HDialog("角色身份",{rename=false},confirmText="应用到草稿",confirmEnabled=name.isNotBlank(),onConfirm={change{put("name",name.trim());put("description",desc.trim())};rename=false}){
            HTextField(name,{name=it.take(64)},label="名字");HTextField(desc,{desc=it.take(500)},label="一句话介绍",singleLine=false,minLines=2)
        }
    }
    if(exit)HDialog("舍弃未保存的修改？",{exit=false},confirmText="舍弃并返回",onConfirm={exit=false;onBack()},danger=true){StudioHint("已保存的角色和历史版本不会改变。")}
    trial?.let{one->if(profile!=null)StudioPlaygroundSheet(profile,baseline,history,models,api,one){trial=null}}
    review?.let{p->ProposalSheet(p,busy||dirty,{review=null}){accept->
        mutate({api.call("decide",obj("id" to id,"key" to p.getString("key"),"accept" to accept))},if(accept)"已接受并生成快照" else "已拒绝；原角色未改动")
    }}
    rollback?.let{prior->
        HSheet({if(!busy)rollback=null},title="恢复到 v${prior.optInt("version")}？"){
            Column(Modifier.fillMaxWidth().heightIn(max=490.dp).verticalScroll(rememberScrollState()).padding(16.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
                StudioHint("旧配置会另存为一个新版本，当前历史仍可找回。")
                val keys=(baseline?.keys()?.asSequence()?.toList().orEmpty()+prior.keys().asSequence().toList()).distinct().filter{it !in setOf("id","version") && baseline?.opt(it).toString()!=prior.opt(it).toString()}
                DiffRows(keys.map{obj("field" to it,"before" to baseline?.opt(it),"after" to prior.opt(it))})
                HButton("确认恢复",{mutate({api.call("rollback",obj("id" to id,"version" to prior.optInt("version"),"expected" to (baseline?.optInt("version")?:0)))},"已恢复为新版本")},Modifier.fillMaxWidth(),enabled=!busy&&!dirty)
            }
        }
    }
}
