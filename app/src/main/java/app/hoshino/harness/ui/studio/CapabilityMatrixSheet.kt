package app.hoshino.harness.ui.studio

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.hoshino.harness.core.*
import app.hoshino.harness.squad.SquadReasoning
import app.hoshino.harness.ui.components.*
import app.hoshino.harness.ui.theme.*
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToInt

internal data class StudioModel(val ref:ModelRef,val label:String,val provider:String,val protocol:String,val levels:List<String>,val context:Int?)
internal fun studioModels(providers:List<Provider>):List<StudioModel> = providers.filter{it.enabled}.flatMap{p->
    p.models.map{m->StudioModel(ModelRef(p.id,m.id),m.displayName.ifBlank{m.id},p.name,p.protocol.name,SquadReasoning.choices(m,p),m.contextLength.takeIf{it>0})}
}

@Composable internal fun ModelModule(profile:JSONObject,models:List<StudioModel>,edit:Change) {
    val c=HoshinoTheme.colors;val t=HoshinoTheme.type
    val chosen=profile.optJSONObject("primary")?.ref()
    val backups=profile.objects("fallback").map{it.ref()}
    var slot by remember{mutableIntStateOf(-1)};var advanced by remember{mutableStateOf(false)}
    fun display(ref:ModelRef?)=ref?.let{r->models.find{it.ref==r}?.let{it.provider+" / "+it.label}?:r.modelId+" · 当前不可用"}?:"未指定"
    fun choose(i:Int,ref:ModelRef?) {
        edit{
            if(i==0)put("primary",ref?.toObj()?:JSONObject.NULL)
            else {
                val xs=objects("fallback").toMutableList()
                if(ref==null){if(i-1<xs.size)xs.removeAt(i-1)}else if(i-1<xs.size)xs[i-1]=ref.toObj() else if(xs.size<2)xs.add(ref.toObj())
                put("fallback",JSONArray(xs))
            }
        }
        slot=-1
    }
    StudioTitle("03 / 模型","选择模型与推理方式","一次回复只走一个模型。备援按顺序接手可重试故障，不代表额外并发。")
    HCard {
        ListRow("主模型",subtitle=display(chosen),showChevron=true,onClick={slot=0})
        backups.forEachIndexed { i,ref-> Hairline();ListRow("备援 ${i+1}",subtitle=display(ref),showChevron=true,onClick={slot=i+1}) }
        if(backups.size<2)HButton("添加备援模型",{slot=backups.size+1},icon=HIcons.Plus,style=BtnStyle.Ghost,compact=true)
    }
    val stops=ReasoningEffort.entries;val level=ReasoningEffort.parse(profile.optString("reasoning"))?:ReasoningEffort.Off
    StudioLabel("推理深度 · ${level.label}")
    HSettingsSlider(stops.indexOf(level).toFloat(),{n->edit{put("reasoning",stops[n.roundToInt().coerceIn(0,stops.lastIndex)].key)}},0f..stops.lastIndex.toFloat(),steps=stops.size-2)
    val model=models.firstOrNull{it.ref==chosen}
    val advertised=model?.levels.orEmpty().filter{it in listOf("off","minimal","low","medium","high","xhigh","max","ultra")}.distinct()
    Text(when {
        model==null->"尚无可核对的主模型。"
        advertised.isEmpty()->"模型未声明原生档位；实际下发参数以试跑回执为准。"
        else->{
            val wire=if(level==ReasoningEffort.Ultra)advertised.lastOrNull{it!="off"} else level.key.takeIf{it in advertised}
            "可用档位："+advertised.joinToString(" / ")+"。所选档将"+(wire?.let{"发送 "+it} ?: "沿用模型默认值")+"。"
        }
    },style=t.caption,color=c.text2)
    HButton(if(advanced)"收起高级参数" else "高级参数",{advanced=!advanced},icon=HIcons.Settings,compact=true)
    if(advanced){
        HTextField(if(profile.isNull("outputCap"))"" else profile.optInt("outputCap").toString(),{s->
            if(s.isBlank())edit{put("outputCap",JSONObject.NULL)} else s.filter(Char::isDigit).toIntOrNull()?.takeIf{it in 1..2_000_000}?.let{n->edit{put("outputCap",n)}}
        },label="最大输出词元",placeholder="留空，由模型决定",keyboardType=KeyboardType.Number)
        ToggleRow("保留加密推理上下文",profile.optBoolean("encrypted"),{v->edit{put("encrypted",v)}},"仅在所用协议支持时生效，不显示私有推理内容。")
    }
    if(slot>=0)HSheet({slot=-1},title=if(slot==0)"选择主模型" else "选择备援"){
        Column(Modifier.fillMaxWidth().heightIn(max=460.dp).verticalScroll(rememberScrollState()).padding(16.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
            if(models.isEmpty())StudioHint("没有可用模型。可先在设置中配置并启用供应商。")
            val elsewhere=buildList{if(slot!=0 && chosen!=null)add(chosen);backups.forEachIndexed{i,r->if(i+1!=slot)add(r)}}
            models.filterNot{it.ref in elsewhere}.forEach{m->ListRow(m.label,subtitle=m.provider+" · "+m.ref.modelId,value=if((if(slot==0)chosen else backups.getOrNull(slot-1))==m.ref)"已选" else null,onClick={choose(slot,m.ref)})}
            if(slot==0 && chosen!=null || slot>0 && slot<=backups.size)HButton("清除此项",{choose(slot,null)},style=BtnStyle.Ghost)
        }
    }
}

private val groups=linkedMapOf("files" to "代码与文件","network" to "网络检索","device" to "手机控制与虚拟屏","mcp" to "MCP 外部服务","plugins" to "官方插件")
private val grants=linkedMapOf("off" to "禁用","read" to "只读","ask" to "需审批","auto" to "自主")
@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun CapabilityMatrixSheet(profile:JSONObject,edit:Change){
    val c=HoshinoTheme.colors;val t=HoshinoTheme.type
    var auto by remember{mutableStateOf<String?>(null)}
    fun set(k:String,v:String){edit{val o=optJSONObject("capabilities")?:JSONObject();o.put(k,v);put("capabilities",o)}}
    StudioTitle("04 / 权限","能力与边界","这是角色能使用的上限。系统授权和不可逆操作审批始终优先。")
    HCard {
        groups.entries.forEachIndexed{i,(k,title)->
            if(i>0){Spacer(Modifier.height(9.dp));Hairline();Spacer(Modifier.height(9.dp))}
            Text(title,style=t.bodyMedium,color=c.text)
            val mode=profile.optJSONObject("capabilities")?.optString(k,"off")?:"off"
            FlowRow(horizontalArrangement=Arrangement.spacedBy(4.dp),verticalArrangement=Arrangement.spacedBy(3.dp)){
                grants.forEach{(v,n)->Pill(n,selected=mode==v,color=when(v){"read"->c.accent;"ask"->c.warning;"auto"->c.success;else->c.text2},onClick={if(v=="auto" && mode!=v)auto=k else set(k,v)})}
            }
        }
    }
    ToggleRow("隔离写入",profile.optBoolean("isolated"),{v->edit{put("isolated",v)}},"在独立工作副本里修改，不把角色的试改直接写回原文件。")
    auto?.let{k->HDialog("允许「${groups[k]}」自主执行？",{auto=null},confirmText="设置为自主",onConfirm={set(k,"auto");auto=null}){
        StudioHint("此选择只调整角色内部偏好，不能跳过系统的审批、文件范围和危险操作拦截。保存角色后才生效。")
    }}
}
