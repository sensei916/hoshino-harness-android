package app.hoshino.harness.ui.workbench

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import app.hoshino.harness.ui.theme.HIcons
import app.hoshino.harness.ui.theme.HoshinoTheme
import java.util.Locale
import kotlin.math.*

/** Fractions of source time, independent of frame count. Keep the pinch anchor stationary. */
internal data class WaveWindow(val left: Double=0.0, val span: Double=1.0) {
    val end get()=left+span
    fun x(t: Double)=((t-left)/span).toFloat()
    fun time(x: Double)=left+span*x
    fun zoom(scale: Double, focus: Double=.5, pan: Double=0.0, floor: Double=1/64.0): WaveWindow {
        val width=(span/scale.coerceIn(.02,64.0)).coerceIn(floor.coerceIn(.001,1.0),1.0)
        return WaveWindow((time(focus)-(focus+pan)*width).coerceIn(0.0,1.0-width),width)
    }
    fun follow(t: Double): WaveWindow =
        if(t in left..end) this else copy(left=(t-span/2).coerceIn(0.0,1-span))
}

private val sea=Color(0xFF63E7C2)
private val mist=Color(0xFF5878B0)
private val coal=Color(0xFF091321)

private fun DrawScope.trace(t: Timeline, window: WaveWindow, frame: Int, start: Int, end: Int) {
    val h=size.height
    val w=size.width
    val mid=h*.5f
    fun x(n: Int)=window.x(t.fraction(n))*w
    val lo=x(start)
    val hi=x(end)
    val l=lo.coerceIn(0f,w)
    val r=hi.coerceIn(0f,w)
    drawRect(sea.copy(.09f),Offset(l,0f),Size(r-l,h))
    drawLine(mist,Offset(0f,mid),Offset(w,mid))
    for(i in 0..24) {
        val x=w*i/24
        drawLine(mist.copy(.62f),Offset(x,0f),Offset(x,if(i%4==0)12.dp.toPx() else 5.dp.toPx()))
    }
    if(t.peak.isNotEmpty()) {
        val bins=t.peak.size
        val columns=(w/2.dp.toPx()).roundToInt().coerceIn(2,1300)
        val step=w/columns
        for(i in 0 until columns) {
            val a=floor(window.time(i.toDouble()/columns)*bins).toInt().coerceIn(0,bins-1)
            val b=ceil(window.time((i+1.0)/columns)*bins).toInt().coerceIn(a+1,bins)
            var peak=0; var rms=0
            for(j in a until b) { peak=max(peak,t.peak[j]); rms=max(rms,t.rms[j]) }
            val x=(i+.5f)*step
            val selected=x in lo..hi
            val p=mid*.84f*sqrt(peak/1000f)
            val m=mid*.84f*sqrt(rms/1000f)
            drawLine(if(selected) sea.copy(.5f) else mist.copy(.4f),Offset(x,mid-p),Offset(x,mid+p),step*.81f)
            drawLine(if(selected) sea else mist,Offset(x,mid-m),Offset(x,mid+m),step*.81f)
        }
    }
    for(mark in listOf(lo,hi)) if(mark in 0f..w) {
        drawLine(sea,Offset(mark,0f),Offset(mark,h),2.dp.toPx())
        drawCircle(sea,4.dp.toPx(),Offset(mark,h-5.dp.toPx()))
    }
    val head=x(frame)
    if(head in 0f..w) {
        drawLine(Color.White,Offset(head,0f),Offset(head,h),1.6.dp.toPx())
        drawRoundRect(Color.White,Offset(head-4.dp.toPx(),0f),Size(8.dp.toPx(),8.dp.toPx()),CornerRadius(2.dp.toPx()))
    }
}

@Composable
internal fun AudioWaveScrubber(t: Timeline, movie: MovieFrames?, still: FrameStill?, frame: Int, seek: (Int)->Unit,
    busy: Boolean, cancel: ()->Unit, export: (Int,Int)->Unit) {
    var window by remember(t) { mutableStateOf(WaveWindow()) }
    var start by remember(t) { mutableIntStateOf(0) }
    var end by remember(t) { mutableIntStateOf(t.size) }
    val currentSeek by rememberUpdatedState(seek)
    val minimum=max(1/64.0,8.0/t.size).coerceAtMost(1.0)
    val exact=still?.takeIf { it.n==frame }
    val position=t.fraction(frame)
    fun move(n: Int) {
        val goal=n.coerceIn(0,t.size-1)
        window=window.follow(t.fraction(goal))
        currentSeek(goal)
    }
    val fps=String.format(Locale.ROOT,"%.2f",t.rate)
    M4Heading("逐帧剪辑",HIcons.Play,if(t.indexed) "时间戳索引 · ${t.size} 帧" else "$fps fps · ${t.size} 帧")
    val near=movie?.positions?.indices?.minByOrNull { abs(movie.positions[it]*1000-t.time(frame)) }
    val preview=exact?.bitmap ?: near?.let { movie?.frames?.getOrNull(it) }
    Box(Modifier.fillMaxWidth().heightIn(max=260.dp).aspectRatio(1.71f).clip(RoundedCornerShape(15.dp))
        .background(coal),contentAlignment=Alignment.Center) {
        preview?.let { Image(it.asImageBitmap(),if(exact==null) "近似预览" else "已解码帧 $frame",
            Modifier.fillMaxSize(),contentScale=ContentScale.Fit) }
        Box(Modifier.align(Alignment.BottomStart).padding(8.dp).background(coal.copy(.84f),RoundedCornerShape(8.dp))) {
            val time=if(exact!=null) timeLabel(exact.us) else "定位中"
            M4Label("F$frame  ·  $time",Color.White)
        }
    }
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically) {
        M4Note(timeLabel((window.left*t.us).roundToLong()))
        M4Label(String.format(Locale.ROOT,"%.1f×",1/window.span))
        M4Note(timeLabel((window.end*t.us).roundToLong()))
    }
    val input=Modifier.fillMaxWidth().testTag("wave-track").clip(RoundedCornerShape(12.dp)).background(coal)
        .semantics {
            contentDescription="音频时间轴"
            stateDescription="第 $frame 帧，选区 $start 至 ${end-1} 帧"
            progressBarRangeInfo=ProgressBarRangeInfo(frame.toFloat(),0f..(t.size-1).toFloat())
            setProgress { move(it.roundToInt()); true }
        }.pointerInput(t) {
            awaitEachGesture {
                val down=awaitFirstDown(requireUnconsumed=false)
                val w=size.width.coerceAtLeast(1).toDouble()
                var multi=false
                var dragging=false
                while(true) {
                    val event=awaitPointerEvent()
                    if(event.changes.any { it.isConsumed }) break
                    val live=event.changes.filter { it.pressed }
                    if(live.isEmpty()) {
                        if(!multi && !dragging) currentSeek(t.at(window.time(down.position.x/w)))
                        break
                    }
                    if(live.size>=2) {
                        multi=true
                        val center=event.calculateCentroid(useCurrent=false)
                        val scale=event.calculateZoom().toDouble()
                        if(center.isSpecified && scale.isFinite()) window=window.zoom(scale,center.x/w,event.calculatePan().x/w,minimum)
                    } else if(!multi) {
                        val p=live[0].position
                        val d=p-down.position
                        if(!dragging && d.getDistance()>viewConfiguration.touchSlop) {
                            if(abs(d.y)>abs(d.x)) break
                            dragging=true
                        }
                        if(dragging) currentSeek(t.at(window.time(p.x/w)))
                    }
                    if(dragging||multi) live.forEach { it.consume() }
                }
            }
        }
    Column(input) {
        if(movie!=null) Box(Modifier.fillMaxWidth().height(45.dp)) {
            Canvas(Modifier.fillMaxSize()) {
                val cells=movie.frames.size
                if(cells>0) for((i,b) in movie.frames.withIndex()) {
                    val x=window.x(i.toDouble()/cells)*size.width
                    val width=size.width/(cells*window.span).toFloat()
                    if (x>size.width || x+width<0) continue
                    val h=size.height.toInt()
                    val vw=min(width,h.toFloat()*b.width/b.height).toInt().coerceAtLeast(1)
                    val vh=min(h,vw*b.height/b.width).coerceAtLeast(1)
                    val bounds=androidx.compose.ui.unit.IntSize(vw,vh)
                    // Repeat the same nearest sampled still inside its time cell when zoomed in.
                    val count=(width/vw).roundToInt().coerceAtLeast(1)
                    for(k in 0 until count) drawImage(b.asImageBitmap(),
                        dstOffset=androidx.compose.ui.unit.IntOffset((x+(k+.5)*width/count-vw*.5).roundToInt(),(h-vh)/2),
                        dstSize=bounds,alpha=.78f)
                }
                val x=window.x(position)*size.width
                drawLine(Color.White,Offset(x,0f),Offset(x,size.height),1.6.dp.toPx())
            }
        }
        Canvas(Modifier.fillMaxWidth().height(87.dp)) { trace(t,window,frame,start,end) }
    }
    M4Note(when {
        t.approximate -> "长片以平均帧率定位，停手核对实际帧时间戳，导出按帧号。"
        t.peak.isEmpty() -> "未检测到音轨。横拖定位，双指缩放或平移。"
        else -> "亮色为均方根电平，浅色为峰值。横拖定位，双指缩放或平移。"
    })
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
        M4Action("−",Modifier.weight(.7f).testTag("wave-out"),enabled=window.span<1) { window=window.zoom(.5) }
        M4Action("前一帧",Modifier.weight(1.2f).testTag("wave-prev"),enabled=frame>0) { move(frame-1) }
        M4Action("后一帧",Modifier.weight(1.2f).testTag("wave-next"),enabled=frame<t.size-1) { move(frame+1) }
        M4Action("＋",Modifier.weight(.7f).testTag("wave-in"),enabled=window.span>minimum) {
            window=window.follow(position).let { it.zoom(2.0,it.x(position).toDouble(),floor=minimum) }
        }
    }
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
        M4Action("从此帧起",Modifier.weight(1f).testTag("wave-start"),enabled=!busy) { start=frame; end=max(end,start+1) }
        M4Action("到此帧止",Modifier.weight(1f).testTag("wave-end"),enabled=!busy) { end=frame+1; start=min(start,frame) }
        M4Action("还原",Modifier.testTag("wave-reset"),enabled=!busy) { start=0;end=t.size;window=WaveWindow() }
    }
    val length=if(t.approximate) "约 " else ""
    Text("[$start, $end)   ·   ${end-start} 帧   ·   $length${timeLabel(t.time(end)-t.time(start))}",
        Modifier.testTag("wave-range"),style=HoshinoTheme.type.codeSmall,color=HoshinoTheme.colors.text)
    if (busy) {
        LinearProgressIndicator(Modifier.fillMaxWidth(),color=M4Mint)
        M4Action("取消导出",Modifier.fillMaxWidth()) { cancel() }
    } else M4Action("另存选段 · MP4",Modifier.fillMaxWidth().testTag("wave-save"),active=true) { export(start,end) }
}
