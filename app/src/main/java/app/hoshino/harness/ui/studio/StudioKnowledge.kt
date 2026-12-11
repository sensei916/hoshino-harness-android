package app.hoshino.harness.ui.studio

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.hoshino.harness.ui.components.*
import app.hoshino.harness.ui.theme.*
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

internal data class StudioTrigger(val id:String,val name:String,val enabled:Boolean)
internal val uiKinds=listOf("comparison_matrix" to "方案对比","interactive_calculator" to "计算器","hotspot_diagram" to "热点图","action_checklist" to "清单","timeline_planner" to "时间轴","data_chart" to "数据图","structured_form" to "表单","tabbed_explorer" to "标签页","diff_review_card" to "差异审阅","kpi_strip" to "指标栏","callout_grid" to "提示网格")
@Composable internal fun KnowledgeModule(profile:JSONObject,triggers:List<StudioTrigger>,api:StudioService,edit:Change,savedMemory:String?){
    val scope=rememberCoroutineScope()
    var browse by remember{mutableStateOf(false)}
    var memorySheet by remember{mutableStateOf(false)}
    val c=HoshinoTheme.colors;val t=HoshinoTheme.type
    StudioTitle("05 / 知识","记忆与工作区","只保存索引与指纹。需要内容时才按权限读取原件。")
    val mounts=profile.objects("mounts")
    if(mounts.isEmpty())StudioHint("还没有挂载文件或目录。")
    mounts.forEach{m->HCard{
        Text(m.optString("path"),style=t.bodyMedium,color=c.text)
        Text("SHA-256 · "+m.optString("sha256"),style=t.codeSmall,color=c.text2)
        HButton("取消挂载",{edit{put("mounts",JSONArray(objects("mounts").filterNot{it.optString("path")==m.optString("path")}))}},style=BtnStyle.Ghost,compact=true)
    }}
    HButton("浏览工作区",{browse=true},icon=HIcons.Folder,enabled=mounts.size<32)
    val mem=profile.optString("memory","none")
    StudioLabel("记忆范围")
    OptionRow(listOf("none" to "无记忆","private" to "此角色私有","shared" to "全局共享"),{it==mem}){v->edit{put("memory",v)}}
    StudioHint(when(mem){"private"->"私有笔记只属于这个角色，不随胶囊导出。";"shared"->"这个角色可以读取共享笔记，请勿写入敏感信息。";else->"每次从干净的角色配置开始。"})
    if(mem!="none" && mem==savedMemory && profile.optInt("version")>0)HButton("查看已保存的记忆",{memorySheet=true},icon=HIcons.Database,compact=true)
    StudioLabel("本地触发器")
    StudioHint("绑定工作台中已有的规则；这里只选角色，不会开启任何系统监听。")
    val ids=profile.strings("triggerIds")
    if(triggers.isEmpty())StudioHint("还没有规则。可到「工作台 → 设备事件触发器」新建。")
    val options=triggers.map{it.id to (it.name+(if(it.enabled)"" else " · 已停用"))}+ids.filter{key->triggers.none{it.id==key}}.map{it to ("失效绑定 · "+it)}
    OptionRow(options,{it in ids}){id->if(id in ids || ids.size<24)edit{put("triggerIds",JSONArray(strings("triggerIds").toggle(id)))}}
    StudioLabel("常用互动界面")
    StudioHint("这些是偏好，不要求每条回答都生成卡片。")
    val current=profile.strings("uiPreferences")
    OptionRow(uiKinds,{it in current}){kind->edit{put("uiPreferences",JSONArray(strings("uiPreferences").toggle(kind)))}}
    if(browse)MountPicker(api,{browse=false}){mount->
        edit{val xs=objects("mounts").filterNot{it.optString("path")==mount.optString("path")};if(xs.size<32)put("mounts",JSONArray(xs+mount))};browse=false
    }
    if(memorySheet){
        var text by remember{mutableStateOf("")};var issue by remember{mutableStateOf<String?>(null)}
        var loaded by remember{mutableStateOf(false)};var busy by remember{mutableStateOf(false)}
        LaunchedEffect(Unit){try{text=api.call("get_memory",obj("id" to profile.optString("id"))).optString("text");loaded=true}catch(e:Exception){bypassCancellation(e);issue="无法读取已保存的记忆；没有覆盖原笔记。"}}
        HSheet({if(!busy)memorySheet=false},title="已保存角色的记忆"){
            Column(Modifier.fillMaxWidth().padding(16.dp).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)){
                StudioHint("这里编辑的是上次保存时的记忆范围，不是未保存草稿。")
                if(loaded)HTextField(text,{if(it.toByteArray(Charsets.UTF_8).size<=24000)text=it},label="记忆笔记",singleLine=false,minLines=4,hint="最多 24 KB；超出时保留现有笔记。")
                issue?.let{StudioHint(it,true)}
                HButton("保存笔记",{busy=true;scope.launch{try{api.call("set_memory",obj("id" to profile.optString("id"),"text" to text));memorySheet=false}catch(e:Exception){bypassCancellation(e);issue="笔记未保存，请核对记忆范围和字数。"}finally{busy=false}}},enabled=loaded&&!busy)
            }
        }
    }
}

@Composable private fun MountPicker(api:StudioService,dismiss:()->Unit,selected:(JSONObject)->Unit){
    var path by remember{mutableStateOf("")};var rows by remember{mutableStateOf(listOf<JSONObject>())}
    var busy by remember{mutableStateOf(false)};var loading by remember{mutableStateOf(true)};var issue by remember{mutableStateOf<String?>(null)}
    var retry by remember{mutableIntStateOf(0)};val scope=rememberCoroutineScope()
    LaunchedEffect(path,retry){rows=emptyList();loading=true;issue=null;try{rows=api.call("browse",obj("path" to path)).objects("items")}
        catch(e:Exception){bypassCancellation(e);issue="此目录不可读取，请检查工作区权限。"}finally{loading=false}}
    fun add(relative:String){if(busy)return;busy=true;scope.launch{try{
        val mount=api.call("fingerprint",obj("path" to relative)).getJSONObject("mount")
        require(mount.optString("path")==relative && mount.optString("sha256").matches(Regex("[a-fA-F0-9]{64}")))
        selected(mount)
    }catch(e:Exception){bypassCancellation(e);issue="未能生成指纹；文件可能过大、已变动或不在当前工作区。"}finally{busy=false}}}
    HSheet({if(!busy)dismiss()},title="选择工作区内容"){
        Column(Modifier.fillMaxWidth().heightIn(max=470.dp).verticalScroll(rememberScrollState()).padding(16.dp),verticalArrangement=Arrangement.spacedBy(7.dp)){
            StudioLabel(if(path.isEmpty())"工作区根目录" else path)
            if(path.isNotEmpty()){HButton("上一级",{path=path.substringBeforeLast('/',"")},compact=true,enabled=!busy);HButton("挂载此目录",{add(path)},enabled=!busy&&!loading)}
            if(loading || busy)StudioHint(if(busy)"正在本地计算指纹…" else "读取目录…")
            if(!loading && rows.isEmpty() && issue==null)StudioHint("该目录下没有可挂载的内容。")
            issue?.let{StudioHint(it,true);HButton("重新读取",{retry++},compact=true,enabled=!busy)}
            rows.forEach{row->
                val relative=row.optString("path");val dir=row.optBoolean("isDir")
                if(relative.isNotEmpty())ListRow(relative.substringAfterLast('/'),icon=if(dir)HIcons.Folder else HIcons.File,subtitle=if(dir)"目录" else "文件",showChevron=dir,onClick=if(busy)null else ({if(dir)path=relative else add(relative)}))
            }
        }
    }
}
