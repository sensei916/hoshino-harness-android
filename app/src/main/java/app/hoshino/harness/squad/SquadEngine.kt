package app.hoshino.harness.squad

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

internal class SquadEngine(
    store: SquadStore,
    transport: SquadTransport,
    scope: CoroutineScope,
    turnTimeout: Long = 300_000L,
    outputFiles: SquadFileStorage? = null,
    eventStartTimeout: Long = 20_000L,
    dispatchTimeout: Long = 45_000L,
    hardTurnTimeout: Long = 900_000L,
    reconnectGrace: Long = 3_000L,
    discussionGrace: Long = 6_000L,
) {
    private val implementation = SquadCoordinator(
        store, transport, scope, turnTimeout, outputFiles, eventStartTimeout,
        dispatchTimeout, hardTurnTimeout, reconnectGrace, discussionGrace,
    )
    val rooms get() = implementation.rooms
    val streaming get() = implementation.streaming
    val problem get() = implementation.problem
    suspend fun create(title: String, members: List<RoomMember>, mode: RoomMode, rounds: Int = 2): String = implementation.create(title, members, mode, rounds)
    suspend fun delete(id: String) = implementation.delete(id)
    suspend fun rename(id:String,name:String) = implementation.rename(id, name)
    /** Atomic, by stable seat id, and available while a reply is in flight. Never drops a
     * session, restarts a turn, or restores a stale copy of another member. */
    suspend fun editMember(id: String, memberId: String, name: String, avatar: String, effort: String) = implementation.editMember(id, memberId, name, avatar, effort)
    suspend fun chooseMode(id: String, mode: RoomMode, rounds: Int) = implementation.chooseMode(id, mode, rounds)
    suspend fun configure(id: String, members: List<RoomMember>) = implementation.configure(id, members)
    suspend fun resume(id: String) = implementation.resume(id)
    suspend fun submit(id: String, message: String, selected: Set<String>, files: List<SquadFile> = emptyList()) = implementation.submit(id, message, selected, files)
    suspend fun pause(id: String) = implementation.pause(id)
}
