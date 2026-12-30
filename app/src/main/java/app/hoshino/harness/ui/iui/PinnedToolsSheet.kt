package app.hoshino.harness.ui.iui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.hoshino.harness.core.*
import app.hoshino.harness.ui.components.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable fun PinnedToolsSheet(onDismiss:()->Unit,onAction:(LiveSurfaceAction)->Unit){
    val ctx=LocalContext.current.applicationContext
    val rev by LiveSurfaceStore.revision.collectAsState()
    val pins by produceState<List<LiveSurfaceKey>?>(null,rev){value=withContext(Dispatchers.IO){LiveSurfaceStore.pins(ctx)}}
    var opened by remember{mutableStateOf<LiveSurfaceKey?>(null)}
    val request by MicroToolWidget.requested.collectAsState()
    LaunchedEffect(request,pins) {
        val incoming=request
        if(incoming!=null && pins!=null){
            opened=pins.orEmpty().firstOrNull{it==incoming.key}
            MicroToolWidget.requested.compareAndSet(incoming,null)
        }
    }
    HSheet(onDismiss=onDismiss,title="我的微工具"){
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),verticalArrangement=Arrangement.spacedBy(10.dp)){
            val chosen=opened?.takeIf{it in pins.orEmpty()}
            if(chosen!=null){
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                    HButton("返回工具",{opened=null},compact=true)
                    HButton("钉到桌面",{
                        if(!MicroToolWidget.request(ctx,chosen))
                            android.widget.Toast.makeText(ctx,"桌面暂不支持固定组件，可从工作台打开",android.widget.Toast.LENGTH_SHORT).show()
                    },compact=true)
                }
                IntelligentUiRenderer(chosen.sessionId,chosen.callId,onAction)
            }else if(pins==null)Note("正在读取本机工作台…")
            else if(pins!!.isEmpty())Note("还没有微工具。在聊天的互动卡上点「钉到工作台」，就能在这里继续用。")
            else pins.orEmpty().forEach{k->
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    HButton(k.title,{opened=k},Modifier.weight(1f));HButton("移除",{LiveSurfaceStore.pin(ctx,k.sessionId,k.callId,false);MicroToolWidget.refresh(ctx)},compact=true)
                }
            }
        }
    }
}
