package app.hoshino.harness.squad

import app.hoshino.harness.core.ConnectionState
import app.hoshino.harness.core.DshHarnessClient
import app.hoshino.harness.core.HarnessEvent
import app.hoshino.harness.core.ModelRef
import app.hoshino.harness.core.SquadTurnReceipt
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.json.JSONObject

internal interface SquadTransport {
    val connected: Boolean
    val events: SharedFlow<HarnessEvent>
    val connectionState: StateFlow<ConnectionState>? get() = null
    fun available(model: ModelRef): Boolean
    fun effortChoices(model: ModelRef): List<String> = emptyList()
    suspend fun open(title: String): String = error("创建群成员必须指定群聊")
    suspend fun openForRoom(roomId: String, title: String): String = open(title)
    /** Only marks exclusively owned local member logs for collection; never replays a request. */
    suspend fun retireRoom(roomId: String, candidates: Set<String>, protected: Set<String>) {}
    suspend fun send(id: String, body: String, model: ModelRef, effort: SquadEffortDecision)
    fun canSee(model: ModelRef): Boolean = false
    suspend fun sendVisual(id: String, body: String, model: ModelRef, effort: SquadEffortDecision, images: List<SquadFileInfo>) {
        check(images.isEmpty())
        send(id,body,model,effort)
    }
    suspend fun hasRenderedCard(session:String,call:String):Boolean=false
    suspend fun bindPublicProfile(session:String,profileId:String){error("此内核没有智能体工坊")}
    suspend fun steer(id: String, body: String)
    suspend fun stop(id: String)
    suspend fun recover(id: String, observedTurn: String): SquadTurnReceipt? = null
    fun safeError(t: Throwable): String
}

internal class KernelSquadTransport(private val client: DshHarnessClient) : SquadTransport {
    override val connected get() = client.connection.value == ConnectionState.Connected
    override val events get() = client.events
    override val connectionState get() = client.connection
    override fun available(model: ModelRef) = client.providers.value.any { p ->
        p.enabled && p.id == model.providerId && p.models.any { it.id == model.modelId }
    }
    override fun effortChoices(model: ModelRef): List<String> {
        val p = client.providers.value.firstOrNull { it.enabled && it.id == model.providerId } ?: return emptyList()
        return SquadReasoning.choices(p.models.firstOrNull { it.id == model.modelId }, p)
    }
    override suspend fun openForRoom(roomId:String,title: String) = client.createSquadMemberSession(roomId,title)
    override suspend fun retireRoom(roomId:String,candidates:Set<String>,protected:Set<String>) =
        client.retireSquadRoom(roomId,candidates,protected)
    override suspend fun send(id: String, body: String, model: ModelRef, effort: SquadEffortDecision) =
        client.promptSquadMember(id, body, model, effort)
    override fun canSee(model: ModelRef) = client.providers.value.any { p ->
        p.enabled && p.id == model.providerId && p.models.any { it.id == model.modelId && it.vision }
    }
    override suspend fun sendVisual(id: String, body: String, model: ModelRef, effort: SquadEffortDecision, images: List<SquadFileInfo>) =
        client.promptSquadMember(id, body, model, effort, images)
    override suspend fun steer(id: String, body: String) = client.steerSquadMember(id, body)
    override suspend fun hasRenderedCard(session:String,call:String)=client.hasLiveCard(session,call)
    override suspend fun bindPublicProfile(session:String,profileId:String) {
        val req=JSONObject().put("op","bind").put("sessionId",session).put("id",profileId).put("publicOnly",true)
        check(client.control("custom-ai",req).getJSONObject("profile").getString("id")==profileId)
    }
    override suspend fun stop(id: String) = client.stopSquadMember(id)
    override suspend fun recover(id: String, observedTurn: String) = client.recoverSquadMemberTurn(id, observedTurn)
    override fun safeError(t: Throwable) = client.describeFailure(t).take(240)
}
