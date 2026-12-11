package app.hoshino.harness.ui.iui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asComposePath
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.graphics.PathParser
import app.hoshino.harness.core.*
import app.hoshino.harness.ui.theme.HoshinoTheme
import org.json.JSONObject
import kotlin.math.*

@Composable internal fun HotspotDiagram(w:JSONObject,sel:String,set:(String)->Unit){
    val c=HoshinoTheme.colors;val rows=w.objects("items")
    val paths=remember(w.toString()){w.optJSONArray("paths")?.strings()?.mapNotNull{s->runCatching{
        val nums=Regex("""[-+]?(?:\d+(?:\.\d+)?|\.\d+)(?:[eE][+-]?\d+)?""").findAll(s)
        require(nums.all{it.value.toDoubleOrNull()?.let{n->n.isFinite()&&abs(n)<=10000}==true})
        PathParser.createPathFromPathData(s)?.asComposePath()
    }.getOrNull()}.orEmpty()}
    Canvas(Modifier.fillMaxWidth().height(184.dp).background(c.fill,RoundedCornerShape(12.dp))
        .semantics{contentDescription="可点击的结构图，亦可使用下方的标签"}
        .pointerInput(w.toString()){detectTapGestures{p->
            val side=min(size.width,size.height).toFloat();val left=(size.width-side)/2;val top=(size.height-side)/2
            val closest=rows.minByOrNull{x->hypot(x.getDouble("x")*side/100+left-p.x,x.getDouble("y")*side/100+top-p.y)}
            if(closest!=null&&hypot(closest.getDouble("x")*side/100+left-p.x,closest.getDouble("y")*side/100+top-p.y)<side*.19)set(closest.text("id"))
        }}
    ){
        val side=min(size.width,size.height);val left=(size.width-side)/2;val top=(size.height-side)/2
        withTransform({translate(left,top);scale(side/100f,side/100f,Offset.Zero)}){
            paths.forEach{drawPath(it,c.text2,style=Stroke(0.9f))}
            rows.forEach{x->val pt=Offset(x.getDouble("x").toFloat(),x.getDouble("y").toFloat())
                if(x.text("id")==sel)drawCircle(c.accent.copy(alpha=.23f),7f,pt)
                drawCircle(c.bg,3.4f,pt);drawCircle(c.accent,2.4f,pt)
            }
        }
    }
    ScrollRow{rows.forEach{x->Chip(x.text("label"),x.text("id")==sel){set(x.text("id"))}}}
    rows.firstOrNull{it.text("id")==sel}?.let{Note(it.text("detail",it.text("label")))}
}

@Composable internal fun SurfaceChart(style:String,rows:List<JSONObject>,selected:Int,choose:(Int)->Unit){
    val c=HoshinoTheme.colors;val values=rows.map{it.getDouble("value")};val sel=rows[selected]
    val colors=listOf(c.accent,c.success,c.warning,c.danger,c.text2)
    fun fromAngle(x:Float,y:Float):Double {val angle=atan2(y.toDouble(),x.toDouble())+Math.PI/2;return (angle/(Math.PI*2)+1.0)%1.0}
    Canvas(Modifier.fillMaxWidth().height(153.dp).background(c.fill,RoundedCornerShape(10.dp))
        .semantics{contentDescription="数据图，可点图形或下方标签查看数值"}
        .pointerInput(style,values){detectTapGestures{p->
            val f=fromAngle(p.x-size.width/2f,p.y-size.height/2f)
            val n=when(style){
                "ring"->{val target=values.sum()*f;var total=0.0;values.indexOfFirst{total+=it;total>=target}.coerceAtLeast(0)}
                "radar"->((f*values.size).roundToInt())%values.size
                else->(((p.x/size.width)-.05f)/.9f*(values.size-1)).roundToInt().coerceIn(values.indices)
            };choose(n)
        }}
    ){
        val lo=min(0.0,values.min());val hi=max(0.0,values.max());val span=(hi-lo).takeIf{it>0}?:1.0
        val h=size.height;val ww=size.width
        fun x(i:Int)=if(rows.size==1)ww*.5f else ww*(.05f+.9f*i/(rows.size-1))
        fun y(v:Double)=h*(.91f-.82f*((v-lo)/span).toFloat())
        val radius=min(h,ww)*.36f
        fun radial(i:Int,r:Float):Offset{val a=(Math.PI*2*i/rows.size-Math.PI/2);return center+Offset(cos(a).toFloat()*r,sin(a).toFloat()*r)}
        when(style){
            "ring"->{val sum=values.sum();val thick=radius*.39f;var start=-90f
                drawCircle(c.edge,radius,style=Stroke(width=thick))
                if(sum>0)values.forEachIndexed{i,v->val angle=(v/sum*360).toFloat()
                    drawArc(colors[i%colors.size].copy(alpha=if(selected==i)1f else .62f),start,angle,false,center-Offset(radius,radius),Size(radius*2,radius*2),style=Stroke(width=if(i==selected)thick+3.dp.toPx() else thick));start+=angle
                }}
            "radar"->{val path=Path();values.forEachIndexed{i,v->
                val outer=radial(i,radius);drawLine(c.edge,center,outer);drawLine(c.edge,outer,radial((i+1)%rows.size,radius))
                val pt=radial(i,radius*((v-lo)/span).toFloat())
                if(i==0)path.moveTo(pt.x,pt.y)else path.lineTo(pt.x,pt.y)
            };path.close();drawPath(path,c.accent.copy(alpha=.20f));drawPath(path,c.accent,style=Stroke(width=2.dp.toPx()))
                val pt=radial(selected,radius*((values[selected]-lo)/span).toFloat());drawCircle(c.accent,4.dp.toPx(),pt)}
            else->{repeat(4){val yy=h*(.1f+it*.26f);drawLine(c.edge,Offset(ww*.045f,yy),Offset(ww*.955f,yy))}
                values.forEachIndexed{i,v->if(style=="bar"){
                    val width=min(ww*.065f,ww*.56f/values.size)
                    drawRect(if(i==selected)c.accent else c.accent.copy(alpha=.57f),Offset(x(i)-width/2,min(y(0.0),y(v))),Size(width,abs(y(v)-y(0.0)).coerceAtLeast(1f)))
                }else{
                    if(i>0)drawLine(c.accent,Offset(x(i-1),y(values[i-1])),Offset(x(i),y(v)),2.dp.toPx())
                    drawCircle(if(i==selected)c.primary else c.accent,if(i==selected)5.dp.toPx()else 2.5.dp.toPx(),Offset(x(i),y(v)))
                }}
            }
        }
    }
    Label(sel.text("label")+"  "+showNum(sel.getDouble("value"))+" "+sel.text("unit"))
    ScrollRow{rows.forEachIndexed{i,x->Chip(x.text("label"),i==selected){choose(i)}}}
    if(sel.text("detail").isNotBlank())Note(sel.text("detail"))
}
