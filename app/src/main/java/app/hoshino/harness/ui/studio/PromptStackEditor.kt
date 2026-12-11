package app.hoshino.harness.ui.studio

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.hoshino.harness.ui.components.*
import app.hoshino.harness.ui.theme.*
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToInt

internal fun reordered(rows:List<JSONObject>, key:String, to:Int):List<JSONObject> {
    val from=rows.indexOfFirst{it.optString("key")==key};if(from<0)return rows
    return rows.toMutableList().apply{val row=removeAt(from);add(to.coerceIn(0,size),row)}
}
@Composable internal fun PromptStackEditor(profile:JSONObject,compiled:JSONObject?,edit:Change){
    val c=HoshinoTheme.colors;val t=HoshinoTheme.type
    val rows=profile.objects("layers")
    val statistics=compiled?.objects("layers").orEmpty().associateBy{it.optString("key")}
    val total=compiled?.optInt("tokens")?:0
    var expanded by remember{mutableStateOf<String?>(null)}
    var all by remember{mutableStateOf(false)}
    var dragKey by remember{mutableStateOf<String?>(null)}
    var target by remember{mutableIntStateOf(-1)}
    val update by rememberUpdatedState(edit)
    fun move(k:String,to:Int){edit{put("layers",JSONArray(reordered(objects("layers"),k,to)))}}
    fun set(k:String, fn:JSONObject.()->Unit){edit{objects("layers").first{it.optString("key")==k}.fn()}}
    StudioTitle("02 / 提示词","逐层建立优先级","上方的层最先注入。拖动左侧把手排序；点层名可编辑源码。")
    HCard(contentPadding=PaddingValues(6.dp)){
        rows.forEachIndexed{index,row->key(row.optString("key")){
            val k=row.optString("key");val heading=layerNames[k]?:k;val enabled=row.optBoolean("enabled",true)
            if(dragKey!=null && target==index && dragKey!=k)Hairline(color=c.accent)
            Row(Modifier.fillMaxWidth().height(58.dp).then(if(k==dragKey)Modifier.background(c.accentSoft) else Modifier),verticalAlignment=Alignment.CenterVertically){
                Box(Modifier.size(40.dp,54.dp).semantics{contentDescription="拖动调整"+heading+"的顺序"}.pointerInput(k,index,rows.size){
                    var accumulated=0f
                    detectVerticalDragGestures(onDragStart={dragKey=k;target=index;accumulated=0f},onDragCancel={dragKey=null;target=-1},onDragEnd={
                        if(target>=0 && target!=index)update{put("layers",JSONArray(reordered(objects("layers"),k,target)))}
                        dragKey=null;target=-1
                    }){p,dy->p.consume();accumulated+=dy;target=(index+(accumulated/(58.dp.toPx())).roundToInt()).coerceIn(0,rows.lastIndex)}
                },contentAlignment=Alignment.Center){HIcon(HIcons.Menu,size=15.dp,tint=layerColors[layerNames.keys.indexOf(k).coerceAtLeast(0)])}
                Column(Modifier.weight(1f)){
                    Pill(heading,selected=expanded==k,onClick={expanded=if(expanded==k)null else k})
                }
                Text(if(total>0)"${(statistics[k]?.optInt("tokens")?:0)*100/total}%" else "·",style=t.codeSmall,color=c.text2)
                Spacer(Modifier.width(6.dp));HSwitch(enabled,{v->set(k){put("enabled",v)}})
            }
            if(index!=rows.lastIndex)Hairline()
        }}
    }
    expanded?.let{k->
        val row=rows.firstOrNull{it.optString("key")==k}?:return@let;val index=rows.indexOf(row)
        StudioLabel(layerNames[k]?:k)
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
            HButton("上移",{move(k,index-1)},compact=true,enabled=index>0,icon=HIcons.ArrowUp)
            HButton("下移",{move(k,index+1)},compact=true,enabled=index<rows.lastIndex,icon=HIcons.ArrowDown)
        }
        if(k=="persona")ToggleRow("锁定手动文本",row.optBoolean("locked"),{yes->set(k){
            if(yes && optString("text").isEmpty())put("text",statistics[k]?.optString("text").orEmpty().take(6000))
            put("locked",yes)
        }},"关闭时，性格文本随雷达和规则自动更新。")
        if(k!="persona" || row.optBoolean("locked")) HTextField(row.optString("text"),{v->set(k){put("text",v.take(6000))}},Modifier.testTag("studio.layer.text"),label="源码",singleLine=false,minLines=3,mono=true)
        if(k=="skills") StudioReferences(row.optString("text")){text->set(k){put("text",text)}}
        StudioHint("此层的实际编译文本 · ${statistics[k]?.optInt("tokens")?:0} 个词元（估算）")
        Text(statistics[k]?.optString("text").orEmpty().ifBlank { "该层未启用或没有内容。" }, style=t.codeSmall, color=c.text)
    }
    HButton(if(all)"收起完整源码" else "查看完整源码",{all=!all},icon=HIcons.Braces,compact=true)
    if(all)Text(compiled?.optString("prompt").orEmpty(),style=t.codeSmall,color=c.text)
}

@Composable internal fun TokenBudget(compiled:JSONObject?, modelContext:Int?) {
    val c=HoshinoTheme.colors;val t=HoshinoTheme.type
    val layers=compiled?.objects("layers").orEmpty();val total=compiled?.optInt("tokens")?:0
    val context=modelContext?.takeIf{it>0};val fraction=context?.let{total.toDouble()/it};val warning=(fraction?:0.0)>.25
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
        Text(if(compiled==null)"正在估算…" else "提示词 · ${formatTokens(total)} 词元",style=t.caption,color=if(warning)c.warning else c.text)
        Spacer(Modifier.weight(1f))
        Text(if(context==null)"模型上下文未知" else "${(fraction!!*100).roundToInt()}% / ${formatTokens(context)}",style=t.footnote,color=if(warning)c.warning else c.text2)
    }
    Canvas(Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(3.dp)).testTag("studio.budget").semantics{contentDescription="图层词元预算"}){
        drawRect(c.fill);var x=0f
        // Without a declared model limit the chart only shows the layer split; never invent a window.
        val denom=(context?:total).coerceAtLeast(1).toFloat()
        layers.forEach { l->
            val w=(size.width*l.optInt("tokens").coerceAtLeast(0)/denom).coerceAtMost((size.width-x).coerceAtLeast(0f))
            if(w>0f)drawRect(layerColors[layerNames.keys.indexOf(l.optString("key")).coerceAtLeast(0)],Offset(x,0f),Size(w,size.height))
            x+=w
        }
    }
    if(warning)StudioHint("已超过模型上下文的四分之一，长对话的可用空间会变小。",true)
}


internal data class StudioReference(val kind:String,val id:String,val title:String) {
    val line:String get()=(if(kind=="skill")"可按需使用已安装技能：" else "可按需参考已保存工作流：")+id+"（沿用当前会话权限）"
}
internal fun toggleStudioReference(source:String,ref:StudioReference):String?{
    if(ref.kind !in setOf("skill","workflow") || !ref.id.matches(Regex("[\\p{L}\\p{Nd}._@:/-]{1,128}")))return null
    val lines=source.lines()
    val result=if(ref.line in lines)lines.filterNot{it==ref.line}.joinToString("\n") else if(source.isEmpty())ref.line else source.trimEnd('\n')+"\n"+ref.line
    return result.takeIf{it.length<=6000}
}
/** Insert only installed identities into this layer. Neither selecting a skill nor listing a
 * workflow executes it, copies its content, or adds to the agent's permissions. */
@Composable private fun StudioReferences(source:String,change:(String)->Unit){
    val client=app.hoshino.harness.core.Hoshino.client
    val skills by client.skills.collectAsState()
    var panel by remember{mutableStateOf(false)}
    HButton("选择已安装的技能或流程",{panel=true},icon=HIcons.Plug,compact=true)
    if(!panel)return
    var workflows by remember{mutableStateOf(listOf<StudioReference>())};var status by remember{mutableStateOf("读取本机工作流…")}
    var problem by remember{mutableStateOf<String?>(null)}
    LaunchedEffect(client){
        try{val list=(client as? app.hoshino.harness.core.DshHarnessClient)?.control("workflows",obj("op" to "list"))
            workflows=list?.objects("items").orEmpty().mapNotNull{o->o.optString("id").takeIf{it.isNotBlank()}?.let{StudioReference("workflow",it,o.optString("title",it))}}
            status=if(list==null)"本机工作流当前不可用。" else if(workflows.isEmpty())"没有已保存的工作流。" else ""
        }catch(e:Exception){bypassCancellation(e);status="本机工作流当前不可读，已安装的技能仍可选择。"}
    }
    HSheet({panel=false},title="关联本机资源"){
        Column(Modifier.fillMaxWidth().heightIn(max=410.dp).verticalScroll(rememberScrollState()).padding(16.dp),verticalArrangement=Arrangement.spacedBy(7.dp)){
            StudioHint("只加入一条可见引用，不会运行流程或增加权限。再次点选即可撤掉引用。")
            problem?.let{StudioHint(it,true)}
            val enabled=skills.filter{it.enabled}.map{StudioReference("skill",it.id,it.name)}
            for((title,items) in listOf("已启用的技能" to enabled,"已保存的工作流" to workflows)){
                StudioLabel(title)
                if(title=="已启用的技能" && items.isEmpty())StudioHint("没有已启用的技能。")
                if(title=="已保存的工作流" && status.isNotEmpty())StudioHint(status)
                items.forEach{ref->ListRow(ref.title,subtitle=ref.id,value=if(ref.line in source.lines())"已关联" else null,onClick={
                    val next=toggleStudioReference(source,ref)
                    if(next==null)problem="资源标识无效或图层已满；原文本没有改变。" else{problem=null;change(next)}
                })}
            }
        }
    }
}
