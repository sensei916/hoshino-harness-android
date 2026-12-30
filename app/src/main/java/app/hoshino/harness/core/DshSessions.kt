package app.hoshino.harness.core

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.json.JSONObject
import java.util.UUID

internal suspend fun DshClientState.refreshSessions() {
    val history=withContext(Dispatchers.IO){OriginalSessionHistory.read(context)}.associateBy{it.id}
    val client=api();val items=client.rpc("session/list",JSONObject()).getJSONArray("items").dshEventRows()
    val recovered=workspaceRows.value.toMutableList()
    val rows=items.map { row ->
        row.optJSONObject("projections")?.optJSONObject("values")?.let{publishContext(row.getString("sessionId"),it)}
        val id=row.getString("sessionId");val old=sessionRows.value.firstOrNull { it.id==id }
        val cwd=row.optString("cwd").replace(Regex("^/workspace(?=/|$)"),"/root/workspace")
        val saved=old?.workspaceId ?: metadata.getString("workspace:$id","ws-default")!!
        val workspace=recovered.firstOrNull{it.path==cwd} ?: recovered.firstOrNull{it.id==saved} ?: Workspace(saved,cwd.substringAfterLast('/').ifBlank{"历史工作区"},cwd.ifBlank{"/root/workspace"}).also{recovered.add(it)}
        val title=(row.optJSONObject("projections")?.optJSONObject("values")?.opt("title") as? String)?.takeIf{it.isNotBlank()} ?: old?.title
        SessionInfo(id,title ?: "会话 ${id.take(8)}",workspace.id,old?.presetId ?: metadata.getString("preset:$id","standard")!!,old?.tier ?: PermissionTier.entries.firstOrNull{it.key==metadata.getString("tier:$id",null)} ?: PermissionTier.WorkspaceWrite,history[id]?.created ?: old?.createdAt ?: OriginalSessionHistory.time(row.opt("updatedAt")),history[id]?.updated ?: old?.updatedAt ?: 0L,row.getBoolean("running"),old?.archived ?: metadata.getBoolean("archived:$id",false),row.optString("parentSessionId").ifEmpty { null })
    }
    val deleted=deletedIds.value
    workspaceRows.value=recovered.distinctBy{it.id};sessionRows.value=(rows+sessionRows.value.filter{local->metadata.getBoolean("local:${local.id}",false)&&rows.none{it.id==local.id}}).filterNot{it.id in deleted}
    flushForgetQueue()
    preferredSessionId?.takeIf{it !in deleted}?.let{client.follow(it)}
    scope.launch{persistCache()}
}

internal suspend fun DshClientState.searchSessions(query:String):SessionSearchResults {
    val value=api().rpc("session/search",JSONObject().put("query",query.trim()))
    val owned=groupDirectory.owned.filterNotNull().first()
    val hits=value.getJSONArray("items").dshEventRows().filter{isDirectSession(it.optString("sessionId"),owned,deletedIds.value)}
        .map{SessionSearchHit(it.getString("sessionId"),vault.redact(it.getString("snippet")))}
    if(hits.any{hit->sessionRows.value.none{it.id==hit.sessionId}})refreshSessions()
    return SessionSearchResults(hits,value.optBoolean("hasMore"))
}

/**
 * system_shell: Shizuku when it is ready, else (or when Shizuku cannot even bind) the built-in helper.
 * The kernel already applied the tier gate and the approval policy; the session tier it reports is authoritative
 * over the local row, which is re-synced here (m2.8.1: a stale row made every call fail with a bare 500).
 */
internal suspend fun DshClientState.systemShellCallback(body: JSONObject): JSONObject {
    val sid=body.getString("sessionId")
    val local=sessionRows.value.firstOrNull{it.id==sid}?.tier
    val kernelTier=body.optString("tier").ifEmpty{null}
    check(SystemAccess.sessionAllowsSystemShell(local,kernelTier)){SystemAccess.SESSION_NOT_FULL_ACCESS}
    if(local!=PermissionTier.FullAccess && kernelTier==PermissionTier.FullAccess.key)syncLocalTier(sid,PermissionTier.FullAccess)
    shizukuConnection.refresh()
    val id=body.getString("id");val command=body.getString("command");val timeout=body.optInt("timeout",120000)
    val echo:(String)->Unit={ text -> appendAgentTerminal(sid,text,TerminalStream.Output) }
    check(SystemAccess.authorized(currentSystemAccess())) { SystemAccess.UNAVAILABLE }
    return try { systemShell.execute(id,sid,command,timeout,echo).put("host","shizuku") }
    catch (failure: dev.hoshino.bridge.ShizukuUnavailable) { throw IllegalStateException(SystemAccess.UNAVAILABLE, failure) }
}

internal fun DshClientState.syncLocalTier(sessionId:String,tier:PermissionTier){
    sessionRows.update { list -> list.map { if(it.id==sessionId)it.copy(tier=tier) else it } };metadata.edit().putString("tier:$sessionId",tier.key).apply()
}

internal suspend fun DshClientState.createSession(workspaceId: String,presetId: String,tier: PermissionTier): SessionInfo {
    require(tier!=PermissionTier.FullAccess || SystemAccess.authorized(refreshSystemAccess())) { SystemAccess.ENABLE_FIRST }
    val path=workspaceRows.value.firstOrNull { it.id==workspaceId }?.path ?: "/root/workspace"
    val id=UUID.randomUUID().toString()
    val connected=runtime.state.value.phase=="已连接"
    if(connected)api().rpc("session/create",JSONObject().put("cwd",path).put("sessionId",id))else metadata.edit().putBoolean("local:$id",true).apply()
    val now=System.currentTimeMillis();val result=SessionInfo(id,"新会话",workspaceId,presetId,tier,now,0L)
    sessionRows.update { it.filterNot { row -> row.id==id }+result };activeSession=id;activateSession(id);if(connected)api().follow(id)
    metadata.edit().putString("workspace:$id",workspaceId).putString("preset:$id",presetId).putString("tier:$id",tier.key).apply()
    return result
}

internal suspend fun DshClientState.renameSession(sessionId: String,title: String) { val value=api().rpc("session/rename",JSONObject().put("sessionId",sessionId).put("title",title));sessionRows.update { list -> list.map { if(it.id==sessionId)it.copy(title=value.getString("title")) else it } } }

internal suspend fun DshClientState.forkSession(sessionId: String): SessionInfo { val id=api().rpc("session/fork",JSONObject().put("sessionId",sessionId)).getString("sessionId");refreshSessions();return sessionRows.value.first { it.id==id } }

internal suspend fun DshClientState.setSessionTier(sessionId: String,tier: PermissionTier) {
    require(tier!=PermissionTier.FullAccess || SystemAccess.authorized(refreshSystemAccess())) { SystemAccess.ENABLE_FIRST }
    control("session-options",JSONObject().put("sessionId",sessionId).put("tier",tier.key))
    syncLocalTier(sessionId,tier)
}

/**
 * One user turn with kernel recovery: an orphaned/crashed kernel (session.lock still held → "is already owned by an
 * active write handle", or the loopback link dropped) restarts the kernel and retries once; a busy session cancels the
 * stale turn and waits for idle instead of failing; a session the kernel no longer has open is reloaded via session/list.
 */
internal suspend fun DshClientState.send(sessionId: String,text: String,attachments: List<Attachment>,options: TurnOptions) =
    dev.hoshino.bridge.KernelRecovery.runWithRecovery({ sendOnce(sessionId,text,attachments,options) }) { action, failure, cause ->
        audit("kernel-recovery", "${failure.name}/${action.name}: "+vault.redact(cause.message.orEmpty()).take(300))
        when(action){
            dev.hoshino.bridge.KernelRecovery.Action.RestartKernel -> { restartKernel(); publish(HarnessEvent.Notice(sessionId,"kernel-recovered:${System.currentTimeMillis()}","内核已重启，已自动恢复")) }
            dev.hoshino.bridge.KernelRecovery.Action.CancelStaleTurn -> {
                var polls=0
                while(true){
                    val running=sessions.value.firstOrNull{it.id==sessionId}?.running==true||runCatching{api().rpc("session/list",JSONObject()).getJSONArray("items").dshEventRows().firstOrNull{it.optString("sessionId")==sessionId}?.optBoolean("running")==true}.getOrDefault(false)
                    when(dev.hoshino.bridge.KernelRecovery.nextBusyState(running,polls)){
                        dev.hoshino.bridge.KernelRecovery.BusyState.Ready -> break
                        dev.hoshino.bridge.KernelRecovery.BusyState.Cancel -> runCatching{api().rpc("session/cancel",JSONObject().put("sessionId",sessionId))}
                        dev.hoshino.bridge.KernelRecovery.BusyState.Wait -> kotlinx.coroutines.delay(500)
                        dev.hoshino.bridge.KernelRecovery.BusyState.GiveUp -> throw cause
                    }
                    polls++
                }
            }
            dev.hoshino.bridge.KernelRecovery.Action.ReloadSession -> runCatching{api().rpc("session/list",JSONObject())}
            dev.hoshino.bridge.KernelRecovery.Action.None -> throw cause
        }
    }
