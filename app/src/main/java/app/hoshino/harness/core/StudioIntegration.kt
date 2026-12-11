package app.hoshino.harness.core

import app.hoshino.harness.squad.SquadReasoning
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.json.JSONObject

/** Only exact user-configured routes; a local endpoint never falls back to an anonymous hosted service. */
internal data class StudioRoute(val ref:ModelRef,val protocol:String,val local:ReasoningEffort,val wire:String?) {
    companion object {
        fun from(profile:JSONObject,providers:List<Provider>,defaultModel:ModelRef?,interactive:Boolean=false):StudioRoute {
            val primary=profile.optJSONObject("primary")
            val ref=if(primary!=null)ModelRef(primary.getString("providerId"),primary.getString("modelId")) else requireNotNull(defaultModel){"请先选择试跑模型"}
            val provider=providers.firstOrNull{it.enabled && it.id==ref.providerId} ?: error("绑定的供应商未启用")
            val model=provider.models.firstOrNull{it.id==ref.modelId} ?: error("请在工坊重新选择有效的模型")
            val key=profile.optString("reasoning").lowercase()
            val offered=SquadReasoning.choices(model,provider)
            // Ultra is an app-wide orchestration option. Isolated trials/squad never spawn agents
            // or invent a provider wire setting for it; send the highest positively advertised setting.
            val wire=if(key=="ultra")offered.lastOrNull{it!="off"} else key.takeIf{it in offered}
            return StudioRoute(ref,provider.protocol.name,if(key=="ultra" && interactive)ReasoningEffort.Ultra else ReasoningEffort.parse(wire)?:if(wire=="minimal")ReasoningEffort.Low else ReasoningEffort.Off,wire)
        }
    }
}

/** Human-initiated A/B: one dedicated, hidden, hard tool-locked dsh session per call. Never steer,
 * reuse an owner's chat, persist a draft as a persona, or retry a provider charge automatically. */
suspend fun DshHarnessClient.runStudioTrial(profile:JSONObject,input:String):JSONObject=coroutineScope {
    require(input.isNotBlank() && input.length<=8000)
    check(connection.value==ConnectionState.Connected){"先连接本地内核再试跑"}
    val room=UUID.randomUUID().toString()
    val sid=createSquadMemberSession(room,"工坊临时试跑")
    var complete=false
    try {
        val response=async(start=CoroutineStart.UNDISPATCHED) {
            var got:String?=null
            val parts=linkedMapOf<String,StringBuilder>()
            val terminal=withTimeout(300_000) {
                events.filter { it.sessionId==sid }.first { e ->
                    when(e){
                        is HarnessEvent.TurnStarted->if(!e.replayed && got==null)got=e.turnId
                        is HarnessEvent.AssistantDelta->if(got!=null){
                            val text=parts.getOrPut(e.id){StringBuilder()}
                            if(text.length+e.delta.length>128_000)error("试跑结果超过本地展示上限")
                            text.append(e.delta)
                        }
                        is HarnessEvent.ItemDiscarded->parts.remove(e.id)
                        else->Unit
                    }
                    e is HarnessEvent.TurnFinished && !e.replayed && got!=null && e.turnId==got
                } as HarnessEvent.TurnFinished
            }
            check(!terminal.cancelled && terminal.failure==null){terminal.failure ?: "试跑已停止"}
            parts.values.lastOrNull{it.isNotBlank()}?.toString() ?: error("供应商未返回可展示的文本")
        }
        try {
            val sent=submitStudioTrial(sid,profile,input.trim())
            val result=response.await()
            complete=true
            JSONObject().put("text",result).put("parameters",sent)
        } finally { response.cancel() }
    } finally { withContext(NonCancellable) {
        if(!complete) runCatching{withTimeout(3_000){stopSquadMember(sid)}}
        if(complete)runCatching{withTimeout(3_000){control("custom-ai",JSONObject().put("op","unbind").put("sessionId",sid))}}
        releaseSession(sid)
        retireSquadRoom(room,setOf(sid),emptySet())
    } }
}
