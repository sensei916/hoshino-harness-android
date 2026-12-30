package app.hoshino.harness.squad

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock

internal class SquadCoordinator(
    val store: SquadStore,
    val transport: SquadTransport,
    val scope: CoroutineScope,
    val turnTimeout: Long = 300_000L,
    val outputFiles: SquadFileStorage? = null,
    val eventStartTimeout: Long = 20_000L,
    val dispatchTimeout: Long = 45_000L,
    val hardTurnTimeout: Long = 900_000L,
    val reconnectGrace: Long = 3_000L,
    val discussionGrace: Long = 6_000L,
) {
    val load = runCatching { store.read() }
    val lock = Mutex()
    val slots = Semaphore(2)
    val _rooms = MutableStateFlow(load.getOrDefault(emptyList()))
    val rooms = _rooms.asStateFlow()
    val _streaming = MutableStateFlow<Map<String, List<RoomLine>>>(emptyMap())
    val streaming = _streaming.asStateFlow()
    val _problem = MutableStateFlow(load.exceptionOrNull()?.let { "群聊记录无法读取；未覆盖原记录" })
    val problem = _problem.asStateFlow()
    // A lease belongs to one observed live turn, not merely to a reusable member session.
    class Lease(val member: String, val session: String) {
        val steerFence = Mutex()
        @Volatile var ended = false
    }
    class Live(val id: String, val job: Job) {
        val turns = mutableMapOf<String, Lease>()
        var stopping = false
    }
    val active = mutableMapOf<String, Live>()
    // The durable write contains *both* the surviving rooms and the pending cleanup receipt.
    // A crash in the gap before private kernel logs are retired cannot resurrect a room.
    init { if(load.isSuccess && store.retired().isNotEmpty()) scope.launch { lock.withLock { drainRetired() } } }
    data class PublicAnswer(val speaker: String, val body: String)
    data class Answer(val public: ReplyPost, val tokens: Int?,val cards:List<String> = emptyList())
    class TurnAborted : IllegalStateException()
}
