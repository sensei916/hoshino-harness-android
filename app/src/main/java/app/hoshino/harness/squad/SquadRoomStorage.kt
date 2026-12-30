package app.hoshino.harness.squad

import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

internal fun SquadCoordinator.room(id: String) = _rooms.value.firstOrNull { it.id == id } ?: error("工作室不存在")

internal fun SquadCoordinator.patchRoom(id: String, patch: (SquadRoom) -> SquadRoom): List<SquadRoom> {
    room(id)
    return _rooms.value.map { if (it.id == id) patch(it).let { v -> v.copy(lines = v.lines.takeLast(60)) } else it }
}

internal suspend fun SquadCoordinator.replace(id: String, patch: (SquadRoom) -> SquadRoom) = save(patchRoom(id, patch))

// Status/stop cleanup must release in-memory state even if an already-started round hits a disk write failure.
// Initial user sends still require the stricter durable [replace] before dispatching anything.
internal suspend fun SquadCoordinator.settle(id: String, patch: (SquadRoom) -> SquadRoom) {
    val updated = patchRoom(id, patch)
    try { save(updated) }
    catch (e: Exception) {
        currentCoroutineContext().ensureActive()
        _rooms.value = updated
        _problem.value = "本地群聊记录暂时写不进去，部分状态只保留在当前页面"
    }
}

internal suspend fun SquadCoordinator.save(values: List<SquadRoom>) {
    check(load.isSuccess)
    withContext(Dispatchers.IO + NonCancellable) { store.write(values); _rooms.value = values; _problem.value = null }
}

internal fun SquadCoordinator.line(text: String) = RoomLine(uuid(), null, text, now())

internal fun SquadCoordinator.note(text: String) = RoomLine(uuid(), null, text, now(), note = true)

internal fun SquadCoordinator.uuid() = UUID.randomUUID().toString()

internal fun SquadCoordinator.now() = System.currentTimeMillis()
