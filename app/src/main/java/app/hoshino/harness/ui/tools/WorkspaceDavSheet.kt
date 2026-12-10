package app.hoshino.harness.ui.tools

import android.app.Activity
import android.app.KeyguardManager
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.hoshino.harness.core.WorkspaceDavController
import app.hoshino.harness.ui.components.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
internal fun WorkspaceDavSheet(controller:WorkspaceDavController,directory:String,dismiss:()->Unit) {
    val context=LocalContext.current
    val scope=rememberCoroutineScope()
    val state by controller.state.collectAsState()
    var writable by remember(directory){mutableStateOf(false)}
    var busy by remember {mutableStateOf(false)}
    var error by remember {mutableStateOf("")}
    var reveal by remember {mutableStateOf(false)}
    var left by remember(state.deadline) {mutableLongStateOf(0)}
    val life=LocalLifecycleOwner.current.lifecycle
    DisposableEffect(life){val o=LifecycleEventObserver{_,event->if(event==Lifecycle.Event.ON_PAUSE)reveal=false};life.addObserver(o);onDispose{life.removeObserver(o)}}
    LaunchedEffect(state.deadline){if(state.port==0)reveal=false else while(true){left=((state.deadline-SystemClock.elapsedRealtime())/1000).coerceAtLeast(0);delay(1000)}}
    val destination=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")){uri->
        if(uri!=null) scope.launch{busy=true;try{val n=controller.exportChanges(uri);error="已导出 $n 项修改；原文件未动。"}catch(e:Exception){error=e.message?.take(100)?:"导出失败"}finally{busy=false}}
    }
    var pending by remember {mutableStateOf<Pair<String,Boolean>?>(null)}
    val unlock=rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()){result->
        val choice=pending;pending=null
        if(result.resultCode==Activity.RESULT_OK && choice!=null)scope.launch {
            busy=true;try{controller.start(choice.first,choice.second);error=""}catch(e:Exception){error=e.message?.take(100)?:"挂载失败"}finally{busy=false}
        }else{error="未完成设备验证，本地挂载未开启。"}
    }
    HSheet(dismiss,"MT 管理器 · 本地挂载"){
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal=20.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
            if(state.port==0){
                val canStart=directory.startsWith("/root/workspace/")
                Text(if(canStart) "当前目录：${directory.removePrefix("/root/workspace/")}" else "先在文件页打开要分享的子目录，不能分享整个工作区。")
                Text("只在这部手机上可用。开启时复制可见文件到临时快照，不开放内核或会话目录。最多 256 项、共 8 MiB，单个文件不超过 2 MiB。")
                Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){HCheckbox(writable,{writable=it});Text("允许编辑临时副本")}
                if(writable)Text("修改不会写回原文件。停止前可导出改动 ZIP，自行决定如何合并。")
                HButton(if(busy)"正在准备…" else "验证并开启 10 分钟", {
                    @Suppress("DEPRECATION")
                    val intent=context.getSystemService(KeyguardManager::class.java).createConfirmDeviceCredentialIntent("开启 Hoshino 工作区挂载","确认在此手机上分享当前子目录的临时快照")
                    if(intent==null){error="需要先设置设备锁屏密码；不会自动开启挂载。"}else{pending=directory to writable;unlock.launch(intent)}
                },enabled=canStart&&!busy&&pending==null)
            }else{
                Text(if(state.writable)"可编辑副本 · ${state.count} 项" else "只读快照 · ${state.count} 项")
                Text("MT 管理器 → 网络存储 → WebDAV\n地址：http://127.0.0.1:${state.port}/\n用户名：hoshino")
                Text("剩余 ${left/60} 分 ${left%60} 秒。切到 MT 可以继续使用；锁屏、超时或停止后立即撤销。")
                HButton("查看临时密码",{reveal=true},compact=true)
                if(state.writable)HButton("导出修改为 ZIP",{destination.launch("Hoshino-工作区修改.zip")},enabled=!busy,compact=true)
                HButton("停止并丢弃临时副本",{controller.stop();reveal=false;error=""},style=BtnStyle.DangerSoft,enabled=!busy)
            }
            if(error.isNotEmpty())Text(error)
            Spacer(Modifier.height(6.dp))
        }
    }
    if(reveal&&state.port!=0){
        AlertDialog(onDismissRequest={reveal=false},properties=DialogProperties(securePolicy=SecureFlagPolicy.SecureOn),
            title={Text("本次挂载密码")},text={Column{Text("仅在本机手动输入。不会写入剪贴板或会话。");Text(controller.showPassword(),modifier=Modifier.clearAndSetSemantics{contentDescription="隐藏的临时密码"})}},
            confirmButton={TextButton(onClick={reveal=false}){Text("收起")}})
    }
}
