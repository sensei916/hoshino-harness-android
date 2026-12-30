package app.hoshino.harness.squad

import app.hoshino.harness.core.ReasoningEffort
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.withLock

internal fun SquadCoordinator.publishLive(roomId: String, id: String, line: RoomLine?) {
    _streaming.update { all ->
        val prior = all[roomId].orEmpty()
        val previous = prior.firstOrNull { it.id == id }
        if (previous == line) return@update all
        val next = if (line == null) prior.filterNot { it.id == id }
            else if (previous == null) (prior + line).sortedBy { it.at }
            else prior.map { if (it.id == id) line else it }
        if (next.isEmpty()) all - roomId else all + (roomId to next)
    }
}

internal suspend fun SquadCoordinator.create(title: String, members: List<RoomMember>, mode: RoomMode, rounds: Int = 2): String = lock.withLock {
    check(load.isSuccess && _rooms.value.size < 12) { problem.value ?: "最多保留 12 个工作室" }
    require(title.trim().length in 1..60)
    require(members.all { it.effort != ReasoningEffort.Ultra && transport.available(it.model) && it.session == null })
    SquadPlan.from("", members.map { it.seat }, emptySet(), RoomMode.Managed, rounds)
    val id = uuid()
    save(_rooms.value + SquadRoom(id, title.trim(), members, mode, rounds = rounds))
    id
}

internal suspend fun SquadCoordinator.delete(id: String) = lock.withLock {
    val victim = room(id)
    check(id !in active) { "本轮还在运行。先暂停，等成员停止后再删除。" }
    val remaining = _rooms.value.filterNot { it.id==id }
    val candidates=victim.members.mapNotNullTo(hashSetOf()){it.session}
    withContext(NonCancellable + Dispatchers.IO) {
        store.remove(remaining,id,candidates)
        _rooms.value=remaining
        _streaming.update { it-id }
        _problem.value=null
        drainRetired()
    }
}

internal suspend fun SquadCoordinator.drainRetired() {
    val protected = _rooms.value.flatMap { it.members }.mapNotNullTo(hashSetOf()) { it.session }
    for ((id,owned) in store.retired()) {
        try {
            transport.retireRoom(id,owned,protected)
            withContext(NonCancellable + Dispatchers.IO) { store.acknowledgeRemoval(_rooms.value,id) }
        } catch(c:CancellationException) { throw c }
          catch(_:Exception) { _problem.value="群聊已删除，成员的本地日志将在下次打开群聊时继续清理" }
    }
}

internal suspend fun SquadCoordinator.rename(id:String,name:String) = lock.withLock {
    val title=name.trim()
    require(title.length in 1..60 && title.none{it.isISOControl()}) { "群名需为 1–60 个可显示字符" }
    replace(id) { it.copy(title=title) }
}

/** Atomic, by stable seat id, and available while a reply is in flight. Never drops a
 * session, restarts a turn, or restores a stale copy of another member. */
internal suspend fun SquadCoordinator.editMember(id: String, memberId: String, name: String, avatar: String, effort: String) = lock.withLock {
    val before = room(id)
    val old = before.members.firstOrNull { it.seat.id == memberId } ?: error("该成员已不存在")
    val clean = name.trim()
    require(clean.length in 1..24 && clean.all { it.isLetterOrDigit() || it in "-_" }) { "成员称呼需为 1–24 个字符，仅限字母、汉字、数字、短横线、下划线" }
    require(app.hoshino.harness.ui.squad.SquadAvatars.valid(avatar)) { "头像格式无效，请重新选择" }
    // Permit independent name/avatar edits to a historical or disabled model. Never
    // silently substitute another model or resurrect a now-unsupported requested tier.
    require(effort == old.squadEffortKey || effort.isEmpty() || effort in transport.effortChoices(old.model)) {
        "该模型未声明此推理档位；可以改用自动"
    }
    val value = (if (effort == old.squadEffortKey) old else old.withSquadEffort(effort))
        .copy(seat = old.seat.copy(name = clean), avatar = avatar)
    val members = before.members.map { if (it.seat.id == memberId) value else it }
    require(members.none { it.seat.id != memberId && it.seat.name.equals(clean, true) }) { "这个群里已有同名成员" }
    replace(id) { it.copy(members = members) }
}

internal suspend fun SquadCoordinator.chooseMode(id: String, mode: RoomMode, rounds: Int) = lock.withLock {
    require(rounds in 1..2)
    check(id !in active) { "先暂停当前轮次再切换模式" }
    replace(id) { it.copy(mode = mode, rounds = rounds) }
}

internal suspend fun SquadCoordinator.configure(id: String, members: List<RoomMember>) = lock.withLock {
    check(id !in active) { "先暂停当前轮次再编辑成员" }
    val before = room(id)
    require(members.all { it.effort != ReasoningEffort.Ultra && transport.available(it.model) })
    SquadPlan.from("", members.map { it.seat }, emptySet(), RoomMode.Managed, before.rounds)
    replace(id) { room -> room.copy(members = members.map { value ->
        val same = before.members.firstOrNull { it.seat.id == value.seat.id && it.model == value.model &&
            it.seat.role == value.seat.role && it.brief == value.brief && it.profileId==value.profileId }
        value.copy(session = same?.session)
    }) }
}

internal suspend fun SquadCoordinator.resume(id: String) = lock.withLock {
    check(id !in active) { "正在等待成员停止" }
    replace(id) { it.copy(paused = false) }
    Unit
}
