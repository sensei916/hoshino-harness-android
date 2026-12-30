package app.hoshino.harness.core

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.json.JSONObject
import app.hoshino.harness.core.DshClientState.TurnTokens

internal suspend fun DshClientState.durable(sid: String,event: JSONObject,replay:Boolean=false) {
    val seq=event.getInt("seq");if(!seen.getOrPut(sid) { mutableSetOf() }.add(seq))return
    // m3.4：删除 / 撤回 / 编辑 / 重试截掉的那段（内核已从模型上下文排除），界面重放时同样跳过。
    if(seq in hiddenOf(sid))return
    val id="e:$seq";val data=event.optJSONObject("data") ?: return
    val recordedAt = OriginalSessionHistory.time(event.opt("time")).takeIf { it > 0 }
    cachedRecords[sid]=(cachedRecords[sid].orEmpty().filterNot{it.optInt("seq")==seq}+event).takeLast(300)
    if(event.optString("type") in setOf("user/message","assistant/message")){val time=OriginalSessionHistory.time(event.opt("time"));sessionRows.update{rows->rows.map{if(it.id==sid)it.copy(updatedAt=time)else it}}}
    when(event.getString("type")) {
        "turn/start" -> {
            if (metadata.getBoolean("squad:$sid",false) &&
                !squadBoundaries.getOrPut(sid) { SquadTurnBoundary() }.start(seq,data)) return
            // This is dsh's actual numeric turn identity (NOT the session, sequence number or timestamp).
            if (!replay) (data.opt("turn") as? Number)?.toLong()?.takeIf { it >= 0 }?.let { liveApprovalTurns[sid]=it;liveCardCalls.start(sid,it) }
            attemptText.remove(sid)
            if (!replay) M2SafeMode.recordRunningMemory(context)
            val at = recordedAt ?: System.currentTimeMillis()
            tokenTurns[sid] = TurnTokens(at)
            currentTurn[sid] = id
            publish(HarnessEvent.TurnStarted(sid, id, at, replayed = replay))
            sessionRows.update { list -> list.map { if (it.id == sid) it.copy(running = true) else it } }
        }
        "turn/end" -> {
            val squad=metadata.getBoolean("squad:$sid",false)
            // Validate before changing running/approval/text state. A prior end in a
            // reconnect snapshot must never be attributed to the currently active turn.
            val ownedId = if (squad) squadBoundaries[sid]?.end(seq,data) ?: return else null
            if (!replay) (data.opt("turn") as? Number)?.toLong()?.takeIf { it >= 0 }?.let {
                liveApprovalTurns.remove(sid,it);liveCardCalls.end(sid,it); M2Notifications.ledger.revokeSession(sid,it)
            }
            if(!replay)metadata.edit().remove("pending:$sid").apply()
            val turnId = ownedId?.also { currentTurn.remove(sid,it) } ?: currentTurn.remove(sid) ?: id
            callTurn.keys.removeIf { it.startsWith("$sid:") }
            tokenTurns.remove(sid)?.takeIf{it.reported}?.let{u->publish(HarnessEvent.UsageReported(sid,turnId,Usage(u.input,u.output,u.cache,u.reasoning,((recordedAt ?: System.currentTimeMillis()) - u.start).coerceAtLeast(0))))}
            live.remove(sid)?.let { l -> if(l.text.isNotEmpty())publish(HarnessEvent.AssistantDone(sid,l.id));if(l.thinking.isNotEmpty())publish(HarnessEvent.ThinkingDone(sid,"r:${l.id}",android.os.SystemClock.elapsedRealtime()-l.started)) }
            val reason=data.optJSONObject("reason")
            val kind=reason?.optString("kind")
            val failure=reason?.optJSONObject("error")
            if(kind=="error") {
                // Publish preserved public text before terminal. The group collects terminal exactly once.
                attemptText.remove(sid)?.takeIf{it.isNotBlank()}?.let{kept->
                    publish(HarnessEvent.AssistantDelta(sid,"kept:$seq",kept+if(squad)"" else "\n\n> 回答在这里中断了，以上是已经收到的部分（已保留）。"))
                    publish(HarnessEvent.AssistantDone(sid,"kept:$seq"))
                }
            }
            if(!replay&&!AppSurface.foreground&&!squad)
                M2Notifications.post(context,"Hoshino 任务"+if(kind=="error")"失败"else"完成","打开应用查看会话结果")
            publish(HarnessEvent.TurnFinished(sid, turnId, kind=="aborted", recordedAt,
                failure=squadTurnFailure(kind,failure), replayed=replay))
            sessionRows.update { list -> list.map { if(it.id==sid)it.copy(running=false) else it } }
            scope.launch{persistCache()}
            scope.launch{runCatching{api().rpc("session/projections",JSONObject().put("sessionId",sid)).optJSONObject("values")?.let{publishContext(sid,it)}}}
            if(kind=="error") {
                val facts=listOfNotNull(failure?.optString("code")?.takeIf { it.isNotBlank() },failure?.optInt("status")?.takeIf { it in 100..599 }?.let { "HTTP $it" }).joinToString(" · ")
                val detail=failureDetail(sid,failure)
                val (why,action)=StabilityErrors.describe(failure?.optString("code"),failure?.optInt("status")?.takeIf{it in 100..599},failure?.optString("message"))
                publish(HarnessEvent.Notice(sid,"error:$seq",StabilityErrors.noticeText(why,action,"请求未完成${if(facts.isBlank()) "" else "（$facts）"}：$detail")))
            }
        }
        "user/message" -> when(data.optJSONObject("source")?.optString("kind")) {
            "user" -> {
                // 插话在进 inbox 时已画出气泡；被认领成 user/message 时只把状态改为「已加入当前任务」。
                val messageId=data.optString("id")
                if(messageId.isNotEmpty()&&steerTrackers[sid]?.onUserMessage(messageId)==true)Steering.set(SteerTracker.steerItemId(messageId),SteerState.Joined)
                else {
                    val blocks = data.optJSONArray("content")
                    publish(HarnessEvent.UserMessage(sid,id,DocumentReferencePrompt.visibleUserText(blocks),attachmentsOf(blocks)))
                }
            }
            // 停止交代被下一轮认领；它进 inbox 的事件不在已加载的这一页里时在这里补画。
            SteerTracker.STOP_NOTE_SOURCE -> trackerOf(sid).onNoteMessage(inboxMessage(data))?.let{applyInboxEffects(sid,listOf(it))}
        }
        // dsh 把失败的那次流式尝试落成 assistant/attempt（不进上下文）；重放时没有 live 缓冲，无事可做。
        "assistant/attempt" -> {attemptText[sid]=attemptTextOf(data);if(!replay)discardLive(sid)}
        "agent/inbox/spliced" -> {
            val inserted=data.optJSONArray("inserted")?.dshEventRows().orEmpty().map(::inboxMessage)
            applyInboxEffects(sid,trackerOf(sid).onSplice(data.optString("target"),data.optInt("start"),data.optInt("removedCount",0),inserted,data.optString("outcome").ifEmpty{null}))
        }
        "session/title" -> sessionRows.update { list -> list.map { if(it.id==sid)it.copy(title=data.optString("title",it.title)) else it } }
        "assistant/message" -> {
            data.optJSONObject("usage")?.let{usage->val u=tokenTurns.getOrPut(sid){TurnTokens(event.optLong("time",System.currentTimeMillis()))};u.reported=true;u.input+=usage.optInt("inputTokens");u.output+=usage.optInt("outputTokens");u.cache+=usage.optInt("cacheReadTokens");u.reasoning+=usage.optInt("reasoningTokens")}
            val message=data.getJSONObject("message");val text=content(message.optJSONArray("content"),"text")
            // Model-hosted search steps (see HostedSearchSteps) are process items, not thinking text.
            val (steps,reasoning)=HostedSearchSteps.split(message.optJSONArray("content")?.dshEventRows()?.filter{it.optString("type")=="reasoning"}?.map{it.optString("text")}.orEmpty())
            val l=live.remove(sid)
            if(l==null) {
                steps.forEachIndexed{i,step->HostedSearchSteps.events(sid,"ws:$id:$i",step).forEach{publish(it)}}
                if(reasoning.isNotEmpty()) {publish(HarnessEvent.ThinkingDelta(sid,"r:$id",reasoning));publish(HarnessEvent.ThinkingDone(sid,"r:$id",0))}
                if(text.isNotEmpty()) {publish(HarnessEvent.AssistantDelta(sid,id,text));publish(HarnessEvent.AssistantDone(sid,id))}
            } else {
                if(text.length>l.text.length && text.startsWith(l.text))publish(HarnessEvent.AssistantDelta(sid,l.id,text.substring(l.text.length)))
                if(text.isNotEmpty())publish(HarnessEvent.AssistantDone(sid,l.id))
                if(l.thinking.isNotEmpty())publish(HarnessEvent.ThinkingDone(sid,"r:${l.id}",android.os.SystemClock.elapsedRealtime()-l.started))
            }
        }
        "request/context" -> {data.optInt("contextWindow").takeIf{it>0}?.let{capacities[sid]=it;publish(HarnessEvent.ContextUsageChanged(sid,ContextUsage(0,it,emptyList())))}}
        "tool/call" -> { val call=data.getString("callId");calls["$sid:$call"]=id;currentTurn[sid]?.let{callTurn["$sid:$call"]=it};val name=data.getString("name");if(!replay && (name=="render_interactive_ui" || name=="pin_interactive_ui")) (data.opt("turn") as? Number)?.toLong()?.let{liveCardCalls.observed(dev.hoshino.bridge.LiveCallGate.Key(sid,it,seq.toLong(),call,name))};publish(HarnessEvent.ToolCallStarted(sid,id,name,name,data.getString("arguments"),when(name){"bash","terminal" -> ToolKind.Bash;"write","edit" -> ToolKind.Edit;else -> ToolKind.Generic},callId=call, recordedAt = recordedAt.takeIf { replay }));if(name=="bash")appendAgentTerminal(sid,"$ "+JSONObject(data.getString("arguments")).optString("command"),TerminalStream.Input) }
        "tool/result" -> {
            val result=data.getJSONObject("message")
            if(!replay)(data.opt("turn") as? Number)?.toLong()?.let{liveCardCalls.finished(sid,it,result.getString("toolCallId"))}
            val callId=calls["$sid:${result.getString("toolCallId")}"] ?: return
            publish(HarnessEvent.ToolCallOutput(sid,callId,content(result.optJSONArray("content"),"text")))
            publish(HarnessEvent.ToolCallFinished(sid,callId,if(result.optBoolean("isError"))ToolStatus.Failed else ToolStatus.Success, at = recordedAt))
            if(result.optString("toolName")=="bash" || terminalRows.value.any{it.id=="agent:$sid"})appendAgentTerminal(sid,content(result.optJSONArray("content"),"text"),if(result.optBoolean("isError"))TerminalStream.Error else TerminalStream.Output)
        }
    }
    if(event.getString("type")=="turn/end" && restartAfter.remove(sid))scope.launch {delay(500);restartKernel()}
}

internal suspend fun DshClientState.publishContext(sid:String,values:JSONObject) {
    val pressure=values.optJSONObject("contextPressure")
    val parts=values.optJSONObject("contextBreakdown")
    if(pressure==null && parts==null)return
    val breakdown=mutableListOf<Pair<String,Int>>()
    parts?.let{breakdown+=listOf("系统提示（估算）" to it.optInt("systemTokens"),"工具定义（估算）" to it.optInt("toolsTokens"),"会话消息（估算）" to it.optInt("messageTokens"))}
    if(pressure?.has("pressureTokens")==true)breakdown+="最近实际输入" to pressure.optInt("pressureTokens")
    if(pressure?.has("projectedTokens")==true)breakdown+="下次请求（估算）" to pressure.optInt("projectedTokens")
    val used=when{pressure?.has("projectedTokens")==true->pressure.optInt("projectedTokens");pressure?.has("pressureTokens")==true->pressure.optInt("pressureTokens");else->parts?.let{it.optInt("systemTokens")+it.optInt("toolsTokens")+it.optInt("messageTokens")} ?: 0}
    val limit=pressure?.optInt("contextWindow")?.takeIf{it>0} ?: capacities[sid] ?: 128000
    publish(HarnessEvent.ContextUsageChanged(sid,ContextUsage(used.coerceAtLeast(0),limit,breakdown)))
}
