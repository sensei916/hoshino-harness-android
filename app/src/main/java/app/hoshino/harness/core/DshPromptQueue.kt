package app.hoshino.harness.core

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

internal suspend fun DshClientState.selectModelOrExplain(client:dev.hoshino.bridge.SessionClient,selection:JSONObject,provider:Provider,modelInfo:ModelInfo,timeoutSeconds:Long=0){
    val first=try{client.rpc("session/selectModel",selection,timeoutSeconds);return}catch(failure:dev.hoshino.bridge.KernelRpcException){if(failure.code!=ModelUnavailable.CODE)throw failure;failure}
    val second=try{runCatching{client.reloadProviders(timeoutSeconds)};client.rpc("session/selectModel",selection,timeoutSeconds);return}catch(failure:dev.hoshino.bridge.KernelRpcException){if(failure.code!=ModelUnavailable.CODE)throw failure;failure}
    val codex=provider.id=="openai-codex"
    val stored=vault.list().firstOrNull{it.id==provider.id}
    val facts=ModelUnavailable.Facts(modelName=modelInfo.displayName.ifBlank{modelInfo.id},providerName=provider.name.ifBlank{provider.id},providerEnabled=provider.enabled,
        hasKey=stored?.let{vault.hasSecret(it.credentialRef)}?:false,chatGpt=codex,chatGptSignedIn=chatGptAuth.state.value.signedIn,
        proxySet=runCatching{dev.hoshino.bridge.KernelNetwork.kernelProxyEnvironment(context).isNotEmpty()}.getOrDefault(false))
    throw dev.hoshino.bridge.KernelRpcException(second.code,ModelUnavailable.message(vault.redact(second.message ?: first.message.orEmpty()),facts))
}

internal fun DshClientState.persistCache(){runCatching{val keep=preferredSessionId?:activeSession;nativeCache.save(sessionRows.value,cachedRecords.filterKeys{it==keep},vault::redact)}}

internal fun DshClientState.restoreVisibleCache(){runBlocking{withTimeout(2000){eventBus.subscriptionCount.first{it>0}};for((id,records)in cachedRecords.toMap()){for(event in records)runCatching{durable(id,event,true)};publishDeliveries(id)}}}

internal fun DshClientState.hasWaitingMessages()=outbox.list().isNotEmpty()

internal fun DshClientState.cancelWaiting(id:String){if(id.startsWith("waiting:"))outbox.remove(id)}

internal fun DshClientState.restoreWaitingMessages(){for(p in outbox.list())Hoshino.store.enqueue(p.sessionId,QueuedMessage(p.id,p.text,p.attachments))}

internal suspend fun DshClientState.flushOutbox(){
    if(!draining.compareAndSet(false,true))return
    try{val pending=outbox.list();if(pending.isEmpty())return;val existing=api().rpc("session/list",JSONObject()).getJSONArray("items").dshEventRows().map{it.getString("sessionId")}.toMutableSet();for(p in pending){
        try{
            if(p.sessionId !in existing){api().rpc("session/create",JSONObject().put("sessionId",p.sessionId).put("cwd",p.cwd));existing.add(p.sessionId);metadata.edit().remove("local:${p.sessionId}").apply()}
            api().follow(p.sessionId);pendingRequestIds[p.sessionId]=p.id;send(p.sessionId,p.text,p.attachments,p.options);outbox.remove(p.id);Hoshino.store.removeQueued(p.sessionId,p.id)
        }catch(failure:Exception){publish(HarnessEvent.Notice(p.sessionId,"waiting-error:${p.id}","等待内核消息仍已保留："+describeFailure(failure)))}finally{pendingRequestIds.remove(p.sessionId)}
    }}finally{draining.set(false)}
}

internal suspend fun DshClientState.promptContent(client: dev.hoshino.bridge.SessionClient, sessionId: String,
                                  text: String, attachments: List<Attachment>): JSONArray {
    val content = JSONArray().put(JSONObject().put("type","text").put("text",text))
    if (attachments.isEmpty()) return content
    val media = AppMedia(context)
    val documents = LocalDocumentRefs(context)
    val budget = DocumentReferencePrompt.perFileExcerptBudget(attachments.count {
        it.id.startsWith(LocalDocumentRefs.PREFIX) || it.kind == AttachmentKind.WorkspaceFile
    })
    for (attachment in attachments) {
        when {
            attachment.kind == AttachmentKind.File && attachment.id.startsWith(LocalDocumentRefs.PREFIX) -> {
                val key = attachment.id.removePrefix(LocalDocumentRefs.PREFIX)
                val ref = documents.lookup(key) ?: throw DocumentReferenceUnavailable(attachment.name)
                val excerpt = try { documents.read(ref) }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { throw DocumentReferenceUnavailable(ref.name) }
                content.put(DocumentReferencePrompt.local(ref.copy(name=vault.redact(ref.name)), excerpt, budget))
            }
            attachment.kind == AttachmentKind.WorkspaceFile -> {
                val block = withContext(Dispatchers.IO) {
                    val original = files.resolve(attachment.name)
                    if (!original.isFile || !original.canRead()) throw DocumentReferenceUnavailable(attachment.name)
                    DocumentReferencePrompt.workspace(files.publicPath(original), vault.redact(original.name),
                        original.length(), app.hoshino.harness.squad.readSquadDocument(original,original.name), budget)
                }
                content.put(block)
            }
            attachment.kind == AttachmentKind.Image || attachment.kind == AttachmentKind.Camera -> {
                val file = media.keepOriginal(sessionId,attachment)
                content.put(media.imageBlock(file,attachment.name))
            }
            else -> {
                // Older callers can still supply an already-imported legacy attachment.
                val file = media.keepOriginal(sessionId,attachment)
                content.put(JSONObject().put("type","file").put("receiptId",client.uploadFile(sessionId,file,attachment.name)))
            }
        }
    }
    return content
}

internal suspend fun DshClientState.steer(sessionId: String,text: String)=steer(sessionId,text,emptyList())

/**
 * 插话：dsh 原生 `session/prompt mode=steer`，消息进 inbox 的 next-step，在下一次模型请求前被当前任务认领，不另开任务。
 * 气泡与「已收到 → 已加入当前任务」的状态都从持久化的 inbox 事件推出（见 [SteerTracker]），重放后一致。
 */
internal suspend fun DshClientState.steer(sessionId: String,text: String,attachments:List<Attachment>) {
    val client=api();activeSession=sessionId
    client.rpc("session/prompt",JSONObject().put("sessionId",sessionId).put("requestId",UUID.randomUUID().toString()).put("mode","steer").put("content",promptContent(client,sessionId,text,attachments)))
}

/**
 * 撤回插话（m2.10 T1，对照 Mika 0.1.27 9bd29de）：dsh 原生 `session/updateQueue {action:{kind:"remove"}}`。
 * 内核串行处理 inbox：模型先取走则返回 `session/queue-item-not-found`，撤回与取走只有一个成功。
 * 先记下意图再发请求，移除事件即使先于响应到达也记为「已撤回」。
 */
internal suspend fun DshClientState.withdrawSteer(sessionId: String,itemId: String):SteerWithdrawal {
    val messageId=SteerTracker.messageIdOf(itemId)?:return SteerWithdrawal.NotWithdrawable
    val tracker=steerTrackers[sessionId]?:return SteerWithdrawal.NotWithdrawable
    if(!tracker.beginWithdraw(messageId))return if(tracker.states[messageId]==SteerState.Joined)SteerWithdrawal.AlreadyTaken else SteerWithdrawal.NotWithdrawable
    rememberWithdrawn(sessionId,messageId,true)
    return try {
        api().rpc("session/updateQueue",JSONObject().put("sessionId",sessionId).put("itemId",messageId).put("action",JSONObject().put("kind","remove")))
        SteerWithdrawal.Withdrawn
    } catch(cancelled:kotlinx.coroutines.CancellationException){tracker.withdrawFailed(messageId);if(tracker.states[messageId]!=SteerState.Withdrawn)rememberWithdrawn(sessionId,messageId,false);throw cancelled}
    catch(failure:Exception){
        tracker.withdrawFailed(messageId)
        if(tracker.states[messageId]==SteerState.Withdrawn)return SteerWithdrawal.Withdrawn
        rememberWithdrawn(sessionId,messageId,false)
        if((failure as? dev.hoshino.bridge.KernelRpcException)?.code=="session/queue-item-not-found")SteerWithdrawal.AlreadyTaken else SteerWithdrawal.Failed(describeFailure(failure))
    }
}

internal suspend fun DshClientState.resumeInterrupted(){
    if(M2SafeMode.enabled(context))return
    val client=api()
    val live=client.rpc("session/list",JSONObject()).getJSONArray("items").dshEventRows().associateBy{it.optString("sessionId")}
    val oldSquads=withContext(Dispatchers.IO){
        runCatching{
            app.hoshino.harness.squad.SquadStore(java.io.File(context.filesDir,"squad-studio-v1.json")).read()
                .flatMap{it.members}.mapNotNull{it.session}.toSet()
        }.getOrNull()
    }
    for(row in sessionRows.value){
        val id=row.id
        // Never infer ownership from a user-editable direct chat title.
        val group=metadata.getBoolean("squad:$id",false) || id in oldSquads.orEmpty()
        if(group){
            metadata.edit().putBoolean("squad:$id",true).remove("pending:$id").apply()
            continue
        }
        // A legacy-looking ambiguous name is a reason not to automatically retry; it is not a group marker.
        if(row.title.startsWith("群聊 · "))continue
        // If old room metadata is corrupt, don't guess at ownership while recovering a queued prompt.
        if(automaticRecoveryAllowed(group,oldSquads!=null,metadata.getBoolean("pending:$id",false),live[id]?.optBoolean("running")==true)){
            client.rpc("session/prompt",JSONObject().put("sessionId",id).put("requestId",UUID.randomUUID().toString())
                .put("mode","queue").put("content",JSONArray().put(JSONObject().put("type","text").put("text",
                    "Resume the interrupted user task from the persisted session log and last completed step. Inspect actual files before repeating any side effect. Do not duplicate completed actions."))))
        }
    }
}

internal fun DshClientState.hiddenOf(sid:String):HiddenRanges=hiddenCache.getOrPut(sid){HiddenRanges.parse(metadata.getString("hidden:$sid",null))}

internal fun DshClientState.attemptTextOf(data:JSONObject):String{
    val out=StringBuilder()
    for(record in data.optJSONArray("stream")?.dshEventRows().orEmpty()){
        val chunk=record.optJSONObject("chunk")?:record
        if(chunk.optString("type")=="text-delta")out.append(chunk.optString("text"))
    }
    return out.toString()
}
