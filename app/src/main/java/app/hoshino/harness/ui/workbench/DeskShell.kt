package app.hoshino.harness.ui.workbench

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.hoshino.harness.ui.theme.HIcons
import app.hoshino.harness.ui.theme.HoshinoTheme

internal enum class DeskArea { Activity, Canvas, Monitor }
internal enum class DeskPage(val text: String) { Assets("产物"), Project("源码"), Timeline("改动"), Missions("晨报") }

@Stable
internal class DeskState {
    var area by mutableStateOf(DeskArea.Canvas)
    var page by mutableStateOf(DeskPage.Assets)
    var lane by mutableIntStateOf(0)
    var monitor by mutableIntStateOf(0)
    var tasks by mutableStateOf(false)
    var revision by mutableIntStateOf(0)
    var palette by mutableStateOf(false)
    fun select(p: DeskPage) { page=p;area=DeskArea.Canvas }
    fun display(index:Int) { require(index in 1..3);lane=index;area=DeskArea.Monitor;monitor=0 }
}

@Composable
internal fun DeskTabs(items: List<String>, current: Int, tag: String, select: (Int)->Unit) {
    val c=HoshinoTheme.colors
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(13.dp)).background(c.surface).padding(3.dp)) {
        for((i,label) in items.withIndex()) {
            val active=i==current
            Box(Modifier.weight(1f).height(39.dp).testTag("$tag-$i").clip(RoundedCornerShape(10.dp))
                .background(if(active) M4Mint.copy(.13f) else c.surface)
                .semantics { selected=active }.clickable(role=Role.Tab) { select(i) },contentAlignment=Alignment.Center) {
                Text(label,color=if(active) M4Mint else c.text2,style=HoshinoTheme.type.caption,
                    fontWeight=if(active) FontWeight.SemiBold else FontWeight.Normal,maxLines=1,overflow=TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun DeskHeader(name: String, core: String, online: Boolean, running: Boolean, wide: Boolean,
    run: (DeskCommand)->Unit) {
    val c=HoshinoTheme.colors
    Row(Modifier.fillMaxWidth().height(if(wide)62.dp else 53.dp).padding(horizontal=5.dp),
        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(3.dp)) {
        IconButton(onClick={run(DeskCommand.Chat)},modifier=Modifier.testTag("desk-home")) {
            Icon(HIcons.Back,"返回完整聊天",tint=c.text)
        }
        Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(2.dp)) {
            Text(name.ifBlank { "工作台" },color=c.text,style=HoshinoTheme.type.title,maxLines=1,overflow=TextOverflow.Ellipsis)
            Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                M4Dot(if(online)M4Mint else c.warning)
                Text(when { !online -> "等待内核";running -> "任务执行中";else -> "工作台" },
                    style=HoshinoTheme.type.footnote,color=c.text2,maxLines=1)
            }
        }
        Box(Modifier.height(44.dp).clip(ModuleShape).testTag("desk-core").clickable { run(DeskCommand.SelectCore) },
            contentAlignment=Alignment.Center) { M4Label(core) }
        if(wide) M4Action("Ctrl K",Modifier.testTag("desk-commands"),HIcons.Search) { run(DeskCommand.Palette) }
        IconButton(onClick={run(DeskCommand.Refresh)},modifier=Modifier.testTag("desk-refresh")) {
            Icon(HIcons.Refresh,"刷新工作台",Modifier.size(19.dp),tint=c.text2)
        }
        IconButton(onClick={run(DeskCommand.Abort)},modifier=Modifier.testTag("desk-abort")) {
            Icon(HIcons.Stop,"紧急停止",Modifier.size(20.dp),tint=c.danger)
        }
    }
}

/** Phone portrait has thumb navigation. In short landscape move the same actions into a rail. */
@Composable
private fun ThumbNav(state: DeskState, vertical: Boolean, run:(DeskCommand)->Unit) {
    val c=HoshinoTheme.colors
    val labels=listOf("聊天","进度","画布","屏幕","指令")
    val icons=listOf(HIcons.Message,HIcons.Tree,HIcons.Layers,HIcons.Phone,HIcons.Search)
    val item:@Composable (Int,Modifier)->Unit={ i,m ->
        val active=i==state.area.ordinal+1
        val ink=if(active) M4Mint else c.text2
        Column(m.clip(RoundedCornerShape(13.dp)).testTag("thumb-$i")
            .background(if(active) M4Mint.copy(.12f) else c.surface).semantics { selected=active }
            .clickable(role=Role.Tab) {
                when(i) {
                    0 -> run(DeskCommand.Chat)
                    4 -> run(DeskCommand.Palette)
                    else -> state.area=DeskArea.entries[i-1]
                }
            },horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.Center) {
            Icon(icons[i],null,Modifier.size(19.dp),tint=ink)
            Text(labels[i],style=HoshinoTheme.type.footnote,color=ink,maxLines=1)
        }
    }
    if(vertical) Column(Modifier.fillMaxHeight().width(63.dp).clip(ModuleShape).background(c.surface).padding(4.dp)) {
        repeat(5) { item(it,Modifier.weight(1f).fillMaxWidth()) }
    } else Row(Modifier.fillMaxWidth().height(64.dp).clip(ModuleShape).background(c.surface).padding(5.dp)) {
        repeat(5) { item(it,Modifier.weight(1f).fillMaxHeight()) }
    }
}

@Composable
private fun DeskLabel(label: String, icon: ImageVector) {
    Row(Modifier.fillMaxWidth().height(29.dp).padding(horizontal=4.dp),
        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
        Icon(icon,null,Modifier.size(16.dp),tint=M4Mint)
        Text(label,style=HoshinoTheme.type.eyebrow,color=HoshinoTheme.colors.text2,maxLines=1)
    }
}

@Composable
private fun DeskColumn(modifier: Modifier, title: String, icon: ImageVector, wide: Boolean, content:@Composable ColumnScope.()->Unit) {
    Column(modifier.fillMaxHeight(),verticalArrangement=Arrangement.spacedBy(8.dp)) {
        if(wide) DeskLabel(title,icon)
        content()
    }
}

@Composable
internal fun ScrollPane(tag:String, content: @Composable ColumnScope.()->Unit) {
    key(tag) {
        Column(Modifier.fillMaxSize().testTag("desk-scroll-$tag").verticalScroll(rememberScrollState()),
            verticalArrangement=Arrangement.spacedBy(10.dp)) {
            content()
            Spacer(Modifier.height(12.dp))
        }
    }
}

@Composable
internal fun DeskShell(state: DeskState, name: String, core: String, online: Boolean, running: Boolean,
    run:(DeskCommand)->Unit, chat:@Composable ()->Unit, activity:@Composable (Boolean)->Unit,
    canvas:@Composable (DeskPage)->Unit, monitor:@Composable (Int,Boolean)->Unit) {
    val colors=HoshinoTheme.colors
    val glow=M4Mint.copy(if(colors.isDark) .075f else .04f).compositeOver(colors.bg)
    BoxWithConstraints(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(glow,colors.bg)))
        .systemBarsPadding().imePadding().testTag("desk-root")) {
        val short=maxHeight<460.dp
        val multi=maxWidth>=1080.dp || (maxWidth>=690.dp && maxHeight>=460.dp)
        val fold=multi&&maxWidth<1080.dp
        val rail=!multi && short && maxWidth>=520.dp
        val gap=if(multi && !fold) 13.dp else 8.dp
        Column(Modifier.fillMaxSize()) {
            DeskHeader(name,core,online,running,multi,run)
            Column(Modifier.fillMaxWidth().weight(1f).padding(start=gap,end=gap,bottom=gap),
                verticalArrangement=Arrangement.spacedBy(gap)) {
                Row(Modifier.fillMaxWidth().weight(1f),horizontalArrangement=Arrangement.spacedBy(gap)) {
                    if(rail) ThumbNav(state,true,run)
                    if(multi || state.area==DeskArea.Activity) DeskColumn(Modifier.weight(if(fold) .265f else .325f)
                        .testTag("desk-left"),"对话与执行",HIcons.Message,multi) {
                        if(multi&&!fold) {
                            DeskTabs(listOf("对话","任务树"),if(state.tasks)1 else 0,"desk-left-tab") { state.tasks=it==1 }
                            if(!state.tasks) Box(Modifier.fillMaxSize().clip(ModuleShape)) { chat() }
                            else ScrollPane("activity") { activity(false) }
                        } else ScrollPane("activity") { activity(fold) }
                    }
                    if(multi || state.area==DeskArea.Canvas) DeskColumn(Modifier.weight(if(fold) .465f else .395f)
                        .testTag("desk-center"),"工作区",HIcons.Layers,multi) {
                        DeskTabs(DeskPage.entries.map { it.text },state.page.ordinal,"desk-page") { state.select(DeskPage.entries[it]) }
                        ScrollPane("page-"+state.page.name) { canvas(state.page) }
                    }
                    if(multi || state.area==DeskArea.Monitor) DeskColumn(Modifier.weight(if(fold) .27f else .28f)
                        .testTag("desk-right"),"设备与用量",HIcons.Gauge,multi) {
                        DeskTabs(if(fold) listOf("屏幕","用量","额度") else listOf("屏幕","上下文","额度"),
                            state.monitor,"desk-monitor") { state.monitor=it }
                        ScrollPane("monitor-"+state.monitor) { monitor(state.monitor,fold) }
                    }
                }
                if(!multi&&!rail) ThumbNav(state,false,run)
            }
        }
    }
}
