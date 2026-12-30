package app.hoshino.harness.core

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.json.JSONArray
import org.json.JSONObject
import app.hoshino.harness.core.DshClientState.Live

internal fun JSONArray.dshEventRows()=(0 until length()).map { getJSONObject(it) }

/** Kernel recovery audit (redacted, no tool data): filesDir/hoshino/kernel-audit.log, last ~200 lines kept. */
internal fun DshClientState.audit(kind:String,detail:String){runCatching{val f=java.io.File(context.filesDir,"hoshino/kernel-audit.log");f.parentFile?.mkdirs();val crash=runCatching{dev.hoshino.bridge.KernelRecovery.crashReason(runtime.state.value.logs.map{it.toString()})}.getOrNull();val lines=(if(f.isFile)f.readLines() else emptyList())+("${System.currentTimeMillis()} $kind $detail"+(crash?.let{" crash=$it"}?:""));f.writeText(lines.takeLast(200).joinToString("\n")+"\n")}}

internal fun DshClientState.content(array: JSONArray?,type: String)=array?.dshEventRows()?.filter { it.optString("type")==type }?.joinToString("") { it.optString("text") }.orEmpty()

internal fun DshClientState.attachmentsOf(array: JSONArray?): List<Attachment> = array?.dshEventRows().orEmpty().mapIndexedNotNull { index, block ->
    when (block.optString("type")) {
        "image", "file" -> {
            val a = block.optJSONObject("attachment") ?: JSONObject()
            Attachment(a.optString("attachmentId"), a.optString("name","附件"),
                if (block.optString("type")=="image") AttachmentKind.Image else AttachmentKind.File,
                "${a.optLong("bytes")/1024} KB")
        }
        "text" -> if (index > 0) DocumentReferencePrompt.decode(block) else null
        else -> null
    }
}

internal fun DshClientState.inboxMessage(m: JSONObject): InboxMessage {
    val source = m.optJSONObject("source") ?: JSONObject()
    val blocks = m.optJSONArray("content")
    return InboxMessage(m.optString("id"), source.optString("kind"), source.optString("rpcId").ifEmpty{null},
        DocumentReferencePrompt.visibleUserText(blocks), source.optString("display").ifEmpty{null}, attachmentsOf(blocks))
}

/** 把 inbox 变化画到界面：插话气泡及其去向、停止后的交代。 */
internal suspend fun DshClientState.applyInboxEffects(sid:String,effects:List<InboxEffect>){
    val tracker=steerTrackers[sid]
    for(effect in effects)when(effect){
        is InboxEffect.SteerAdded -> {val item=SteerTracker.steerItemId(effect.message.id);Steering.set(item,tracker?.states?.get(effect.message.id)?:SteerState.Received);publish(HarnessEvent.UserMessage(sid,item,effect.message.text,effect.message.attachments,steer=true))}
        is InboxEffect.SteerCancelled -> Steering.set(SteerTracker.steerItemId(effect.messageId),SteerState.Cancelled)
        // 撤回成功：气泡从对话里去掉（胶囊等其他读 SessionStore 的地方同样看不到）。
        is InboxEffect.SteerWithdrawn -> {val item=SteerTracker.steerItemId(effect.messageId);Steering.set(item,SteerState.Withdrawn);publish(HarnessEvent.ItemDiscarded(sid,item))}
        is InboxEffect.StopNoteAdded -> effect.message.display?.takeIf{it.isNotBlank()}?.let{text->val item=SteerTracker.stopNoteItemId(effect.message.id);publish(HarnessEvent.AssistantDelta(sid,item,"**已停止 · 停止前的交代**\n\n"+vault.redact(text)));publish(HarnessEvent.AssistantDone(sid,item))}
    }
}

/** 快照只带最近一页事件；用其中的 dsh `inbox` 投影校正插话镜像（见 [SteerTracker.seed]）。 */
private suspend fun DshClientState.seedInbox(sid:String,projections:JSONObject?){
    val inbox=projections?.optJSONObject("values")?.optJSONObject("inbox") ?: return
    val turn=inbox.optJSONArray("next-turn")?.dshEventRows().orEmpty().map(::inboxMessage)
    val step=inbox.optJSONArray("next-step")?.dshEventRows().orEmpty().map(::inboxMessage)
    applyInboxEffects(sid,trackerOf(sid).seed(turn,step))
}

internal suspend fun DshClientState.accept(sid: String,frame: JSONObject) {
    if(sid in deletedIds.value)return
    when(frame.optString("type")) {
        "snapshot" -> {
            val pending=metadata.getBoolean("pending:$sid",false)
            val records=frame.getJSONArray("records").dshEventRows()
            records.forEach { record -> durable(sid,record.getJSONObject("event"),true) }
            publishDeliveries(sid)
            seedInbox(sid,frame.optJSONObject("projections"))
            if(pending){val last=records.map{it.getJSONObject("event")}.lastOrNull{it.optString("type") in setOf("turn/start","turn/end")};if(last?.optString("type")=="turn/end"&&last.optJSONObject("data")?.optJSONObject("reason")?.optString("kind")=="completed")metadata.edit().remove("pending:$sid").apply()}
            frame.optJSONObject("projections")?.optJSONObject("values")?.let{publishContext(sid,it)}
        }
        "event" -> durable(sid,frame.getJSONObject("event"))
        "assistant-stream" -> {
            val f=frame.getJSONObject("frame")
            when(f.optString("type")) {
                // 上一次尝试没有落成 assistant/message 就开始了新的尝试 = 那次请求失败、正在重试：清掉它已流出的半句。
                "start" -> {discardLive(sid);live[sid]=Live("a:${f.getString("attemptId")}")}
                "chunk" -> {
                    val l=live.getOrPut(sid) { Live("a:${f.getString("attemptId")}") };val chunk=f.getJSONObject("chunk");val delta=chunk.optString("text")
                    when(chunk.optString("type")) {
                        "text-delta" -> { l.text.append(delta);publish(HarnessEvent.AssistantDelta(sid,l.id,delta)) }
                        "reasoning-delta" -> if(HostedSearchSteps.isStep(delta))HostedSearchSteps.events(sid,"ws:${l.id}:${l.steps++}",delta).forEach{publish(it)} else { l.thinking.append(delta);publish(HarnessEvent.ThinkingDelta(sid,"r:${l.id}",delta)) }
                    }
                }
                "end" -> live[sid]?.let { l -> if(l.text.isNotEmpty())publish(HarnessEvent.AssistantDone(sid,l.id));if(l.thinking.isNotEmpty())publish(HarnessEvent.ThinkingDone(sid,"r:${l.id}",android.os.SystemClock.elapsedRealtime()-l.started)) }
            }
        }
    }
}

/** 断流重试（m2.10 T4，对照 Mika 0.1.24）：失败的那次尝试已流出的正文/思考不留在界面上，重试的回答不会重复半句。 */
internal suspend fun DshClientState.discardLive(sid:String){
    val l=live.remove(sid)?:return
    for(item in StreamRetry.discardedItems(l.id,l.text.isNotEmpty(),l.thinking.isNotEmpty(),l.steps))publish(HarnessEvent.ItemDiscarded(sid,item))
}
