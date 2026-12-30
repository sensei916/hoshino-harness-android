package app.hoshino.harness.core

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.json.JSONArray
import org.json.JSONObject

internal fun DshClientState.describeFailure(failure: Throwable)=vault.redact(failure.message.orEmpty()).take(1500).ifBlank { "操作未完成，内核没有返回错误详情" }

internal suspend fun DshClientState.refreshShizuku(){shizukuConnection.refresh()}

internal suspend fun DshClientState.requestShizukuPermission()=withContext(Dispatchers.Main){shizukuConnection.requestPermission()}

internal fun DshClientState.currentSystemAccess(): SystemAccessRoute =
    SystemAccess.route(shizukuConnection.state.value == dev.hoshino.bridge.ShizukuConnectionState.Ready)

internal suspend fun DshClientState.refreshSystemAccess():SystemAccessRoute{shizukuConnection.refresh();return currentSystemAccess()}

/** 每个会话的插话跟踪；带上此前已撤回的 id（持久化），重放事件后撤回的那句仍是「已撤回」而不是「已停止」。 */
internal fun DshClientState.trackerOf(sid:String)=steerTrackers.getOrPut(sid){SteerTracker(metadata.getStringSet("withdrawn:$sid",null).orEmpty())}

internal fun DshClientState.rememberWithdrawn(sid:String,messageId:String,keep:Boolean){
    synchronized(metadata){val now=metadata.getStringSet("withdrawn:$sid",null).orEmpty().toMutableSet();if(keep)now+=messageId else now-=messageId;metadata.edit().putStringSet("withdrawn:$sid",now.toSet()).apply()}
}

internal fun DshClientState.mcpConfig(name:String)=mcpStore.get(name)

internal fun DshClientState.activateSessionInternal(sessionId:String) {
    activeSession=sessionId;metadata.edit().putString("last-active-session",sessionId).apply();if(runtime.state.value.phase=="已连接")scope.launch{runCatching{api().follow(sessionId)}} else showOfflineHistory(sessionId) }

/**
 * m2.22：内核还没连上时打开任意会话，直接读磁盘上的 dsh 会话日志（只读）显示历史，不等内核。连上后 follow 的快照按 seq 去重。
 */
private fun DshClientState.showOfflineHistory(sessionId:String){
    if(!cachedRecords[sessionId].isNullOrEmpty())return
    scope.launch{runCatching{
        val entry=OriginalSessionHistory.readOne(context,sessionId)?:return@launch
        if(runtime.state.value.phase=="已连接"||entry.events.isEmpty())return@launch
        runtime.injectLocalFrame("session:$sessionId",JSONObject().put("type","snapshot").put("records",JSONArray(entry.events.map{JSONObject().put("event",it)})))
    }}
}

internal fun DshClientState.startKernel(){if(runtime.state.value.phase in setOf("未连接","崩溃"))purgeDeleted();runtime.start()}

/** 只在内核进程不在时删除会话目录；上一个进程的内核仍活着（启动器稍后会结束它）就留到下次。 */
internal fun DshClientState.purgeDeleted(){
    if(purge.pending().isEmpty()||kernelProcessAlive())return
    runCatching{purge.purge()}.onFailure{runtime.diagnostic("purge: ${it.javaClass.simpleName}")}
    deletedIds.value=purge.pending()
}

private fun DshClientState.kernelProcessAlive():Boolean=runCatching{
    val record=java.io.File(context.filesDir,"hoshino/runtime-process.json");if(!record.isFile)return false
    val saved=JSONObject(record.readText());val proc=java.io.File("/proc/${saved.getInt("pid")}");if(!proc.isDirectory)return false
    val stat=java.io.File(proc,"stat").readText();stat.substring(stat.lastIndexOf(')')+2).split(' ')[19]==saved.optString("startTicks")&&java.io.File(proc,"cmdline").readText().contains("node-host")
}.getOrDefault(false)

internal fun DshClientState.stopKernel() { m2.stopPreviews();phoneControl.clearGuide(); liveCardCalls.reset();workspaceDav.stop(); approvals.values.forEach { it.complete(ApprovalDecision.Deny) };systemShell.close();runtime.stop() }

internal suspend fun DshClientState.closeForRestore(){stopKernel();runtime.stopAndWait()}

internal fun DshClientState.disposeAfterRestore(){scope.cancel()}

internal suspend fun DshClientState.restartKernel() {
    workspaceDav.stop()
    for(session in sessionRows.value.filter { it.running })runCatching { api().rpc("session/cancel",JSONObject().put("sessionId",session.id)) }
    withTimeoutOrNull(5000) { sessionRows.first { rows -> rows.none { it.running } } }
    approvals.values.forEach { it.complete(ApprovalDecision.Deny) }
    runtime.stopAndWait();purgeDeleted();runtime.start()
    // Keep the reducer's delivered sequence set: replaying it would duplicate the ZIP store's items.
}

internal suspend fun DshClientState.kernelLogs()=runtime.state.value.logs

internal suspend fun DshClientState.api()=runtime.client()

internal suspend fun DshClientState.publish(event: HarnessEvent)=eventBus.emit(event)
