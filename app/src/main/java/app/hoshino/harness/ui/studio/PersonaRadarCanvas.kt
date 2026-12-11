package app.hoshino.harness.ui.studio

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.hoshino.harness.ui.components.*
import app.hoshino.harness.ui.theme.*
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.*

internal val axes=listOf("极简短答" to "深度长文","温和安抚" to "毒舌直球","严守事实" to "激进发散","直接给答案" to "先反问澄清","学术严谨" to "轻松口语","快速原型" to "工程洁癖")
private val shortAxes=listOf("篇幅","语气","发散","澄清","语体","工程")
private val presetRules=listOf("禁止开场寒暄","禁止 TODO/假代码","先结论后细节","不确定必须标明假设","回复优先用 Intelligent UI 卡片")
private fun unit(i:Int):Offset {
    val angle= -PI/2+i*PI/3
    return Offset(cos(angle).toFloat(),sin(angle).toFloat())
}
internal fun projectRadar(axis:Int,point:Offset,center:Offset,radius:Float):Int {
    if(radius<=0f)return 0
    val d=point-center;val u=unit(axis)
    return (100*(d.x*u.x+d.y*u.y)/radius).roundToInt().coerceIn(0,100)
}
internal fun pickAxis(point:Offset,center:Offset,radius:Float,values:List<Int>,last:Int):Int {
    val d=point-center
    if(d.getDistance()<radius*.06f)return last
    // Angle chooses the intended axis even when several vertices coincide at zero.
    return (0..5).minBy { i->
        val u=unit(i);val angular=(1-(d.x*u.x+d.y*u.y)/d.getDistance()).coerceAtLeast(0f)
        angular*radius+abs(d.getDistance()-radius*values[i]/100f)*.04f
    }
}

@Composable internal fun PersonaRadarCanvas(values:List<Int>, active:Int, onEdit:(Int,Int)->Unit, modifier:Modifier=Modifier) {
    val c=HoshinoTheme.colors
    val latestValues by rememberUpdatedState(values);val latestActive by rememberUpdatedState(active);val change by rememberUpdatedState(onEdit)
    BoxWithConstraints(modifier.fillMaxWidth().height(190.dp),contentAlignment=Alignment.Center){
        val span=minOf(maxWidth,maxHeight);val radiusDp=span*.355f
        Canvas(Modifier.fillMaxSize().testTag("studio.radar").semantics{contentDescription="六维性格雷达，拖动顶点或使用下方滑块"}
            .pointerInput(Unit){awaitEachGesture {
                val down=awaitFirstDown()
                val center=Offset(size.width/2f,size.height/2f);val radius=minOf(size.width,size.height)*.355f
                if((down.position-center).getDistance()>radius+24.dp.toPx())return@awaitEachGesture
                val axis=pickAxis(down.position,center,radius,latestValues,latestActive)
                down.consume();change(axis,projectRadar(axis,down.position,center,radius))
                do{
                    val event=awaitPointerEvent()
                    val p=event.changes.firstOrNull{it.id==down.id}?:break
                    if(!p.pressed)break
                    p.consume();change(axis,projectRadar(axis,p.position,center,radius))
                }while(true)
            }}) {
            val r=size.minDimension*.355f
            fun path(points:List<Offset>)=Path().apply{moveTo(points[0].x,points[0].y);points.drop(1).forEach{lineTo(it.x,it.y)};close()}
            for(ring in 1..4)drawPath(path((0..5).map{center+unit(it)*(r*ring*.25f)}),c.line,style=Stroke(1.dp.toPx()))
            for(i in 0..5)drawLine(c.line,center,center+unit(i)*r,1.dp.toPx())
            val vertices=values.mapIndexed{i,v->center+unit(i)*(r*v/100f)}
            val p=path(vertices);drawPath(p,c.accent.copy(alpha=.16f));drawPath(p,c.accent,style=Stroke(1.8.dp.toPx()))
            vertices.forEachIndexed { i,v->if(i==active)drawCircle(c.accent.copy(alpha=.18f),9.dp.toPx(),v);drawCircle(c.surface,4.5.dp.toPx(),v);drawCircle(c.accent,3.dp.toPx(),v) }
        }
        shortAxes.forEachIndexed{i,label->val u=unit(i);Text(label,Modifier.offset(x=(radiusDp+20.dp)*u.x,y=(radiusDp+15.dp)*u.y),color=if(i==active)c.accent else c.text2,style=HoshinoTheme.type.footnote)}
    }
}

@Composable internal fun PersonaModule(profile:JSONObject,compile:JSONObject?,change:Change,tryOne:()->Unit){
    val c=HoshinoTheme.colors;val t=HoshinoTheme.type
    var active by remember {mutableIntStateOf(0)}
    val values=profile.radar()
    fun update(i:Int,n:Int){active=i;change{val now=radar().toMutableList();now[i]=n;put("radar",JSONArray(now))}}
    StudioTitle("01 / 人格","它怎样和你说话？","拖动雷达的顶点。六个方向都能连续调整，不需要调用模型。")
    HCard {
        PersonaRadarCanvas(values,active,::update)
        axes.forEachIndexed{i,(low,high)->
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){Text(low,style=t.caption,color=c.text2);Spacer(Modifier.weight(1f));Text(values[i].toString(),style=t.codeSmall,color=if(i==active)c.accent else c.text3);Spacer(Modifier.weight(1f));Text(high,style=t.caption,color=c.text2)}
            HSettingsSlider(values[i].toFloat(),{update(i,it.roundToInt())},0f..100f)
        }
    }
    StudioLabel("行为硬规则")
    val rules=profile.strings("rules")
    OptionRow((presetRules+rules).distinct().map{it to it},{it in rules}){rule->if(rule in rules || rules.size<24)change{put("rules",JSONArray(strings("rules").toggle(rule)))}}
    var custom by remember {mutableStateOf("")}
    HTextField(custom,{custom=it.take(180)},label="自定义禁令",placeholder="例如：不要用结论替代论据")
    HButton("加入规则",{val v=custom.trim();change{put("rules",JSONArray((strings("rules")+v).distinct()))};custom=""},compact=true,enabled=custom.isNotBlank() && custom.trim() !in rules && rules.size<24)
    HCard {
        Text("本地语气预览",color=c.accent,style=t.eyebrow)
        Spacer(Modifier.height(5.dp))
        Text(compile?.optString("preview")?.takeIf{it.isNotBlank()}?:"等待本地编译…",style=t.body,color=c.text)
    }
    HButton("真模型试一句",tryOne,style=BtnStyle.Secondary,icon=HIcons.Message)
}
