package app.hoshino.harness.ui.iui

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.foundation.background
import app.hoshino.harness.core.*
import app.hoshino.harness.ui.components.*
import app.hoshino.harness.ui.theme.HoshinoTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** Resolves only an actual engine tool identity handed to us by the chat presenter. */
@Composable fun IntelligentUiRenderer(sessionId:String,callId:String,onAction:(LiveSurfaceAction)->Unit)=IntelligentUiRenderer(sessionId,callId,onAction,null)
@Composable fun IntelligentUiRenderer(sessionId:String,callId:String,onAction:(LiveSurfaceAction)->Unit,fallbackText:String?){
    val ctx=LocalContext.current.applicationContext
    val rev by LiveSurfaceStore.revision.collectAsState()
    val card by produceState<LiveCard?>(null,sessionId,callId,rev){value=withContext(Dispatchers.IO){LiveSurfaceStore.read(ctx,sessionId,callId)}}
    val live=card?.takeIf{it.sessionId==sessionId&&it.callId==callId}
    if(live==null){if(!fallbackText.isNullOrBlank())Note(fallbackText.take(3200));return}
    key(sessionId,callId){
        var state by remember { mutableStateOf(live.state) }
        var full by remember { mutableStateOf(false) }
        var confirm by remember { mutableStateOf<LiveSurfaceAction?>(null) }
        var alert by remember { mutableStateOf("") }
        fun edit(key:String,value:Any){
            val next=JSONObject(state.toString()).put(key,value)
            if(LiveSurfaceStore.saveState(ctx,sessionId,callId,next)){state=next;alert=""}else alert="保存空间不足，本次更改未写入"
        }
        fun request(a:LiveSurfaceAction){
            val bound=LiveActionPolicy.resolve(live,a)?:run{alert="这个动作不属于当前卡片";return}
            if(bound.kind=="local_compute"){val k=bound.payload.optString("key",bound.actionId);edit("local:"+k,bound.payload.opt("value")?:((state.optInt("local:"+k))+1));return}
            confirm=bound
        }
        @Composable fun Body(expanded:Boolean){
            val colors=HoshinoTheme.colors
            Column(Modifier.fillMaxWidth().border(1.dp,colors.edge,RoundedCornerShape(18.dp)).padding(14.dp),verticalArrangement=Arrangement.spacedBy(10.dp)){
                Text("LIVE  /  互动工作面",style=HoshinoTheme.type.caption,color=colors.accent)
                Text(live.spec.getString("title"),style=HoshinoTheme.type.headline,color=colors.text,modifier=Modifier.semantics{heading()})
                if(live.pinOffered&&!live.pinned) Note("这张卡片可以保存到工作台。")
                if(live.spec.text("engine")=="sandbox_html"){
                    SandboxedMiniAppView(live.spec.getString("html"),state.optJSONObject("mini")?.toString()?:"{}",expanded,
                        onAction={key,payload->
                            val desc=live.spec.objects("actions").firstOrNull{it.text("id")==key}
                            if(desc!=null)request(LiveSurfaceAction(desc.text("kind"),sessionId,callId,JSONObject().put("input",payload),key))
                        },onSaveState={edit("mini",it)},fallback=live.spec.text("fallback","这个 WebView 无法安全显示微应用。"))
                }else{
                    val widgets=live.spec.objects("widgets")
                    BoxWithConstraints{
                        val pairs=live.spec.text("layout")=="grid"&&maxWidth>=480.dp
                        Column(verticalArrangement=Arrangement.spacedBy(12.dp)){
                            widgets.chunked(if(pairs)2 else 1).forEach{row->
                                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(12.dp)){
                                    row.forEach{w->Box(Modifier.weight(1f)){NativeWidget(w,state,::edit){values->
                                        request(LiveSurfaceAction("send_structured_reply",sessionId,callId,JSONObject().put("values",values),"form:"+w.getString("id")))
                                    }}}
                                }
                            }
                        }
                    }
                }
                live.spec.objects("actions").forEach{a->
                    HButton(a.getString("label"),{request(LiveSurfaceAction(a.getString("kind"),sessionId,callId,JSONObject(),a.getString("id")))},compact=true)
                    if(a.text("kind")=="local_compute"){
                        val k="local:"+ (a.optJSONObject("payload")?.text("key",a.text("id"))?:a.text("id"))
                        if(state.has(k))Note("当前值："+state.get(k).toString().take(280))
                    }
                }
                Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    HButton(if(live.pinned)"取消钉选" else "钉到工作台",{LiveSurfaceStore.pin(ctx,sessionId,callId,!live.pinned)},compact=true)
                    HButton(if(expanded)"收起" else "全屏",{full=!expanded},compact=true)
                }
                if(alert.isNotBlank()) Note(alert)
            }
        }
        if(full){Dialog(onDismissRequest={full=false},properties=DialogProperties(usePlatformDefaultWidth=false)){
            Column(Modifier.fillMaxSize().background(HoshinoTheme.colors.bg).systemBarsPadding().verticalScroll(rememberScrollState()).padding(12.dp)){Body(true)}
        }}else Body(false)
        confirm?.let{a->
            HSheet(onDismiss={confirm=null},title=when(a.kind){"request_tool_execution"->"请求本机工具审批";"propose_custom_ai_patch"->"审阅角色配置提案";else->"确认回传到原会话"}){
                Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(18.dp),verticalArrangement=Arrangement.spacedBy(10.dp)){
                    Note(when(a.kind){"request_tool_execution"->"下一步还须通过原生权限审批，不会自行运行。";"propose_custom_ai_patch"->"只打开变更对比，确认前不会改动角色。";else->"仅回传以下内容；不会发送后台文件或聊天历史。"})
                    Text(a.payload.toString(2),style=HoshinoTheme.type.body,color=HoshinoTheme.colors.text)
                    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                        HButton("取消",{confirm=null},compact=true)
                        HButton(if(a.kind=="send_structured_reply")"继续回传" else "继续审阅",{confirm=null;LiveSurfaceStore.resolve(ctx,a)?.let(onAction)},style=BtnStyle.Accent,compact=true)
                    }
                }
            }
        }
    }
}

@Composable internal fun Note(s:String){Text(s,style=HoshinoTheme.type.caption,color=HoshinoTheme.colors.text2)}
