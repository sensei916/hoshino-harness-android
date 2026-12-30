package app.hoshino.harness.ui.phone

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.hoshino.harness.phone.AgentDisplay
import app.hoshino.harness.phone.PreviewZoom
import app.hoshino.harness.phone.PhoneController
import app.hoshino.harness.phone.LiveStreamOverlay
import app.hoshino.harness.ui.theme.HIcons
import app.hoshino.harness.ui.theme.HoshinoTheme
import app.hoshino.harness.ui.workbench.*

@Composable
internal fun MultiDisplayPip(focus: Int=0, session:String?=null, choose: (Int)->Unit={}) {
    val context = LocalContext.current
    val pool = remember(context) { PhoneController.of(context).pool }
    val active by pool.displays.collectAsStateWithLifecycle()
    val streams=if(session==null)active else active.filterKeys { pool.available(it,session) }
    if (streams.isEmpty()) return
    var selected by remember(focus,session) { mutableIntStateOf(focus) }
    LaunchedEffect(streams.keys) { if (selected !in streams) { selected=0; choose(0) } }
    PipBoard(streams.keys.sorted(),selected,{ next ->
        if(next==0 || pool.focus(next,session)) { selected=next;choose(next) }
    },{pool.stopAll()}) { lane ->
        streams[lane]?.let { phone ->
            val d by phone.display.collectAsStateWithLifecycle()
            d?.let { PreviewLane(it,phone) }
        }
    }
}

@Composable
internal fun PipBoard(lanes: List<Int>, selected:Int, change:(Int)->Unit, stop:()->Unit, content:@Composable (Int)->Unit) {
    if(lanes.isEmpty()) return
    M4Card {
        val fold=androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp in 690..900 &&
            androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp>=460
        if(fold) Text("虚拟屏 " + lanes.size + " / 3",style=HoshinoTheme.type.eyebrow,color=HoshinoTheme.colors.text)
        else M4Heading("虚拟屏预览",HIcons.Phone,lanes.size.toString()+" / 3")
        if(!fold || lanes.size<2) Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(5.dp)) {
            for(lane in lanes) key(lane) {
                Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(6.dp)) {
                    Box(Modifier.fillMaxWidth().height(if(lanes.size==1)218.dp else 144.dp)
                        .clip(RoundedCornerShape(10.dp)).background(Color(0xFF090C13)),contentAlignment=Alignment.Center) {
                        if(selected!=lane || lanes.size==1) content(lane) else M4Label("已选")
                    }
                    M4Action(if(selected==lane && lanes.size>1) "收起" else "屏 "+lane,
                        Modifier.fillMaxWidth(),active=selected==lane,enabled=lanes.size>1) {
                        change(if(selected==lane)0 else lane)
                    }
                }
            }
        }
        if(fold && lanes.size>1) {
            val lane=selected.takeIf { it in lanes } ?: lanes.first()
            DeskTabs(lanes.map { it.toString() },lanes.indexOf(lane),"pip-lane") { change(lanes[it]) }
        }
        val single=selected.takeIf { it in lanes } ?: if(fold) lanes.first() else null
        if(lanes.size>1 && single!=null) key(single) {
            Box(Modifier.fillMaxWidth().height(if(fold) 250.dp else 340.dp).clip(ModuleShape).background(Color.Black)) {
                content(single)
            }
        }
        M4Note("预览仅供查看，可双指缩放。音量下键可急停。")
        M4Action(if(fold)"停止全部" else "停止所有虚拟屏",Modifier.fillMaxWidth(),HIcons.Stop) { stop() }
    }
}

@Composable
private fun PreviewLane(d: AgentDisplay, phone: PhoneController) {
    var zoom by remember(d) { mutableStateOf(PreviewZoom()) }
    VirtualScreenSurface(d, zoom, { zoom = it }, Modifier.fillMaxSize(), viewMode = true, hiRes = false, laneController = phone)
    LiveStreamOverlay(phone.liveStream, Modifier.fillMaxSize())
}
