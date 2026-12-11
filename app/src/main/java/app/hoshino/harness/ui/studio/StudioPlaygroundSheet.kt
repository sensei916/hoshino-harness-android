package app.hoshino.harness.ui.studio

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import app.hoshino.harness.ui.components.*
import app.hoshino.harness.ui.theme.*
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

@Composable internal fun StudioPlaygroundSheet(
    profile:JSONObject, baseline:JSONObject?, history:List<Int>, models:List<StudioModel>,
    api:StudioService, oneOnly:Boolean, dismiss:()->Unit,
){
    val c=HoshinoTheme.colors;val t=HoshinoTheme.type;val scope=rememberCoroutineScope()
    var input by remember{mutableStateOf("")}
    var old by remember{mutableStateOf<JSONObject?>(null)}
    var loadError by remember{mutableStateOf<String?>(null)}
    var results by remember{mutableStateOf(listOf<Pair<String,JSONObject?>>())}
    var busy by remember{mutableStateOf(false)};var confirm by remember{mutableStateOf(false)};var status by remember{mutableStateOf("")}
    val changed=baseline!=null && profile.toString()!=baseline.toString()
    LaunchedEffect(profile,baseline,history,oneOnly){
        if(!oneOnly && baseline!=null){
            val prev=history.filter{it<baseline.optInt("version")}.maxOrNull()
            try{old=if(changed)baseline else prev?.let{api.call("version",obj("id" to profile.optString("id"),"version" to it)).getJSONObject("profile")}}
            catch(e:Exception){bypassCancellation(e);loadError="上个版本未能读取，不会自动改用别的版本。"}
        }
    }
    val pair=if(oneOnly || old==null)listOf("A · 当前草稿" to profile) else listOf("A · 当前草稿" to profile,"B · v${old!!.optInt("version")}" to old!!)
    val ready=pair.all{(_,p)->p.optJSONObject("primary")?.ref()?.let{r->models.any{it.ref==r}}==true}
    fun run(){
        confirm=false;busy=true;results=emptyList()
        val request=input.trim()
        scope.launch{
            try{for((label,p) in pair){
                status="正在试跑 "+label
                val result=try{api.trial(p.copyObject(),request)}catch(e:Exception){bypassCancellation(e);null}
                results=results+(label to result)
            };status=""}finally{busy=false}
        }
    }
    HSheet(dismiss,title=if(oneOnly)"真模型试一句" else "A/B 试跑"){
        BoxWithConstraints(Modifier.fillMaxWidth()){
            Column(Modifier.fillMaxWidth().heightIn(max=maxHeight*.68f).navigationBarsPadding().imePadding().verticalScroll(rememberScrollState()).padding(horizontal=18.dp,vertical=10.dp),verticalArrangement=Arrangement.spacedBy(10.dp)){
                StudioHint(if(oneOnly)"在隔离试跑中测一次当前草稿，不会写入正式对话。" else "同一条输入，比较当前草稿与上个版本。试跑不会改动角色。")
                if(!oneOnly && old==null)StudioHint(loadError?:"没有可比较的旧版；目前只能单独试跑草稿。")
                HTextField(input,{if(!busy)input=it.take(4000)},Modifier.testTag("studio.trial.input"),label="共同输入",placeholder="用一道真实任务检验差异",singleLine=false,minLines=2)
                if(!ready)StudioHint("试跑配置须绑定一个当前可用的主模型；请在模型页核对。",true)
                HButton(if(busy)"试跑中…" else if(pair.size==2)"对照试跑 · 2 次" else "单版试跑 · 1 次",{confirm=true},Modifier.fillMaxWidth().testTag("studio.trial.run"),enabled=!busy && ready && input.isNotBlank() && loadError==null,icon=HIcons.Play)
                if(status.isNotEmpty())StudioHint(status)
                results.forEach{(label,r)->HCard{
                    Text(label,style=t.eyebrow,color=c.accent)
                    if(r==null)StudioHint("本次调用没有完成；未伪造回复。请检查模型连接再手动重试。",true)
                    else {
                        Text(r.optString("text").ifBlank{"模型未返回正文。"},style=t.body,color=c.text)
                        val p=r.optJSONObject("parameters")
                        if(p!=null){
                            Spacer(Modifier.height(8.dp));Hairline()
                            Text("实际发送回执",style=t.eyebrow,color=c.text2)
                            val names=linkedMapOf("protocol" to "协议","providerId" to "供应商","modelId" to "模型","effort" to "所选推理","wireEffort" to "原生推理","toolsHidden" to "隐藏工具","estimatedTokens" to "估算词元","outputCap" to "输出上限")
                            names.forEach{(key,n)->if(p.has(key))Text(n+" · "+if(p.isNull(key))"未指定" else p.optString(key),style=t.codeSmall,color=c.text2)}
                        }
                    }
                }}
            }
        }
    }
    if(confirm)HDialog("确认调用所选模型？",{confirm=false},confirmText="开始试跑",onConfirm=::run){
        StudioHint("会发送 ${pair.size} 次请求，使用各自配置的模型与额度。托管供应商可能计费，具体取决于你的套餐；不设付费服务。")
        pair.forEach{(label,p)->val ref=p.optJSONObject("primary")?.ref();val m=models.find{it.ref==ref};StudioHint(label+" · "+(m?.provider?:"")+" / "+(m?.label?:"未绑定"))}
    }
}

private fun jsonDisplay(v:Any?):String=when(v){null,JSONObject.NULL->"（无）";is JSONArray->v.toString(2);is JSONObject->v.toString(2);else->v.toString()}
@Composable internal fun DiffRows(changes:List<JSONObject>){
    val c=HoshinoTheme.colors;val t=HoshinoTheme.type
    changes.forEach{change->
        val field=change.optString("field")
        val labels=mapOf("name" to "名字","description" to "介绍","radar" to "六维性格","rules" to "行为规则","layers" to "提示词图层","reasoning" to "推理深度","uiPreferences" to "互动界面偏好","capabilities" to "权限边界","isolated" to "隔离写入","primary" to "主模型","fallback" to "备援链","mounts" to "知识索引","triggerIds" to "触发器","memory" to "记忆范围","outputCap" to "最大输出","encrypted" to "加密推理上下文")
        StudioLabel(labels[field]?:field)
        Text("− "+jsonDisplay(change.opt("before")),Modifier.fillMaxWidth().background(c.dangerSoft).padding(8.dp),style=t.codeSmall,color=c.text)
        Text("+ "+jsonDisplay(change.opt("after")),Modifier.fillMaxWidth().background(c.successSoft).padding(8.dp),style=t.codeSmall,color=c.text)
    }
}
@Composable internal fun ProposalSheet(p:JSONObject,busy:Boolean,dismiss:()->Unit,decide:(Boolean)->Unit) {
    HSheet({if(!busy)dismiss()},title="审阅角色修改"){
        Column(Modifier.fillMaxWidth().heightIn(max=520.dp).verticalScroll(rememberScrollState()).padding(16.dp),verticalArrangement=Arrangement.spacedBy(7.dp)){
            StudioHint("基于 v${p.optInt("base")}。模型只提出建议；只有点「接受并保存」才改动配置。")
            val changes=p.objects("changes")
            DiffRows(changes)
            if(changes.isEmpty())StudioHint("此提议没有可审阅的改动。",true)
            HButton("接受并保存",{decide(true)},Modifier.fillMaxWidth().testTag("studio.diff.accept"),style=BtnStyle.Primary,enabled=!busy&&changes.isNotEmpty())
            HButton("拒绝此提议",{decide(false)},Modifier.fillMaxWidth().testTag("studio.diff.reject"),enabled=!busy)
        }
    }
}

@Composable internal fun StudioHistory(
    version:Int,history:List<Int>,pending:List<JSONObject>,openProposal:(JSONObject)->Unit,
    revert:(Int)->Unit,tryAB:()->Unit,export:()->Unit,dirty:Boolean
){
    StudioTitle("06 / 实验室","对照、审阅与回滚","正式设置由你决定。模型不能把修改建议直接写入角色。")
    HButton("打开 A/B 沙盒",tryAB,icon=HIcons.Play)
    StudioLabel("待审修改 · ${pending.size}")
    if(pending.isEmpty())StudioHint("没有待审提议。")
    pending.forEach{p->ListRow("审阅 ${p.objects("changes").size} 项改动",subtitle="基于 v${p.optInt("base")}",showChevron=true,onClick={openProposal(p)})}
    StudioLabel("版本记录")
    if(version==0)StudioHint("保存角色后会生成第一个版本。")
    if(dirty && version>0)StudioHint("有未保存的草稿。回滚前请先保存或舍弃草稿，以免丢失编辑。")
    history.plus(if(version>0)listOf(version) else emptyList()).distinct().sortedDescending().forEach{v->
        ListRow("版本 v"+v,value=if(v==version)"当前" else null,showChevron=v!=version&&!dirty,
            onClick=if(v!=version&&!dirty)({revert(v)}) else null)
    }
    StudioLabel("便携胶囊")
    StudioHint("保留已保存的角色和模型标识，不附带聊天、密钥、记忆或本机挂载。导入后须重新授权；分享前请核对自填的提示词。")
    HButton("导出 .hoshino-agent.zip",export,icon=HIcons.Download,enabled=version>0 && !dirty)
}
