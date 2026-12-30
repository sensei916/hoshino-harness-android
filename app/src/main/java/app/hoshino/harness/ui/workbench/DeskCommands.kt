package app.hoshino.harness.ui.workbench

import android.view.KeyEvent as NativeKey
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.hoshino.harness.ui.theme.HIcons
import app.hoshino.harness.ui.theme.HoshinoTheme

internal enum class DeskCommand(val title: String, val icon: ImageVector, val hot: String="", val terms: String="") {
    Palette("搜索指令",HIcons.Search,"Ctrl K"),
    Chat("完整对话",HIcons.Message,terms="会话 chat"),
    Canvas("产物与审片",HIcons.Layers,terms="图像 视频 波形 3d glb 工作台"),
    Source("查看源码",HIcons.Code,terms="代码 code svg"),
    Diff("改动与快照",HIcons.Fork,terms="diff 回滚"),
    Mission("任务晨报",HIcons.ListIcon,terms="任务树 mission"),
    Screens("虚拟屏与用量",HIcons.Phone,terms="额度 上下文 屏幕"),
    FullScreen("打开虚拟屏",HIcons.Tap,terms="语音"),
    SelectCore("切换内核",HIcons.Cpu,"Ctrl Shift M","codex dsh"),
    Display1("聚焦虚拟屏 1",HIcons.Phone,"Alt 1"),
    Display2("聚焦虚拟屏 2",HIcons.Phone,"Alt 2"),
    Display3("聚焦虚拟屏 3",HIcons.Phone,"Alt 3"),
    Refresh("重新读取工作区",HIcons.Refresh),
    Abort("紧急停止",HIcons.Stop,"Esc","取消 急停")
}

internal class DeskAccess(val enabled: Boolean,val rev: Int,val run: (DeskCommand)->Unit)
internal val LocalDesk=compositionLocalOf<DeskAccess?> { null }

internal fun deskShortcut(key: Int, control: Boolean, shift: Boolean, alt: Boolean, meta: Boolean): DeskCommand? {
    if(meta) return null
    if(!alt && !control && !shift && key==NativeKey.KEYCODE_ESCAPE) return DeskCommand.Abort
    if(control && !alt) {
        if(!shift && key==NativeKey.KEYCODE_K) return DeskCommand.Palette
        if(shift && key==NativeKey.KEYCODE_M) return DeskCommand.SelectCore
    }
    if(!control && !shift && alt) return when(key) {
        NativeKey.KEYCODE_1,NativeKey.KEYCODE_NUMPAD_1 -> DeskCommand.Display1
        NativeKey.KEYCODE_2,NativeKey.KEYCODE_NUMPAD_2 -> DeskCommand.Display2
        NativeKey.KEYCODE_3,NativeKey.KEYCODE_NUMPAD_3 -> DeskCommand.Display3
        else -> null
    }
    return null
}

internal fun Modifier.deskKeys(run:(DeskCommand)->Unit, screensOnly:Boolean=false)=onPreviewKeyEvent { event ->
    val e=event.nativeKeyEvent
    val choice=deskShortcut(e.keyCode,e.isCtrlPressed,e.isShiftPressed,e.isAltPressed,e.isMetaPressed)
    if(choice==null || (screensOnly && choice!=DeskCommand.Abort && choice !in listOf(
        DeskCommand.Display1,DeskCommand.Display2,DeskCommand.Display3))) false else {
        if(e.action==NativeKey.ACTION_DOWN&&e.repeatCount==0) run(choice)
        true
    }
}

@Composable
internal fun DeskFocusKeys(run:(DeskCommand)->Unit,screensOnly:Boolean=false,surface:Boolean=false,content:@Composable ()->Unit) {
    val focus=remember { FocusRequester() }
    var hasFocus by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxSize().deskKeys(run,screensOnly).focusRequester(focus)
        .onFocusChanged { hasFocus=it.hasFocus }.focusable()) {
        content()
    }
    // Replacing a focused composer removes its focus node. Keep shortcuts alive on
    // the new pane while leaving focus inside a visible text field untouched.
    LaunchedEffect(surface,hasFocus) { if(!hasFocus) focus.requestFocus() }
}

@Composable
internal fun CommandPalette(run:(DeskCommand)->Unit, close:()->Unit) {
    val c=HoshinoTheme.colors
    val type=HoshinoTheme.type
    var filter by remember { mutableStateOf("") }
    var cursor by remember(filter) { mutableIntStateOf(0) }
    val matches=DeskCommand.entries.filter { it!=DeskCommand.Palette &&
        (it.title+" "+it.hot+" "+it.terms).contains(filter.trim(),true) }
    val field=remember { FocusRequester() }
    val scroll=rememberScrollState()
    val density=androidx.compose.ui.platform.LocalDensity.current
    LaunchedEffect(cursor,filter) {
        val row=with(density) { 48.dp.roundToPx() }
        val top=cursor*row
        if(top<scroll.value) scroll.scrollTo(top)
        else if(top+row>scroll.value+scroll.viewportSize) scroll.scrollTo(top+row-scroll.viewportSize)
    }
    Dialog(onDismissRequest=close,properties=DialogProperties(usePlatformDefaultWidth=false)) {
        val choose:(DeskCommand)->Unit={ cmd -> close(); if(cmd!=DeskCommand.Palette) run(cmd) }
        Box(Modifier.fillMaxSize().background(c.bg.copy(alpha=.65f)).clickable(onClick=close)
            .imePadding().padding(14.dp),contentAlignment=Alignment.Center) {
            Column(Modifier.widthIn(max=520.dp).fillMaxWidth().heightIn(max=575.dp)
                .testTag("desk-palette").clip(ModuleShape).background(c.surface)
                .clickable(enabled=false) { }.deskKeys(choose).padding(12.dp)) {
                Row(Modifier.fillMaxWidth().height(50.dp),verticalAlignment=Alignment.CenterVertically) {
                    Icon(HIcons.Search,null,Modifier.size(19.dp),tint=M4Mint)
                    BasicTextField(filter,{ filter=it.take(72) },singleLine=true,cursorBrush=SolidColor(M4Mint),
                        textStyle=type.body.copy(color=c.text),modifier=Modifier.weight(1f).padding(horizontal=10.dp)
                            .focusRequester(field).testTag("desk-search").onPreviewKeyEvent { e ->
                                if(e.type!=KeyEventType.KeyDown||matches.isEmpty()) false
                                else when(e.nativeKeyEvent.keyCode) {
                                    NativeKey.KEYCODE_ENTER,NativeKey.KEYCODE_NUMPAD_ENTER -> {choose(matches[cursor]);true}
                                    NativeKey.KEYCODE_DPAD_DOWN -> {cursor=(cursor+1)%matches.size;true}
                                    NativeKey.KEYCODE_DPAD_UP -> {cursor=(cursor+matches.size-1)%matches.size;true}
                                    else -> false
                                }
                            },decorationBox={ inner ->
                            if(filter.isEmpty()) Text("查找操作或快捷键",style=type.body,color=c.text3)
                            inner()
                        })
                    M4Action("关闭",Modifier.testTag("desk-dismiss")) { close() }
                }
                Column(Modifier.fillMaxWidth().weight(1f,fill=false).verticalScroll(scroll)) {
                    if(matches.isEmpty()) M4Note("没有匹配的指令。",Modifier.padding(12.dp))
                    for((i,cmd) in matches.withIndex()) {
                        val ink=if(cmd==DeskCommand.Abort)c.danger else if(i==cursor) M4Mint else c.text
                        Row(Modifier.fillMaxWidth().height(48.dp).clip(RoundedCornerShape(10.dp))
                            .background(if(i==cursor) M4Mint.copy(.1f) else c.surface)
                            .testTag("command-"+cmd.name).clickable { choose(cmd) }.padding(horizontal=10.dp),
                            verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(11.dp)) {
                            Icon(cmd.icon,null,Modifier.size(17.dp),tint=ink)
                            Text(cmd.title,Modifier.weight(1f),style=type.caption,color=ink,fontWeight=FontWeight.SemiBold)
                            if(cmd.hot.isNotBlank()) Text(cmd.hot,style=type.codeSmall,color=c.text2)
                        }
                    }
                }
            }
        }
        LaunchedEffect(Unit) { field.requestFocus() }
    }
}
