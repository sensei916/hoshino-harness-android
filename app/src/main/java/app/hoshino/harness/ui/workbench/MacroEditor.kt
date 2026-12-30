package app.hoshino.harness.ui.workbench

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import app.hoshino.harness.phone.*
import app.hoshino.harness.workbench.*
import app.hoshino.harness.ui.components.*
import app.hoshino.harness.ui.theme.HoshinoTheme
import org.json.JSONArray
import org.json.JSONObject

private const val FOLLOW="@follow"
private val types=listOf("动作","断言","分支")
private val fields=linkedMapOf("text" to "出现文字","gone" to "文字消失","app" to "前台包名","resource_id" to "控件 ID")
private val verbs=linkedMapOf("open_app" to "打开","tap" to "点按","long_press" to "长按","scroll" to "滚动",
    "back" to "返回","wait" to "等待","swipe" to "滑动")

internal data class StudioBlock(val id:String,val type:Int=0,val input:List<String> =listOf("""{"action":"back"}"""),
        val key:String="text",val value:String="",val yes:String=FOLLOW,val no:String=HMacro.END) {
    fun encode(next:String):JSONObject {
        val o=JSONObject().put("id",id)
        val a=yes.takeUnless { it==FOLLOW } ?: next
        val test=JSONObject().put(key,value.trim())
        return when (type) {
            0 -> o.put("steps",JSONArray(input.map { JSONObject(it) })).put("next",a)
            1 -> o.put("assert",test).put("next",a)
            else -> o.put("when",test).put("then",a).put("else",no.takeUnless { it==FOLLOW } ?: next)
        }
    }
}
internal data class MacroDraft(val name:String="",val lane:Int=1,val blocks:List<StudioBlock> = emptyList(),val rule:MacroRule=MacroRule()) {
    fun insert(type:Int):MacroDraft {
        val n=generateSequence(1){it+1}.first { i -> blocks.none { it.id=="s"+i } }
        val action=if(blocks.isEmpty())"""{"action":"open_app","app":""}""" else """{"action":"tap","target":""}"""
        return copy(blocks=blocks+StudioBlock("s"+n,type,listOf(action)))
    }
    fun validate():HMacro {
        val rows=blocks.mapIndexed { i,block->block.encode(blocks.getOrNull(i+1)?.id ?: HMacro.END) }
        return HMacro.parse(JSONObject().put("format",HMacro.FORMAT).put("name",name.trim())
            .put("lane",lane).put("blocks",JSONArray(rows)).toString())
    }
    companion object {
        fun from(m:StoredMacro):MacroDraft {
            val p=m.definition
            val list=p.blocks.mapIndexed { i,b ->
                val next=p.blocks.getOrNull(i+1)?.id ?: HMacro.END
                StudioBlock(b.id,if(b.branch)2 else if(b.condition!=null)1 else 0,
                    b.steps,b.condition?.key ?: "text",b.condition?.value.orEmpty(),
                    if(b.yes==next)FOLLOW else b.yes,b.no)
            }
            return MacroDraft(p.name,p.lane,list,m.rule)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun <K> SelectLine(items:Map<K,String>,current:K,onPick:(K)->Unit) {
    FlowRow(horizontalArrangement=Arrangement.spacedBy(6.dp),verticalArrangement=Arrangement.spacedBy(5.dp)) {
        items.forEach { (id,title)-> M4Action(title,active=id==current) { onPick(id) } }
    }
}

@Composable
private fun StepItem(json:String,update:(String)->Unit) {
    var manual by remember { mutableStateOf(false) }
    val row=runCatching { JSONObject(json) }.getOrNull()
    val action=row?.optString("action").orEmpty()
    SelectLine(verbs,action) { verb ->
        val out=JSONObject().put("action",verb)
        when(verb) {
            "open_app" -> out.put("app","")
            "tap","long_press" -> out.put("target","")
            "scroll" -> out.put("direction","down")
            "swipe" -> out.put("x",500).put("y",800).put("x2",500).put("y2",200).put("duration_ms",270)
            "wait" -> out.put("expect",JSONObject().put("text",""))
        }
        if(verb!=action) update(out.toString())
        manual=false
    }
    if(row!=null && !manual) {
        val field=when(action) {
            "open_app"->"app"
            "tap","long_press"->when { row.has("target")->"target"; row.has("resource_id")->"resource_id";else->null }
            else->null
        }
        if(field!=null) HTextField(row.optString(field),{update(row.put(field,it).toString())},
            Modifier.testTag("macro-action-value"),label=when(field){"app"->"应用名或包名";"resource_id"->"控件 ID";else->"控件文字"})
        else if(action=="scroll")SelectLine(mapOf("up" to "上","down" to "下","left" to "左","right" to "右"),row.optString("direction")) {
            update(row.put("direction",it).toString())
        }
        else if(action=="wait" && row.optJSONObject("expect")?.has("text")==true) {
            val expect=row.getJSONObject("expect")
            HTextField(expect.optString("text"),{update(row.put("expect",expect.put("text",it)).toString())},label="等这段文字出现")
        }
        else if(action!="back") M4Note(json)
    }
    if(manual || row==null)HTextField(json,update,label="单步 JSON",mono=true,singleLine=false,minLines=2)
    M4Action(if(manual)"收起参数" else "高级参数") { manual=!manual }
}

@Composable
private fun BlockEditor(index:Int,block:StudioBlock,later:List<String>,onChange:(StudioBlock?)->Unit) {
    val choices=mapOf(FOLLOW to "下一步",HMacro.END to "完成",HMacro.FAIL to "失败")+later.associateWith { "转到 "+it }
    M4Card(Modifier.fillMaxWidth().testTag("macro-block-"+block.id)) {
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
            M4Label((index+1).toString().padStart(2,'0')+"   "+types[block.type]+"  ·  "+block.id)
            M4Action("移除") { onChange(null) }
        }
        if(block.type==0) {
            block.input.forEachIndexed { i,line ->
                if(i>0)Hairline()
                key(block.id,i) { StepItem(line) { next->
                    onChange(block.copy(input=block.input.toMutableList().also { it[i]=next }))
                } }
            }
        } else {
            SelectLine(fields,block.key) { onChange(block.copy(key=it)) }
            HTextField(block.value,{onChange(block.copy(value=it))},Modifier.testTag("macro-condition-"+block.id),
                label=fields[block.key],placeholder=if(block.key=="app")"例如 org.example.notes" else "完全匹配")
            if(block.type==1)M4Note("条件未满足时，结束本次运行。")
        }
        M4Note(if(block.type==2)"若满足" else "完成后")
        SelectLine(choices,block.yes) { onChange(block.copy(yes=it)) }
        if(block.type==2){
            M4Note("否则")
            SelectLine(choices,block.no) { onChange(block.copy(no=it)) }
        }
    }
}

@Composable
internal fun MacroRuleEditor(r:MacroRule,update:(MacroRule)->Unit) {
    M4Card(Modifier.fillMaxWidth()) {
        M4Label("运行条件")
        SelectLine(MacroEvent.entries.associateWith { it.title },r.kind) { kind ->
            if(kind!=r.kind)update(MacroRule(kind,if(kind==MacroEvent.Cron)"0 8 * * *" else ""))
        }
        if(r.kind==MacroEvent.Notice)HTextField(r.app,{update(r.copy(app=it))},label="仅匹配此应用的包名")
        if(r.kind !in setOf(MacroEvent.Charging,MacroEvent.Manual)) {
            val label=when(r.kind) {
                MacroEvent.Cron->"Cron · 分 时 日 月 星期"
                MacroEvent.Wifi->"Wi-Fi 名称（SSID）"
                else->"匹配文字或简短正则表达式"
            }
            HTextField(r.filter,{update(r.copy(filter=it))},label=label)
        }
        val note=when(r.kind) {
            MacroEvent.Manual->"只有你主动运行时才会执行。"
            MacroEvent.Charging->"从未充电切换为充电时运行。"
            MacroEvent.Wifi->"按网络名称精确匹配。需系统允许读取位置，名称不可见时跳过。"
            MacroEvent.Cron->"使用手机时区。系统休眠可能延迟运行，延迟超过 15 分钟时跳过。"
            MacroEvent.Notice->"需要通知使用权。仅本机匹配指定来源，不保存或转发通知内容。"
            MacroEvent.Clipboard->"仅在此应用前台有焦点时匹配文本，忽略敏感标记，不存储剪贴板内容。"
        }
        M4Note(note)
        if(r.kind!=MacroEvent.Manual) {
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
                Text("启用本地触发",style=HoshinoTheme.type.caption,color=HoshinoTheme.colors.text)
                HSwitch(r.enabled,{update(r.copy(enabled=it))})
            }
            M4Note("自动运行沿用无审批模式。其他审批模式下，请手动运行。")
        }
    }
}

@Composable
internal fun MacroEditor(value:MacroDraft,onValue:(MacroDraft)->Unit,busy:Boolean,save:()->Unit) {
    M4Card(Modifier.fillMaxWidth()) {
        HTextField(value.name,{onValue(value.copy(name=it.take(64)))},Modifier.testTag("macro-name"),label="宏名称")
        M4Note("只操作所选虚拟屏。不会在主屏上执行。")
        SelectLine((1..3).associateWith { "屏 "+it },value.lane) { onValue(value.copy(lane=it)) }
    }
    value.blocks.forEachIndexed { i,b ->
        key(b.id) { BlockEditor(i,b,value.blocks.drop(i+1).map { it.id }) { next->
            onValue(value.copy(blocks=value.blocks.toMutableList().also { if(next==null)it.removeAt(i) else it[i]=next }))
        } }
    }
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
        types.forEachIndexed { i,n->
            M4Action("＋"+n,Modifier.weight(1f).testTag("macro-add-"+i),enabled=value.blocks.size<24) { onValue(value.insert(i)) }
        }
    }
    MacroRuleEditor(value.rule) { onValue(value.copy(rule=it)) }
    M4Action("保存宏",Modifier.fillMaxWidth().testTag("macro-save"),active=true,
        enabled=!busy && value.name.isNotBlank() && value.blocks.isNotEmpty(),click=save)
}
