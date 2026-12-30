package app.hoshino.harness.ui.workbench

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import app.hoshino.harness.phone.HMacro
import app.hoshino.harness.phone.MacroRunner
import app.hoshino.harness.ui.components.*
import app.hoshino.harness.ui.theme.*
import app.hoshino.harness.workbench.*
import java.io.ByteArrayOutputStream
import java.io.InputStream
import kotlinx.coroutines.*

internal fun readMacro(input:InputStream):HMacro {
    val out=ByteArrayOutputStream()
    val part=ByteArray(8192)
    while(true) {
        val read=input.read(part)
        if(read<0)break
        require(read>0 && out.size()+read<=HMacro.MAX_BYTES)
        out.write(part,0,read)
    }
    return HMacro.parse(out.toByteArray().decodeToString(throwOnInvalidSequence=true))
}

private fun status(code:String)=when(code) {
    "done"->"运行完成"
    "assertion_failed"->"断言未通过"
    "unknown_screen"->"当前画面无法验证"
    "needs_approval","requires_manual_start"->"等待手动运行或授权"
    "stale_revision"->"定义已更新"
    "owner_unavailable"->"所属会话不可用或只读"
    "kernel_stopped"->"内核已停止"
    "waiting_unlock"->"等待解锁"
    "stopped","cancelled"->"已停止"
    "timeout"->"运行超时"
    "late_event"->"事件已过期"
    "outcome_unknown"->"上次未返回结果，未重放"
    "busy"->"宏已在运行"
    else->"未完成，请检查虚拟屏状态"
}

@Composable
internal fun MacroStudioScreen(back:()->Unit) {
    val context=LocalContext.current
    val scope=rememberCoroutineScope()
    val store=remember(context){MacroStore.of(context)}
    val revision by store.revision.collectAsState()
    val entries=remember(revision){store.all().asReversed()}
    var busy by remember { mutableStateOf(false) }
    var origin by remember { mutableStateOf<StoredMacro?>(null) }
    var draft by remember { mutableStateOf<MacroDraft?>(null) }
    var export by remember { mutableStateOf<HMacro?>(null) }
    var removed by remember { mutableStateOf<StoredMacro?>(null) }
    var msg by remember { mutableStateOf("") }
    val resolver=context.contentResolver
    fun goBack() { if(draft!=null){ draft=null;origin=null;msg="" }else back() }
    BackHandler { goBack() }
    fun action(work:suspend ()->String) {
        if(busy)return
        busy=true
        scope.launch {
            try { msg=work() }
            catch(e:CancellationException) { throw e }
            catch(_:Exception){ msg="操作未完成。请检查文件格式、前进分支和运行条件。" }
            finally { busy=false }
        }
    }
    val importer=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri->
        if(uri!=null)action {
            withContext(Dispatchers.IO) {
                val m=requireNotNull(resolver.openInputStream(uri)).use(::readMacro)
                store.save(m,"")
            }
            "已导入，触发器默认关闭"
        }
    }
    val exporter=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri->
        val data=export
        export=null
        if(uri!=null && data!=null)action {
            withContext(Dispatchers.IO) {
                requireNotNull(resolver.openOutputStream(uri,"wt")).use { it.write(data.json().toString().toByteArray()) }
            }
            "已导出宏，未包含运行授权"
        }
    }
    val active=draft
    key(active!=null) {
        PageScaffold(if(active==null)"虚拟屏宏" else "编辑宏",::goBack,Modifier.testTag("macro-studio")) {
            Column(Modifier.fillMaxWidth().padding(horizontal=16.dp,vertical=12.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
                if(active==null && msg.isNotBlank()) M4Note(msg)
                if(active!=null)MacroEditor(active,{draft=it},busy) {
                    val base=origin
                    action {
                        withContext(Dispatchers.IO) {
                            store.save(active.validate(),base?.owner.orEmpty(),base?.id,active.rule.validate(),base?.version)
                        }
                        draft=null
                        origin=null
                        "已保存到本机"
                    }
                }
                else {
                    M4Card {
                        M4Label("本机执行   ·   不调用模型")
                        M4Note("按顺序组合动作、断言和分支。首次运行前请在手机操作设置里开启所需系统权限。")
                        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                            M4Action("新建宏",Modifier.weight(1f).testTag("macro-new"),active=true,enabled=!busy) {
                                msg="";origin=null;draft=MacroDraft().insert(0)
                            }
                            M4Action("导入文件",Modifier.weight(1f),enabled=!busy) {
                                importer.launch(arrayOf("application/json","text/plain","application/octet-stream"))
                            }
                        }
                        M4Note(".hmacro.json 仅含导航和判断步骤。不会导入或导出触发权限。")
                    }
                    if(entries.isEmpty())M4Note("还没有宏。可从打开应用开始，再检查屏幕上的文字。")
                    for(item in entries)key(item.id) {
                        M4Card(Modifier.testTag("saved-macro-"+item.id)) {
                            val m=item.definition
                            Text(m.name,style=HoshinoTheme.type.title,color=HoshinoTheme.colors.text)
                            M4Note("屏 "+m.lane+"  ·  "+m.blocks.size+" 个步骤块  ·  "+item.rule.kind.title+
                                if(item.rule.kind==MacroEvent.Manual)"" else if(item.rule.enabled)" 已启用" else " 已关闭")
                            if(item.last.isNotBlank()) M4Label(status(item.last)+"  ·  "+relativeTime(item.lastAt))
                            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(5.dp)) {
                                M4Action("运行",Modifier.weight(1f),active=true,enabled=!busy){
                                    action { status(MacroRunner.start(context,item,true).optString("reason")) }
                                }
                                M4Action("编辑",Modifier.weight(1f),enabled=!busy) {
                                    msg="";origin=item;draft=MacroDraft.from(item)
                                }
                                M4Action("导出",Modifier.weight(1f),enabled=!busy) {
                                    export=m
                                    exporter.launch(m.name.filter { it.isLetterOrDigit() }.take(40).ifBlank { "screen" }+".hmacro.json")
                                }
                                M4Action("移除",Modifier.weight(1f),enabled=!busy) {
                                    action { withContext(Dispatchers.IO){store.delete(item)};removed=item;"已移除，可撤销" }
                                }
                            }
                        }
                    }
                    removed?.let { old->
                        M4Action("撤销移除并保持触发器关闭",enabled=!busy) {
                            action {
                                withContext(Dispatchers.IO){store.save(old.definition,old.owner,rule=old.rule.copy(enabled=false))}
                                removed=null
                                "已恢复"
                            }
                        }
                    }
                }
                if(active!=null && msg.isNotBlank()) M4Note(msg)
            }
        }
    }
}
