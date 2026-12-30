package app.hoshino.harness.ui.workbench

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import app.hoshino.harness.core.SessionState
import app.hoshino.harness.phone.HardwareKillSwitch
import app.hoshino.harness.phone.PhoneController
import app.hoshino.harness.ui.chat.ChatViewModel
import app.hoshino.harness.ui.chat.ContextLensSheet
import app.hoshino.harness.ui.nav.Routes
import app.hoshino.harness.ui.phone.MultiDisplayPip
import app.hoshino.harness.ui.settings.QuotaPoolPage
import app.hoshino.harness.ui.theme.HIcons
import app.hoshino.harness.ui.theme.HoshinoTheme
import kotlinx.coroutines.*
import org.json.JSONObject

private val coreNames=mapOf("auto" to "双核自动","codex" to "Codex","dsh" to "DSH")
internal fun nextCore(mode: String, enabled: Boolean)=when(mode) {
    "auto" -> if(enabled) "codex" else "dsh"
    "codex" -> "dsh"
    else -> "auto"
}

@Composable
internal fun ChatWorkstation(vm: ChatViewModel, session: State<SessionState>, id: String, title: String,
    online: Boolean, running: Boolean, go:(String)->Unit, conversation:@Composable (Boolean)->Unit) {
    val context=LocalContext.current
    val owner=LocalLifecycleOwner.current
    val scope=rememberCoroutineScope()
    val state=remember(id) { DeskState() }
    var preferred by rememberSaveable { mutableStateOf<Boolean?>(null) }
    val supported=id.isNotEmpty()
    val active=supported && (preferred ?: (LocalConfiguration.current.screenWidthDp>=1080))
    var snapshot by remember(id) { mutableStateOf(JSONObject()) }
    var stats by remember(id) { mutableStateOf(JSONObject()) }
    var mission by remember(id) { mutableStateOf<JSONObject?>(null) }
    var error by remember(id) { mutableStateOf("") }
    var switching by remember(id) { mutableStateOf(false) }
    val core=coreNames[snapshot.optString("choice")] ?: "内核"
    fun selectCore() {
        if(!supported||!online) { vm.toast("请先连接并打开一个会话");return }
        if(running||switching) { vm.toast("本轮结束后可以切换内核");return }
        switching=true
        scope.launch {
            try {
                val status=controlM4(id,"status")
                val next=nextCore(status.optString("choice"),status.optBoolean("embedded"))
                if(vm.currentId.value!=id||session.value.running) return@launch
                val result=controlM4(id,"select",JSONObject().put("core",next))
                if(vm.currentId.value==id) {
                    snapshot=JSONObject(snapshot.toString()).put("choice",result.getString("choice"))
                    state.revision++
                    vm.toast("已切换至 "+(coreNames[result.getString("choice")] ?: next))
                }
            } catch(e:CancellationException) { throw e }
            catch(_:Exception) { vm.toast("未能切换内核，请稍后重试") }
            finally { switching=false }
        }
    }
    val run:(DeskCommand)->Unit=action@{ action ->
        when(action) {
            DeskCommand.Abort -> {
                state.palette=false
                if(!HardwareKillSwitch.abort(context)) vm.stop()
                vm.toast("已发出急停指令")
            }
            DeskCommand.Chat -> { preferred=false;state.palette=false }
            DeskCommand.Palette -> state.palette=!state.palette
            DeskCommand.Refresh -> state.revision++
            DeskCommand.SelectCore -> selectCore()
            DeskCommand.FullScreen -> go(Routes.VIRTUAL_SCREEN)
            else -> {
                if(!supported) { vm.toast("打开一个会话后即可进入工作台"); return@action }
                when(action) {
                    DeskCommand.Canvas -> state.select(DeskPage.Assets)
                    DeskCommand.Source -> state.select(DeskPage.Project)
                    DeskCommand.Diff -> state.select(DeskPage.Timeline)
                    DeskCommand.Mission -> state.select(DeskPage.Missions)
                    DeskCommand.Screens -> {state.area=DeskArea.Monitor;state.monitor=0}
                    DeskCommand.Display1,DeskCommand.Display2,DeskCommand.Display3 -> {
                        val lane=action.ordinal-DeskCommand.Display1.ordinal+1
                        if(!PhoneController.of(context).pool.focus(lane,id)) {
                            vm.toast("虚拟屏 $lane 尚未启动或由其他会话使用");return@action
                        }
                        state.display(lane)
                    }
                    else -> return@action
                }
                preferred=true
            }
        }
    }
    LaunchedEffect(id,online,active,running,state.revision,state.monitor) {
        if(!active||!online) return@LaunchedEffect
        owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while(isActive) {
                try {
                    snapshot=controlM4(id,"dashboard")
                    error=""
                    if(state.monitor==1) stats=contextM4(id)
                } catch(e:CancellationException){throw e}
                catch(_:Exception){error="暂时无法同步，请刷新。"}
                delay(if(running||snapshot.optBoolean("active")) 1750L else 7100L)
            }
        }
    }
    LaunchedEffect(id,online,active,state.revision) {
        if(!active||!online) return@LaunchedEffect
        owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while(isActive) {
                try {
                    val item=controlM4(id,"missions").items("items").firstOrNull()
                    mission=item?.let { controlM4(id,"missions",JSONObject().put("action","brief").put("id",it.getString("id"))) }
                } catch(e:CancellationException){throw e}
                catch(_:Exception){mission=null}
                delay(if(mission?.optBoolean("finished")==false) 3400L else 10000L)
            }
        }
    }
    val access=DeskAccess(supported,state.revision,run)
    CompositionLocalProvider(LocalDesk provides access) {
        DeskFocusKeys(run,surface=active) {
            if(!active) conversation(false)
            else DeskShell(state,title,core,online,running,run,chat={conversation(true)},
                activity={ fold -> ChatActivity(session,mission,snapshot.child("lens").items("steps"),fold,run) },
                canvas={ page ->
                    if(!online) M4Note("正在等待本机会话重新连接。")
                    else {
                        if(error.isNotEmpty()) M4Note(error,tint=HoshinoTheme.colors.warning)
                        when(page) {
                            DeskPage.Assets -> HudAssets(id,state.revision)
                            DeskPage.Project -> ProjectMonitor(id,state.revision,running||snapshot.optBoolean("active"))
                            DeskPage.Timeline -> TimelineCard(id,state.revision,running||snapshot.optBoolean("active"),
                                { vm.openSession(it) },{ state.revision++ })
                            DeskPage.Missions -> MorningBriefScreen(id,state.revision)
                        }
                    }
                },
                monitor={ index,fold ->
                    when(index) {
                        0 -> {
                            MultiDisplayPip(state.lane,id) { lane -> state.lane=lane }
                            M4Card(Modifier.testTag("desk-display-switch")) {
                                Text("虚拟屏控制",style=HoshinoTheme.type.eyebrow,color=HoshinoTheme.colors.text)
                                M4Note("按 Alt 和数字 1–3 聚焦已启动的屏幕。进入全屏后可点麦克风说一句指令。")
                                M4Action("打开虚拟屏",Modifier.fillMaxWidth(),if(fold) null else HIcons.Phone) { run(DeskCommand.FullScreen) }
                            }
                            if(!fold) DeskSnapshot(snapshot)
                        }
                        1 -> ContextLensSheet(id,snapshot.child("lens"),stats) { state.revision++ }
                        else -> QuotaPoolPage(snapshot.items("accounts"))
                    }
                })
        }
    }
    BackHandler(enabled=active&&!state.palette) { preferred=false }
    if(state.palette) CommandPalette(run) { state.palette=false }
}

@Composable
internal fun DeskSnapshot(snapshot: JSONObject) {
    val bytes=snapshot.child("lens").child("bytes")
    val total=listOf("system","tools","user","assistant","tool","other").sumOf { bytes.optLong(it) }
    val accounts=snapshot.items("accounts")
    val ready=accounts.count { it.optString("state")=="HEALTHY" }
    M4Card {
        M4Heading("本轮上下文",HIcons.Layers,if(total>0)countText(total)+" B" else "")
        if(total>0) Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(4.dp)) {
            M4Label("工具 "+countText(bytes.optLong("tool"))+" B")
            M4Label("输入 "+countText(bytes.optLong("user"))+" B",M4Blue)
        } else M4Note("等待模型请求。")
        M4Note("已观测账号 ${accounts.size} 个，其中 $ready 个状态正常。")
    }
}
