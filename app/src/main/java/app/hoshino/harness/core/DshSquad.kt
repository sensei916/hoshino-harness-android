package app.hoshino.harness.core

import app.hoshino.harness.squad.SquadDispatchStep
import app.hoshino.harness.squad.SquadDispatchException
import app.hoshino.harness.workbench.LocalTrigger
import app.hoshino.harness.workbench.triggerSessionId
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.json.JSONObject
import java.util.UUID

internal suspend fun DshClientState.dispatchLocalRule(rule: LocalTrigger, dispatchId: String) {
    startKernel()
    withTimeoutOrNull(45_000) { connection.first { it == ConnectionState.Connected } }
        ?: error("内核尚未连接")
    if (rule.workflowId.isNotBlank()) {
        control("workflows", JSONObject().put("op", "run-direct").put("id", rule.workflowId)
            .put("revision", rule.workflowRevision).put("input", JSONObject(rule.workflowInput)).put("run", dispatchId))
        return
    }
    val model = providers.value.firstOrNull { it.id == rule.model.providerId && it.enabled }
        ?.models?.firstOrNull { it.id == rule.model.modelId } ?: error("模型未配置")
    val sessionId = triggerSessionId(dispatchId)
    val client = api()
    val found = client.rpc("session/list", JSONObject()).getJSONArray("items").dshEventRows().any { it.optString("sessionId") == sessionId }
    if (!found) client.rpc("session/create", JSONObject().put("sessionId", sessionId).put("cwd", "/root/workspace"))
    metadata.edit().putString("workspace:$sessionId", "ws-default").putString("preset:$sessionId", "standard")
        .putString("tier:$sessionId", PermissionTier.WorkspaceWrite.key).apply()
    client.follow(sessionId)
    if (!found) renameSession(sessionId, "触发器 · ${rule.name}")
    val attached=control("custom-ai",JSONObject().put("op","for_trigger").put("triggerId",rule.id)).optJSONObject("profile")
    val scheduledProfile=attached?.let{control("custom-ai",JSONObject().put("op","bind").put("id",it.getString("id")).put("sessionId",sessionId).put("background",true)).getJSONObject("profile")}
    val options = TurnOptions("standard", PermissionTier.WorkspaceWrite, rule.model, model.defaultEffort, false)
    sendOnce(sessionId, rule.prompt, emptyList(), options, backgroundRequest = dispatchId, transientStudio=scheduledProfile)
    runCatching { refreshSessions() }
}

internal suspend inline fun <T> DshClientState.squadStep(
    step:SquadDispatchStep, detail:String, reset:Boolean=false, group:Boolean=true, block:()->T
):T {
    if(!group)return block()
    try{return block()}
    catch(e:kotlinx.coroutines.CancellationException){throw e}
    catch(e:SquadDispatchException){throw e}
    catch(e:Exception){throw SquadDispatchException(step,detail,reset,e)}
}

internal suspend fun DshClientState.squadApi():dev.hoshino.bridge.SessionClient =
    withTimeoutOrNull(6500){api()} ?: throw SquadDispatchException(SquadDispatchStep.Connection,"本机内核未及时连接。")

/** Room-only local workbench adapter. No UI activation, automatic reconnect, or queued offline replay. */
internal suspend fun DshClientState.createSquadMemberSession(roomId: String, title: String): String {
    check(runtime.state.value.phase == "已连接") { "内核尚未连接" }
    val id = UUID.randomUUID().toString()
    val transport = squadApi()
    withContext(Dispatchers.IO) { groupDirectory.claim(roomId,id) }
    squadStep(SquadDispatchStep.OpenSession,"本机没有建立成员会话。"){
        transport.rpc("session/create", JSONObject().put("sessionId", id).put("cwd", "/root/workspace"), timeoutSeconds=8)
    }
    squadStep(SquadDispatchStep.FollowSession,"没有收到成员的消息订阅确认。",reset=true){transport.followReady(id)}
    // A display label is not a prerequisite for a working session.
    runCatching{transport.rpc("session/rename", JSONObject().put("sessionId", id).put("title", title.take(60)), timeoutSeconds=4)}
        .onFailure{if(it is kotlinx.coroutines.CancellationException)throw it}
    return id
}

/** Called only for a locally confirmed room deletion after its plan has drained. No provider
 * request, workspace mutation, deletion of referenced originals or reliance on a display name. */
internal suspend fun DshClientState.retireSquadRoom(roomId:String,candidates:Set<String>,protected:Set<String>) {
    groupDirectory.owned.filterNotNull().first()
    withContext(Dispatchers.IO) {
        val exact=groupDirectory.forRemoval(roomId,candidates,protected)
        if(exact.isNotEmpty()) {
            for(sid in exact){liveCardCalls.forget(sid);LiveSurfaceStore.clearSession(context,sid)}
            purge.mark(exact)
            deletedIds.update { it+exact }
            if(runtime.state.value.phase in setOf("未连接","崩溃"))purgeDeleted()
        }
    }
}

internal suspend fun DshClientState.promptSquadMember(sessionId: String, body: String, model: ModelRef, effort: app.hoshino.harness.squad.SquadEffortDecision, images: List<app.hoshino.harness.squad.SquadFileInfo> = emptyList()) {
    check(effort.localLevel != ReasoningEffort.Ultra)
    released.remove(sessionId)
    metadata.edit().putBoolean("squad:$sessionId",true).remove("pending:$sessionId").apply()
    squadStep(SquadDispatchStep.Isolation,"内核没有确认只读隔离，未发送。",reset=true){
        check(squadApi().mobile("control",JSONObject().put("action","squad-lock").put("request",JSONObject().put("sessionId",sessionId)),timeoutSeconds=8).optBoolean("locked"))
    }
    sendOnce(sessionId, body, emptyList(), TurnOptions("chat", PermissionTier.ReadOnly, model, effort.localLevel, false),
        backgroundRequest = UUID.randomUUID().toString(), preserveProviderSettings = true, squadImages = images, allowRecovery = false, squadReasoning = effort)
}

internal suspend fun DshClientState.steerSquadMember(id: String, text: String) {
    val transport = squadApi()
    transport.rpc("session/prompt", JSONObject().put("sessionId", id).put("requestId", UUID.randomUUID().toString())
        .put("mode", "steer").put("content", promptContent(transport, id, text, emptyList())),timeoutSeconds=3)
}

internal suspend fun DshClientState.recoverSquadMemberTurn(id: String, startId: String): SquadTurnReceipt? {
    if (!metadata.getBoolean("squad:$id", false)) return null
    return withContext(Dispatchers.IO) {
        val entry = OriginalSessionHistory.readOne(context, id) ?: return@withContext null
        recoverSquadTurn(entry.events, startId)?.let { it.copy(text = vault.redact(it.text)) }
    }
}

internal suspend fun DshClientState.hasLiveCard(sid:String,call:String)=withContext(Dispatchers.IO){LiveSurfaceStore.read(context,sid,call)!=null}

internal suspend fun DshClientState.stopSquadMember(id: String) {
    liveCardCalls.forget(id)
    M2Notifications.ledger.revokeSession(id)
    val transport=squadApi()
    transport.rpc("session/cancel",JSONObject().put("sessionId",id),timeoutSeconds=3)
    for (item in steerTrackers[id]?.unconsumed().orEmpty()) {
        transport.rpc("session/updateQueue",JSONObject().put("sessionId",id).put("itemId",item).put("action",JSONObject().put("kind","remove")),timeoutSeconds=3)
    }
}
