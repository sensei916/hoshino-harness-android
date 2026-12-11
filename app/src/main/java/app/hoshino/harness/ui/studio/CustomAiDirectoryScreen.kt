package app.hoshino.harness.ui.studio

import android.content.ContentResolver
import android.net.Uri
import android.util.Base64
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import app.hoshino.harness.core.Hoshino
import app.hoshino.harness.ui.components.*
import app.hoshino.harness.ui.theme.*
import app.hoshino.harness.workbench.LocalTriggers
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.UUID

@Composable internal fun CustomAiDirectoryScreen(onBack:()->Unit,onLaunch:(String)->Unit,initialProposal:String?=null) {
    val providers by Hoshino.client.providers.collectAsState()
    val context=LocalContext.current.applicationContext
    val triggers=remember(context){LocalTriggers.of(context)}
    val revision by triggers.revision.collectAsState()
    val rules=remember(triggers,revision){triggers.rules().map{StudioTrigger(it.id,it.name,it.enabled)}}
    val models=remember(providers){studioModels(providers)}
    StudioDirectoryBody(DeviceStudioService,models,rules,onBack,onLaunch,initialProposal)
}

@Composable internal fun StudioDirectoryBody(api:StudioService,models:List<StudioModel>,triggers:List<StudioTrigger>,onBack:()->Unit,onLaunch:(String)->Unit,initialProposal:String?=null) {
    val c=HoshinoTheme.colors;val t=HoshinoTheme.type
    val scope=rememberCoroutineScope()
    var catalog by remember{mutableStateOf<JSONObject?>(null)}
    var issue by remember{mutableStateOf<String?>(null)};var loading by remember{mutableStateOf(false)}
    var revision by remember{mutableIntStateOf(0)}
    var chosen by rememberSaveable{mutableStateOf<String?>(null)}
    var unsaved by rememberSaveable { mutableStateOf<String?>(null) }
    var lead by rememberSaveable{mutableStateOf(initialProposal)}
    var template by remember{mutableStateOf(false)}
    val resolver=LocalContext.current.contentResolver
    fun imported(uri:Uri){scope.launch{
        loading=true;issue=null
        try{val bytes=withContext(Dispatchers.IO){resolver.openInputStream(uri)?.let{readCapsule(it)}?:error("缺少文件")}
            val data=Base64.encodeToString(bytes,Base64.NO_WRAP)
            val p=api.call("import",obj("data" to data)).getJSONObject("profile")
            chosen=p.getString("id");unsaved=null;revision++
        }catch(e:Exception){bypassCancellation(e);issue="未导入胶囊。请选择 256 KiB 以内的有效角色胶囊，原角色未更改。"}finally{loading=false}
    }}
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri:Uri?->if(uri!=null)imported(uri)}
    LaunchedEffect(api,revision){loading=true
        try{catalog=api.call("list");issue=null
            val id=lead?.substringBefore(':')
            if(!id.isNullOrBlank() && catalog!!.objects("profiles").any{it.optString("id")==id})chosen=id
        }catch(e:Exception){bypassCancellation(e);issue="未连接到本机工坊。请先确认内核已启动，再点重试。"}finally{loading=false}
    }
    if(chosen!=null||unsaved!=null){
        val initial=unsaved?.let{JSONObject(it)}
        key(chosen,initial?.optString("id")){
            CustomAiStudioScreen(api,chosen,initial,models,triggers,lead?.substringAfter(':',""),onBack={chosen=null;unsaved=null;lead=null;revision++},onLaunch=onLaunch)
        };return
    }
    PageScaffold("我的智能体",onBack,scrollable=false){
        Column(Modifier.fillMaxSize().navigationBarsPadding().verticalScroll(rememberScrollState()).padding(18.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
            StudioTitle("HOSHINO  /  STUDIO","智能体工坊","把一套工作方式存成角色，在单聊、@ 召唤和群聊中复用。")
            Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                HButton("从模板创建",{template=true},Modifier.testTag("studio.create"),style=BtnStyle.Primary,enabled=!loading&&catalog?.objects("templates")?.isNotEmpty()==true,icon=HIcons.Plus)
                HButton("导入胶囊",{picker.launch(arrayOf("application/zip","application/octet-stream","application/x-zip-compressed"))},enabled=!loading&&catalog!=null,icon=HIcons.Folder)
            }
            if(loading)StudioHint("正在读取本地工坊…")
            issue?.let{StudioHint(it,true);HButton("重试",{revision++},compact=true)}
            val profiles=catalog?.objects("profiles").orEmpty()
            if(catalog!=null){
                SectionLabel("我的角色 · ${profiles.size}")
                if(profiles.isEmpty())HCard{Text("从一个熟悉的任务开始",color=c.text,style=t.title);StudioHint("建好后，角色配置、快照和知识索引只存放在本机。")}
                profiles.forEachIndexed{index,p->
                    HCard(onClick={chosen=p.getString("id")}){
                        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)){
                            IdentityMark(p.optString("name"),index)
                            Column(Modifier.weight(1f)){Text(p.optString("name"),style=t.title,color=c.text);StudioHint("v${p.optInt("version")} · "+(p.optJSONObject("primary")?.optString("modelId")?:"跟随会话"))}
                            HIcon(HIcons.ChevronRight)
                        }
                        if(p.optString("description").isNotBlank()){Spacer(Modifier.height(6.dp));StudioHint(p.optString("description"))}
                    }
                }
                val pending=catalog?.objects("pending").orEmpty()
                if(pending.isNotEmpty()){
                    SectionLabel("待你审阅 · ${pending.size}")
                    pending.forEach{p->ListRow(profiles.find{it.optString("id")==p.optString("id")}?.optString("name")?:"角色修改",subtitle="基于 v${p.optInt("base")} · ${p.objects("changes").size} 项改动",showChevron=true,onClick={lead=p.optString("id")+":"+p.optString("key");chosen=p.optString("id")})}
                }
            }
        }
    }
    if(template)HSheet({template=false},title="选择起点"){
        Column(Modifier.fillMaxWidth().heightIn(max=430.dp).verticalScroll(rememberScrollState()).padding(16.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
            StudioHint("模板只是一张草稿，直到保存才会出现在你的角色列表。")
            catalog?.objects("templates")?.forEach{p->HCard(Modifier.testTag("studio.template."+p.optString("id")),onClick={
                unsaved=p.copyObject().apply{put("id","ai-"+UUID.randomUUID().toString().replace("-",""));put("version",0)}.toString()
                template=false
            }){StudioLabel(p.optString("name"));StudioHint(p.optString("description"))}}
        }
    }
}

@Composable internal fun IdentityMark(name:String,index:Int=0){
    val accent=layerColors[Math.floorMod(index,layerColors.size)]
    Box(Modifier.size(41.dp).clip(CircleShape).background(accent.copy(alpha=.15f)),contentAlignment=Alignment.Center){
        Text(name.trim().take(1).ifBlank{"✦"},style=HoshinoTheme.type.title,color=HoshinoTheme.colors.text)
    }
}
