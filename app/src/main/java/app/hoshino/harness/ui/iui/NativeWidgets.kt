package app.hoshino.harness.ui.iui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import app.hoshino.harness.core.*
import app.hoshino.harness.ui.components.*
import app.hoshino.harness.ui.theme.HoshinoTheme
import org.json.JSONArray
import org.json.JSONObject
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.util.Locale
import kotlin.math.round

internal fun showNum(d:Double):String = if(d.isFinite()) DecimalFormat("#,##0.####",DecimalFormatSymbols(Locale.ROOT)).format(d) else "—"
private fun sortedText(value:String)=value.toDoubleOrNull()
@Composable internal fun Label(s:String){Text(s,style=HoshinoTheme.type.bodyMedium,color=HoshinoTheme.colors.text)}
@Composable internal fun Chip(s:String,selected:Boolean,onClick:()->Unit) {
    HButton((if(selected)"✓ " else "")+s,onClick,style=if(selected) BtnStyle.Accent else BtnStyle.Secondary,compact=true)
}
@Composable internal fun ScrollRow(content:@Composable RowScope.()->Unit){Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp),verticalAlignment=Alignment.CenterVertically,content=content)}
@Composable private fun Detail(x:JSONObject){if(x.text("detail").isNotBlank())Note(x.text("detail"))}

@Composable internal fun NativeWidget(w:JSONObject,state:JSONObject,edit:(String,Any)->Unit,onSubmit:(JSONObject)->Unit){
    val colors=HoshinoTheme.colors;val id=w.getString("id")
    fun k(key:String)="$id:$key"
    val rows=w.objects("items")
    Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(6.dp)){
        Text(w.getString("title"),style=HoshinoTheme.type.title,color=colors.text)
        when(w.getString("type")){
            in MicroAppSchema.types -> MicroAppV2(w,state,edit)
            "comparison_matrix"->{
                val cols=w.getJSONArray("columns").strings();val ci=state.optInt(k("sort"),-1);val desc=state.optBoolean(k("down"))
                val filter=state.text(k("query"));HTextField(filter,{edit(k("query"),it.take(80))},placeholder="筛选项目或内容")
                ScrollRow{cols.forEachIndexed{i,s->Chip(s+(if(i==ci)if(desc)" ↓" else " ↑" else ""),i==ci){edit(k("down"),i==ci&&!desc);edit(k("sort"),i)}}}
                val visible=rows.filter{x->filter.isBlank()|| listOf(x.text("label"),x.text("detail")).plus(x.getJSONArray("cells").strings()).any{it.contains(filter,true)}}
                val sorted=if(ci !in cols.indices)visible else visible.sortedWith{a,b->
                    val av=a.getJSONArray("cells").getString(ci);val bv=b.getJSONArray("cells").getString(ci)
                    val n=sortedText(av);val m=sortedText(bv);val result=if(n!=null&&m!=null)n.compareTo(m)else av.compareTo(bv,true);if(desc)-result else result
                }
                if(sorted.isEmpty())Note("没有匹配结果")
                sorted.forEach{x->
                    val selected=state.text(k("row"))==x.text("id");Chip(x.text("label"),selected){edit(k("row"),if(selected)"" else x.text("id"))}
                    val cells=x.getJSONArray("cells").strings();Note(cols.zip(cells).joinToString("  ·  "){(h,v)->"$h：$v"})
                    if(selected){Detail(x); val index=cols.indices.filter{i->rows.map{it.getJSONArray("cells").getString(i)}.distinct().size>1}
                        Note(if(index.isEmpty())"这些项目没有列差异" else "差异列："+index.joinToString("、"){cols[it]})}
                }
            }
            "interactive_calculator"->{
                val vars=rows.associate{x->x.getString("id") to numericValue(x,state,k("in:"+x.getString("id")))}
                rows.forEach{x->val field=k("in:"+x.getString("id"));NumberControl(x,vars.getValue(x.getString("id"))){edit(field,it)}}
                w.objects("outputs").forEach{o->
                    val answer=SafeFormulaEval.eval(o.getString("formula"),vars)
                    Text(o.text("label")+"  "+(answer?.let(::showNum)?: "当前参数无有效结果")+" "+o.text("unit"),style=HoshinoTheme.type.title,color=colors.accent)
                }
            }
            "hotspot_diagram"->{val picked=state.text(k("point"),rows.first().getString("id"));HotspotDiagram(w,picked){edit(k("point"),it)}}
            "action_checklist"->{
                val done=rows.count{x->state.optBoolean(k("ok:"+x.getString("id")))}; Note("$done / "+rows.size+"  已完成")
                Meter(done.toFloat()/rows.size)
                rows.forEach{x->val key=k("ok:"+x.getString("id"));val checked=state.optBoolean(key)
                    Row(Modifier.fillMaxWidth().clickable{edit(key,!checked)}.padding(vertical=4.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
                        HSwitch(checked,{edit(key,it)});Column{Label(x.text("label"));Detail(x)}}
                }
            }
            "timeline_planner"->{
                val end=rows.maxOf{it.getDouble("start")+it.getDouble("duration")};val picked=state.text(k("node"))
                rows.groupBy{it.text("lane","1")}.forEach{(lane,items)->
                    Note("泳道 $lane");items.sortedBy{it.getDouble("start")}.forEach{x->
                        val start=x.getDouble("start");val duration=x.getDouble("duration");val active=x.text("id")==picked
                        Column(Modifier.fillMaxWidth().clickable{edit(k("node"),if(active)"" else x.text("id"))}.padding(vertical=4.dp)){
                            Label(x.text("label")+"   "+showNum(start)+" → "+showNum(start+duration))
                            BoxWithConstraints(Modifier.fillMaxWidth().height(7.dp).background(colors.fill,RoundedCornerShape(4.dp))){
                                Box(Modifier.offset(x=maxWidth*(start/end).toFloat()).width((maxWidth*(duration/end).toFloat()).coerceAtLeast(1.dp)).fillMaxHeight().background(if(active)colors.primary else colors.accent,RoundedCornerShape(4.dp)))
                            }
                            if(active)Detail(x)
                        }
                    }
                }
            }
            "data_chart"->{val ix=state.optInt(k("index"),0).coerceIn(rows.indices)
                SurfaceChart(w.text("chart","line"),rows,ix){edit(k("index"),it)}}
            "structured_form"->{
                val out=JSONObject()
                rows.forEach{x->
                    val fid=x.getString("id");val key=k("field:"+fid);val options=x.optJSONArray("options")?.strings().orEmpty()
                    val value:Any=when(x.text("control")){
                        "toggle"->{val v=state.optBoolean(key,x.optBoolean("value"));Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){HSwitch(v,{edit(key,it)});Label(x.text("label"))};v}
                        "slider"->{val v=numericValue(x,state,key);NumberControl(x,v){edit(key,it)};v}
                        "single"->{val v=state.text(key,x.text("value",options.first()));Label(x.text("label"));ScrollRow{options.forEach{o->Chip(o,o==v){edit(key,o)}}};v}
                        "multi"->{val chosen=(state.optJSONArray(key)?:x.optJSONArray("value")?:JSONArray()).strings();Label(x.text("label"));ScrollRow{options.forEach{o->Chip(o,o in chosen){val next=if(o in chosen)chosen-o else chosen+o;edit(key,JSONArray(next))}}};JSONArray(chosen)}
                        else->{val v=state.text(key,x.text("value"));HTextField(v,{edit(key,it.take(1000))},label=x.text("label"),singleLine=false);v}
                    };out.put(fid,value);Detail(x)
                }
                HButton("提交表单",{onSubmit(out)},style=BtnStyle.Accent,compact=true)
            }
            "tabbed_explorer"->{val picked=state.text(k("tab"),rows.first().text("id"))
                ScrollRow{rows.forEach{x->Chip(x.text("label"),picked==x.text("id")){edit(k("tab"),x.text("id"))}}}
                rows.firstOrNull{it.text("id")==picked}?.let{Detail(it)}
            }
            "diff_review_card"->{rows.forEach{x->val key=k("diff:"+x.text("id"));val expanded=state.optBoolean(key,true)
                Chip(x.text("label"),expanded){edit(key,!expanded)}
                if(expanded){
                    Text("−  "+x.text("before"),color=colors.danger,modifier=Modifier.fillMaxWidth().background(colors.dangerSoft,RoundedCornerShape(6.dp)).padding(8.dp))
                    Text("+  "+x.text("after"),color=colors.success,modifier=Modifier.fillMaxWidth().background(colors.successSoft,RoundedCornerShape(6.dp)).padding(8.dp));Detail(x)
                }
            }}
            "kpi_strip","callout_grid"->{val picked=state.text(k("metric"))
                rows.chunked(2).forEach{pair->Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                    pair.forEach{x->Column(Modifier.weight(1f).background(colors.fill,RoundedCornerShape(8.dp)).clickable{edit(k("metric"),if(picked==x.text("id"))"" else x.text("id"))}.padding(9.dp)){
                        Note(x.text("label"));Text(x.text("value")+" "+x.text("unit"),style=HoshinoTheme.type.title,color=colors.text)
                        if(x.text("id")==picked)Detail(x)
                    }}
                }}
            }
        }
    }
}

@Composable private fun Meter(progress:Float){
    val c=HoshinoTheme.colors
    Box(Modifier.fillMaxWidth().height(6.dp).background(c.fill,RoundedCornerShape(4.dp))){Box(Modifier.fillMaxWidth(progress.coerceIn(0f,1f)).fillMaxHeight().background(c.accent,RoundedCornerShape(4.dp)))}
}
private fun numericValue(x:JSONObject,state:JSONObject,key:String):Double {
    val lo=x.getDouble("min");val hi=x.getDouble("max");val default=x.optDouble("value",if(x.text("control")=="select")x.getJSONArray("options").getDouble(0)else lo)
    return state.optDouble(key,default).takeIf{it.isFinite()}?.coerceIn(lo,hi)?:default
}
@Composable private fun NumberControl(x:JSONObject,value:Double,change:(Double)->Unit){
    val lo=x.getDouble("min");val hi=x.getDouble("max");val step=x.optDouble("step",(hi-lo)/100.0)
    fun set(v:Double){change((lo+round((v-lo)/step)*step).coerceIn(lo,hi))}
    Label(x.getString("label")+"  "+showNum(value))
    when(x.text("control")){
        "stepper"->ScrollRow{HButton("−",{set(value-step)},enabled=value>lo,compact=true);HButton("+",{set(value+step)},enabled=value<hi,compact=true)}
        "select"->ScrollRow{val a=x.getJSONArray("options");(0 until a.length()).forEach{i->val n=a.getDouble(i);Chip(showNum(n),value==n){change(n)}}}
        else->HSlider(((value-lo)/(hi-lo)).toFloat().coerceIn(0f,1f),{set(lo+(hi-lo)*it)},0f..1f)
    }
}
