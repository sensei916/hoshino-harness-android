package app.hoshino.harness.ui.iui

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.hoshino.harness.core.objects
import app.hoshino.harness.core.text
import app.hoshino.harness.ui.components.HTextField
import app.hoshino.harness.ui.theme.HIcons
import app.hoshino.harness.ui.theme.HoshinoTheme
import app.hoshino.harness.ui.workbench.M4Action
import app.hoshino.harness.ui.workbench.M4Label
import app.hoshino.harness.ui.workbench.M4Mint
import org.json.JSONObject
import kotlin.math.round

@Composable
internal fun MicroAppV2(widget: JSONObject, state: JSONObject, edit: (String, Any) -> Unit) {
    val c = HoshinoTheme.colors
    val style = HoshinoTheme.type
    val type=widget.getString("type")
    val rows=widget.objects("items")
    val namespace=widget.getString("id")+":native:"
    val selected=state.text(namespace+"selected", rows.firstOrNull { it.optBoolean("value") }?.text("id") ?: rows.first().text("id"))
    when(type) {
        "sparkline" -> {
            val values=rows.map { it.getDouble("value") }
            val high=values.max()
            val low=values.min()
            val labels=rows.joinToString(", ") { it.text("label")+" "+it.text("value") }
            val ink=M4Mint
            Canvas(Modifier.fillMaxWidth().height(78.dp).semantics { contentDescription=labels }) {
                fun xy(i:Int)=Offset(6f+(size.width-12f)*i/(values.size-1).coerceAtLeast(1),
                    size.height-6f-(size.height-12f)*((values[i]-low)/(high-low).coerceAtLeast(1e-10)).toFloat())
                for (i in values.indices) {
                    if (i>0) drawLine(ink,xy(i-1),xy(i),4f,StrokeCap.Round)
                    drawCircle(ink,6f,xy(i))
                }
            }
            Note("最低 ${showNum(low)}   ·   最高 ${showNum(high)}")
        }
        "pill_group" -> ScrollRow {
            rows.forEach { row ->
                val key=namespace+row.text("id")
                Chip(row.text("label"),state.optBoolean(key)) { edit(key,!state.optBoolean(key)) }
            }
        }
        "selection_tabs" -> {
            ScrollRow { rows.forEach { row ->
                val id=row.text("id")
                Chip(row.text("label"),id==selected) {edit(namespace+"selected",id)}
            } }
            val active=rows.firstOrNull { it.text("id")==selected } ?: rows.first()
            Label(active.text("value",active.text("detail")))
        }
        else -> rows.forEachIndexed { i,row ->
            val id=row.getString("id")
            val key=namespace+id
            val label=row.getString("label")
            val description=row.text("detail")
            val text=row.text("value",description.ifEmpty { label })
            val mark=state.optBoolean(key,row.optBoolean("value",false))
            when(type) {
                "text_block" -> SelectionContainer { Text(text,style=style.body,color=c.text) }
                "headline" -> Text(text,style=style.headline,color=c.text)
                "quote" -> Row(Modifier.background(c.fill,RoundedCornerShape(10.dp)).padding(10.dp)) {
                    Text("“ ",color=M4Mint,style=style.headline);Text(text,style=style.body,color=c.text2)
                }
                "inline_code" -> SelectionContainer {
                    Text(text,Modifier.fillMaxWidth().background(c.fill,RoundedCornerShape(8.dp)).padding(12.dp),
                        style=style.codeSmall,color=c.text)
                }
                "divider" -> Row(verticalAlignment=Alignment.CenterVertically) {
                    HorizontalDivider(Modifier.weight(1f),color=c.line)
                    Spacer(Modifier.width(8.dp));Note(label);Spacer(Modifier.width(8.dp))
                    HorizontalDivider(Modifier.weight(1f),color=c.line)
                }
                "key_value" -> Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                    Text(label,Modifier.weight(1f),color=c.text2,style=style.caption)
                    Text(text,color=c.text,style=style.bodyMedium)
                }
                "progress_bar","slider","counter","number_input" -> NumericItem(row,type,state,key,edit)
                "switch","single_choice","multi_choice","step_list" -> {
                    fun change() {
                        if (type=="single_choice") edit(namespace+"selected",id) else edit(key,!mark)
                    }
                    Row(Modifier.fillMaxWidth().clickable {change()}.heightIn(min=45.dp),verticalAlignment=Alignment.CenterVertically) {
                        if (type=="step_list") {M4Label("${i+1}");Spacer(Modifier.width(10.dp))}
                        Column(Modifier.weight(1f)) { Label(label);if(description.isNotEmpty())Note(description) }
                        when(type) {
                            "switch" -> Switch(mark,{change()})
                            "single_choice" -> RadioButton(id==selected,{change()})
                            else -> Checkbox(mark,{change()})
                        }
                    }
                }
                "rating" -> {
                    val rating=state.optInt(key,row.optInt("value")).coerceIn(0,5)
                    Label(label)
                    Row { for (j in 1..5) TextButton(onClick={edit(key,if(j==rating)0 else j)},modifier=Modifier.weight(1f),
                        contentPadding=PaddingValues(0.dp)) {
                        Text(if(j<=rating)"★" else "☆",color=if(j<=rating)c.warning else c.text3,style=style.headline,
                            modifier=Modifier.semantics { contentDescription="${j} 星" })
                    } }
                }
                "text_input" -> {
                    Label(label)
                    HTextField(state.text(key,row.text("value")),{edit(key,it.take(1000))},placeholder=description.ifEmpty { label })
                }
                "accordion" -> {
                    M4Action((if(mark)"收起  " else "展开  ")+label,Modifier.fillMaxWidth(),active=mark) {edit(key,!mark)}
                    if(mark)Note(text)
                }
                "copy_text" -> {
                    val ctx=LocalContext.current
                    SelectionContainer { Label(text) }
                    M4Action("复制 ${label}",icon=HIcons.Copy) {
                        ctx.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(label,text))
                    }
                }
            }
        }
    }
}

@Composable
private fun NumericItem(row:JSONObject,type:String,state:JSONObject,key:String,edit:(String,Any)->Unit) {
    val low=row.optDouble("min",0.0)
    val high=row.optDouble("max",100.0)
    val step=row.optDouble("step",if(type=="counter")1.0 else (high-low)/100)
    val n=state.optDouble(key,row.optDouble("value",low)).coerceIn(low,high)
    val normalized=((n-low)/(high-low)).toFloat()
    Row(verticalAlignment=Alignment.CenterVertically) {
        Text(row.text("label"),Modifier.weight(1f),style=HoshinoTheme.type.caption,color=HoshinoTheme.colors.text2)
        Text(showNum(n)+" "+row.text("unit"),color=M4Mint,fontWeight=FontWeight.SemiBold)
    }
    when(type) {
        "progress_bar" -> LinearProgressIndicator(progress={normalized},modifier=Modifier.fillMaxWidth(),color=M4Mint)
        "slider" -> Slider(value=normalized,onValueChange={edit(key,(low+round(it*(high-low)/step)*step).coerceIn(low,high))})
        "number_input" -> {
            var raw by remember(key) { mutableStateOf(n.toString()) }
            val value=raw.toDoubleOrNull()
            HTextField(raw,{ s ->
                raw=s.take(24)
                raw.toDoubleOrNull()?.takeIf { it.isFinite() && it in low..high }?.let {edit(key,it)}
            },placeholder=row.text("label"))
            if(value==null||value !in low..high)Note("范围 ${showNum(low)} – ${showNum(high)}")
        }
        "counter" -> Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            M4Action("−",Modifier.weight(1f),enabled=n>low) {edit(key,(n-step).coerceAtLeast(low))}
            M4Action("+",Modifier.weight(1f),enabled=n<high,active=true) {edit(key,(n+step).coerceAtMost(high))}
        }
    }
}
