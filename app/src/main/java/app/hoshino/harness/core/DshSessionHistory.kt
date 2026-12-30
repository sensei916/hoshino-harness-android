package app.hoshino.harness.core

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject

internal suspend fun DshClientState.truncateHistory(sessionId:String,fromSeq:Int,toSeq:Int?,discardItemIds:List<String>){
    val r=api().mobile("stability",JSONObject().put("action","cut").put("sessionId",sessionId).put("fromSeq",fromSeq).apply{if(toSeq!=null)put("toSeq",toSeq)})
    r.optString("error").takeIf{it.isNotBlank()}?.let{throw IllegalStateException(it)}
    val end=r.optInt("toSeq",toSeq?:fromSeq)
    val next=hiddenOf(sessionId).plus(fromSeq,maxOf(end,fromSeq+1))
    hiddenCache[sessionId]=next
    metadata.edit().putString("hidden:$sessionId",next.serialize()).apply()
    for(id in discardItemIds)publish(HarnessEvent.ItemDiscarded(sessionId,id))
}

internal suspend fun DshClientState.modelHealth(provider: String): JSONObject =
    api().mobile("stability", JSONObject().put("action", "model_health").put("provider", provider))

internal suspend fun DshClientState.stabilityDiagnostics():String=api().mobile("stability",JSONObject().put("action","diagnose")).optString("text")

internal suspend fun DshClientState.stabilityControl(request:JSONObject):JSONObject=api().mobile("stability",request)

/** M3.5 beta.2 + 293 B 模式：外部执行器设置页（status / probe / select / set_default / enable / configure / test / download）。 */
internal fun DshClientState.executorRef(endpoint: String) = "EXECUTOR_" + java.security.MessageDigest.getInstance("SHA-256")
    .digest(endpoint.toByteArray()).joinToString("") { "%02X".format(it) }

internal fun DshClientState.isLoopbackWs(endpoint: String): Boolean = runCatching {
    if (!endpoint.startsWith("ws://")) return false
    val uri = java.net.URI(endpoint)
    uri.userInfo == null && uri.query == null && uri.fragment == null &&
        uri.host?.lowercase() in setOf("127.0.0.1", "localhost", "::1", "[::1]")
}.getOrDefault(false)

internal suspend fun DshClientState.executorControl(request: JSONObject, bearer: String = ""): JSONObject {
    val endpoint = request.optString("endpoint").trim()
    val allowToken = endpoint.startsWith("wss://") || isLoopbackWs(endpoint)
    suspend fun send() = api().mobile("executor", request.put("sessionId", activeSession))
    if (request.optString("action") != "configure" || !allowToken) return send()
    val ref = executorRef(endpoint)
    return executorCredentials.withLock {
        configureExecutorCredential(ref, bearer, request.optBoolean("clearToken"),
            vault::resolve, vault::putSecret, vault::removeSecret) { version ->
            request.remove("credentialVersion")
            if (version != null) request.put("credentialVersion", version)
            send()
        }
    }
}

internal suspend fun DshClientState.stop(sessionId: String) {
    phoneControl.stop(sessionId, "用户停止")
    liveCardCalls.forget(sessionId)
    M2Notifications.ledger.revokeSession(sessionId)
    // live 归事件协程所有；这里只读一次快照，读失败就不带草稿。
    val draft=runCatching{live[sessionId]?.text?.toString()}.getOrNull().orEmpty()
    api().rpc("session/cancel",JSONObject().put("sessionId",sessionId))
    for(item in steerTrackers[sessionId]?.unconsumed().orEmpty())runCatching{api().rpc("session/updateQueue",JSONObject().put("sessionId",sessionId).put("itemId",item).put("action",JSONObject().put("kind","remove")))}
    scope.launch {
        Steering.summarizing(sessionId,true)
        try{m2Control("stop-summary",JSONObject().put("sessionId",sessionId).put("draft",vault.redact(draft).take(8000)))}
        catch(failure:Exception){runtime.diagnostic("stop-summary: ${failure.javaClass.simpleName}")}
        finally{Steering.summarizing(sessionId,false)}
    }
}

// ---------------------------------------------------------------- 会话管理（M2.7）
internal fun DshClientState.readPins():Map<String,Long> = metadata.all.mapNotNull{(key,value)->if(key.startsWith("pinned-at:")&&value is Long)key.removePrefix("pinned-at:") to value else null}.toMap()

internal fun DshClientState.savePin(sessionId:String,pinned:Boolean){
    if(pinned)metadata.edit().putLong("pinned-at:$sessionId",System.currentTimeMillis()).apply() else metadata.edit().remove("pinned-at:$sessionId").apply()
    pinRows.value=readPins()
}

internal suspend fun DshClientState.setPinned(sessionId:String,pinned:Boolean){
    require(!pinned||sessionRows.value.firstOrNull{it.id==sessionId}?.archived!=true){"已归档的会话不能置顶，请先取消归档"}
    savePin(sessionId,pinned)
    // 同步到 dsh 工作区置顶（电脑端可见）；只存在于本机或内核未连接时只保留本地记录。
    if(runtime.state.value.phase=="已连接")runCatching{api().rpc(if(pinned)"workspace/pinSession" else "workspace/unpinSession",JSONObject().put("sessionId",sessionId))}
}

internal suspend fun DshClientState.deleteSession(sessionId:String)=deleteSessions(listOf(sessionId))

/**
 * 删除会话。dsh 没有删除接口，也不改它的源码：
 * 1) 立刻隐藏（墓碑）、停止、归档、取消订阅，清除插件侧（审批覆盖、会话提示词、策略选项、定时任务）与 Android 侧（交付记录、附件原件、缓存、元数据、等待消息）的数据；
 * 2) dsh 的会话 JSONL 目录在内核不运行时删除（[SessionPurge]，下一次启动内核前；内核本来就没运行时当场删）。
 */
internal suspend fun DshClientState.deleteSessions(sessionIds:List<String>){
    val targets=sessionIds.distinct().filter{it.matches(Regex("[A-Za-z0-9_-]{1,150}"))}
    if(targets.isEmpty())return
    targets.forEach{liveCardCalls.forget(it)}
    purge.mark(targets);deletedIds.value=deletedIds.value+targets
    for((approval,owner) in approvalOwners)if(owner in targets)approvals[approval]?.complete(ApprovalDecision.Deny)
    if(runtime.state.value.phase=="已连接"){
        val client=api()
        for(id in targets){
            if(sessionRows.value.firstOrNull{it.id==id}?.running==true)runCatching{client.rpc("session/cancel",JSONObject().put("sessionId",id))}
            runCatching{client.cancelStream("session:$id")}
            runCatching{
                client.mobile("control",JSONObject().put("action","delete-session")
                    .put("request",JSONObject().put("sessionId",id)))
            }.onFailure{
                if(it is kotlinx.coroutines.CancellationException)throw it
                runCatching{client.rpc("workspace/archiveSession",JSONObject().put("sessionId",id).put("stopActivity",true))}
            }
        }
    }
    queueForget(targets);flushForgetQueue()
    withContext(Dispatchers.IO){
        for(p in outbox.list())if(p.sessionId in targets)outbox.remove(p.id)
        m2.forgetSessions(targets.toSet())
        for(id in targets)java.io.File(context.filesDir,"attachments/$id").deleteRecursively()
    }
    val edit=metadata.edit()
    for(id in targets)for(prefix in listOf("workspace:","preset:","tier:","archived:","local:","pending:","squad:","session-provider:","pinned-at:","withdrawn:"))edit.remove(prefix+id)
    if(preferredSessionId in targets)edit.remove("last-active-session")
    edit.apply()
    for(id in targets){withContext(Dispatchers.IO){LiveSurfaceStore.clearSession(context,id)}; metadata.edit().remove("studio-profile:$id").apply();cachedRecords.remove(id);steerTrackers.remove(id);capacities.remove(id);restartAfter.remove(id);released.remove(id);currentTurn.remove(id);callTurn.keys.removeIf{it.startsWith("$id:")}}
    // seen/live/calls/tokenTurns 只在事件协程里读写（M2.7 perf 约定），交给 housekeeping 清理。
    housekeeping.add{for(id in targets)forgetSession(id)}
    if(activeSession in targets)activeSession=""
    terminalRows.update{rows->rows.filterNot{row->targets.any{row.id=="agent:$it"}}}
    pinRows.value=readPins()
    sessionRows.update{rows->rows.filterNot{it.id in targets}}
    approvalStates.update{it-targets.toSet()}
    persistCache()
    // 内核没在运行（未连接/崩溃，且没有残留进程）时可以马上删除持久化文件。
    if(runtime.state.value.phase in setOf("未连接","崩溃"))withContext(Dispatchers.IO){purgeDeleted()}
}

/** 插件侧清理在内核未连接时排队，连上后补做（审批覆盖、会话提示词、定时任务）。 */
private fun DshClientState.queueForget(ids:List<String>){metadata.edit().putStringSet("forget-queue",(metadata.getStringSet("forget-queue",emptySet()).orEmpty()+ids).toSet()).apply()}

internal fun DshClientState.flushForgetQueue(){
    val queued=metadata.getStringSet("forget-queue",emptySet()).orEmpty().toList();if(queued.isEmpty()||runtime.state.value.phase!="已连接")return
    scope.launch{runCatching{m2Control("sessions-forget",JSONObject().put("ids",JSONArray(queued)))}.onSuccess{val left=metadata.getStringSet("forget-queue",emptySet()).orEmpty()-queued.toSet();metadata.edit().putStringSet("forget-queue",left).apply()}}
}

internal suspend fun DshClientState.exportSession(sessionId:String):String=exportSessionFile(sessionId,SessionExportFormat.Markdown).displayPath

/** 导出：插件读 dsh 会话日志写成 Markdown/JSON，这里去掉已知密钥后存到「下载/Hoshino」，并留一份缓存副本供分享。 */
internal suspend fun DshClientState.exportSessionFile(sessionId:String,format:SessionExportFormat):ExportedSession{
    val replay=format==SessionExportFormat.Replay
    val result=m2Control("session-export",JSONObject().put("sessionId",sessionId).put("format",if(replay)"json" else format.key))
    val rel=result.getString("file");require(SessionExportPaths.safeRelative(rel)){"导出文件路径无效"}
    val ext=when(format){SessionExportFormat.Json->"json";SessionExportFormat.Replay->"html";else->"md"}
    val name=SessionExportPaths.safeName(result.optString("name").let{if(replay)it.replace(Regex("\\.json$"),".html") else it},"session-${sessionId.take(8)}.$ext")
    return withContext(Dispatchers.IO){
        val source=java.io.File(context.filesDir,"hoshino/$rel")
        val dir=java.io.File(context.cacheDir,"share/exports").apply{mkdirs()}
        dir.listFiles()?.sortedByDescending{it.lastModified()}?.drop(10)?.forEach{it.delete()}
        val copy=java.io.File(dir,name)
        try{
            if(replay){
                // 先按行去密钥（与 JSON 导出同一套 redact），再在本机转成回放网页。
                val redacted=source.bufferedReader().use{input->input.lineSequence().joinToString("\n"){vault.redact(it)}}
                copy.writeText(SessionReplay.html(redacted))
            } else source.bufferedReader().use{input->copy.bufferedWriter().use{out->input.lineSequence().forEach{line->out.write(vault.redact(line));out.write("\n")}}}
        }finally{source.delete()}
        m2.save(copy,name)
        ExportedSession(name,"下载/Hoshino/$name",copy,format)
    }
}
