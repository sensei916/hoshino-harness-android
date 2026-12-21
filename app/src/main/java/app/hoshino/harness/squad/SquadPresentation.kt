package app.hoshino.harness.squad

import android.content.Context
import android.util.Base64
import app.hoshino.harness.core.DshHarnessClient
import app.hoshino.harness.core.HarnessClient
import app.hoshino.harness.core.ModelRef
import app.hoshino.harness.core.ReasoningEffort
import app.hoshino.harness.ui.squad.*
import app.hoshino.harness.ui.squad.SquadRoom as UiRoom
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.json.JSONArray

internal class SquadPresentation(
    context: Context,
    private val client: HarnessClient,
) : SquadController {
    private val errors = MutableStateFlow<String?>(null)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + CoroutineExceptionHandler { _, e ->
        errors.value = client.describeFailure(e).take(200).ifBlank { "工作室暂停，请检查内核连接" }
    })
    private val fileStorage = squadStorage(context)
    private val kernel = client as? DshHarnessClient
    private val engine = kernel?.let {
        SquadEngine(SquadStore(File(context.filesDir, "squad-studio-v1.json")), KernelSquadTransport(it), scope, outputFiles = fileStorage)
    }
    init {
        engine?.let { e -> scope.launch {
            if(e.problem.value==null) fileStorage.prune(e.rooms.value.flatMap { it.lines }.flatMap { it.files }.mapTo(hashSetOf()){it.id})
        } }
    }
    private val emptyRooms = MutableStateFlow<List<SquadRoom>>(emptyList())
    private val noProblem = MutableStateFlow<String?>("此版本未连接到真实内核")
    private data class Offered(val reference: ModelRef, val choice: SquadModelChoice)
    private val offer = client.providers.map { providers ->
        providers.filter { it.enabled }.flatMap { p -> p.models.map { m ->
            val ref = ModelRef(p.id, m.id)
            val key = Base64.encodeToString(JSONArray(listOf(p.id, m.id)).toString().encodeToByteArray(),
                Base64.NO_WRAP or Base64.NO_PADDING or Base64.URL_SAFE)
            Offered(ref, SquadModelChoice(key, m.displayName.ifBlank { m.id }, p.name, SquadReasoning.choices(m, p)))
        } }
    }.stateIn(scope, SharingStarted.Eagerly, emptyList())

    private val projection = SquadRoomProjection()
    override val state = combine(engine?.rooms ?: emptyRooms, engine?.streaming ?: flowOf(emptyMap()), offer, errors, engine?.problem ?: noProblem) { rooms, live, models, err, load ->
        val projected = projection.rooms(rooms, live, models) { ref -> models.firstOrNull { it.reference == ref }?.choice?.id }
        SquadState(projected, models.map { it.choice }, tools = emptyList(), error = err ?: load)
    }.stateIn(scope, SharingStarted.Eagerly, SquadState())

    override suspend fun perform(action: SquadAction): Result<String?> = try {
        val e = checkNotNull(engine) { "此版本未连接到真实内核" }
        val value = when (action) {
            SquadAction.Refresh -> { kernel?.startKernel(); null }
            is SquadAction.Create -> e.create(action.name, action.members.map(::select), mode(action.mode), action.rounds)
            is SquadAction.Configure -> { e.configure(action.roomId, action.members.map(::select)); null }
            is SquadAction.EditMember -> { e.editMember(action.roomId, action.memberId, action.name, action.avatar, action.effort); null }
            is SquadAction.Route -> { e.chooseMode(action.roomId, mode(action.mode), action.rounds); null }
            is SquadAction.Send -> { e.submit(action.roomId, action.text, action.memberIds.toSet(), action.files.map{fileStorage.forDispatch(it)}); null }
            is SquadAction.Rename -> { e.rename(action.roomId,action.name); null }
            is SquadAction.Delete -> { e.delete(action.roomId); null }
            is SquadAction.Pause -> { if (action.paused) e.pause(action.roomId) else e.resume(action.roomId); null }
        }
        errors.value = null
        Result.success(value)
    } catch (e: CancellationException) { throw e }
    catch (e: Exception) {
        val why = if (e is IllegalArgumentException || e is IllegalStateException) e.message
            else client.describeFailure(e)
        val published = why.orEmpty().take(200).ifBlank { "操作未完成" }
        errors.value = published
        Result.failure(IllegalStateException(published))
    }

    companion object {
        private var last: Pair<HarnessClient, SquadPresentation>? = null
        @Synchronized fun of(context: Context, client: HarnessClient): SquadPresentation {
            last?.takeIf { it.first === client }?.let { return it.second }
            last?.second?.scope?.cancel()
            return SquadPresentation(context.applicationContext, client).also { last = client to it }
        }
    }

    fun selectedModel(choice:String?)=offer.value.firstOrNull{it.choice.id==choice}?.reference

    private fun select(spec: SquadMemberSpec): RoomMember {
        val model = offer.value.firstOrNull { it.choice.id == spec.modelId } ?: error("选择一个已启用的模型")
        require((spec.effort.isEmpty() || spec.effort in model.choice.efforts) && spec.tools.isEmpty()) { "当前档位或工具不可用" }
        return RoomMember(Seat(spec.id, spec.name.trim(), spec.role.trim().take(120)), model.reference, ReasoningEffort.Off,
            brief = spec.brief.take(1000), profileId=spec.profileId, avatar = spec.avatar.also { require(SquadAvatars.valid(it)) { "无效的成员头像" } }).withSquadEffort(spec.effort)
    }

    private fun mode(mode: SquadMode) = when (mode) {
        SquadMode.MANAGED -> RoomMode.Managed
        SquadMode.DISCUSS -> RoomMode.Brainstorm
        SquadMode.MENTION -> RoomMode.Mention
    }
}

internal fun presentSquadRoom(room: SquadRoom, live: List<RoomLine>, modelId: (ModelRef) -> String?): UiRoom {
    // Never store a separate wait flag: the opener's terminal or paused snapshot
    // immediately clears every follower's wait, even without a successful handoff.
    val opening = if (room.paused) null else
        room.steps.firstOrNull()?.takeIf { head ->
            room.steps.size > 1 && room.steps.all { it.phase == RoundRole.Statement } &&
                (head.status == RoomStepStatus.Waiting || head.status == RoomStepStatus.Running) &&
                room.steps.none { it.member != head.member && it.status != RoomStepStatus.Waiting }
        }
    val openingNote = opening?.let { opener ->
        room.members.firstOrNull { it.seat.id == opener.member }?.seat?.name?.let { "等待「$it」结束开场" }
    }
    fun waitNote(step: RoomStep) = openingNote?.takeIf {
        step.member != opening?.member && step.status == RoomStepStatus.Waiting
    }
    val members = room.members.map { m ->
        val steps = room.steps.filter { it.member == m.seat.id }
        val phase = when {
            room.paused -> SquadPhase.PAUSED
            steps.any { it.status == RoomStepStatus.Running && it.phase == RoundRole.Critique } -> SquadPhase.CHECKING
            steps.any { it.status == RoomStepStatus.Running } -> SquadPhase.WORKING
            steps.any { waitNote(it) != null } -> SquadPhase.WAITING_FOR_OPENING
            steps.any { it.status == RoomStepStatus.Waiting } -> SquadPhase.QUEUED
            steps.any { it.status == RoomStepStatus.Blocked } -> SquadPhase.BLOCKED
            else -> SquadPhase.IDLE
        }
        val tokens = room.lines.lastOrNull { it.member == m.seat.id }?.sample?.toLong()
        SquadMember(SquadMemberSpec(m.seat.id,m.seat.name,m.seat.role,modelId(m.model).orEmpty(),m.squadEffortKey,m.brief,avatar=m.avatar,profileId=m.profileId),
            phase, steps.map { waitNote(it) ?: it.detail }.filter { it.isNotBlank() }.takeLast(4), tokens)
    }
    val tasks = room.steps.map { s ->
        val task = when (s.phase) {
            RoundRole.Plan -> "需求与约束"
            RoundRole.Draft -> "分工方案"
            RoundRole.Critique -> "交叉审阅"
            RoundRole.Synthesis -> "汇总结论"
            RoundRole.Statement -> "补充视角"
            RoundRole.Directed -> "回应点名"
        }
        val stage = when (s.status) {
            RoomStepStatus.Waiting -> SquadStage.TODO
            RoomStepStatus.Running -> SquadStage.ACTIVE
            RoomStepStatus.Responded -> SquadStage.REVIEW
            RoomStepStatus.Blocked, RoomStepStatus.Cancelled -> SquadStage.BLOCK
        }
        SquadTask(s.id, task, s.member, stage, dependencies = s.after, note = waitNote(s) ?: s.detail)
    }
    val roles = room.members.associate { it.seat.id to it.seat.role }
    val posts = room.lines.sortedBy { it.at }.map { it.toSquadPost(roles[it.member], live = false) }
    return UiRoom(room.id,room.title,members, when(room.mode) {
        RoomMode.Managed -> SquadMode.MANAGED
        RoomMode.Brainstorm -> SquadMode.DISCUSS
        RoomMode.Mention -> SquadMode.MENTION
    },room.paused,posts,tasks,room.rounds,
        busy=room.steps.any { it.status in setOf(RoomStepStatus.Running,RoomStepStatus.Waiting) }).withLivePosts(live)
}

private fun RoomLine.toSquadPost(role: String?, live: Boolean) = SquadPost(id,
    if (member != null) SquadAuthor.MEMBER else if (note) SquadAuthor.SYSTEM else SquadAuthor.USER,
    body, member, timestamp = at, roleLabel = role, modelLabel = model, effortLabel = effort,
    streaming = live, interrupted = interrupted, files = files, cardSession = cardSession, cardCalls = cardCalls)

private fun UiRoom.withLivePosts(lines: List<RoomLine>): UiRoom {
    if (lines.isEmpty()) return this
    // At most two live turns. During durable finalization a live id can briefly coincide
    // with the receipt. Keep the final post, never show both or revive a streaming badge.
    val extra = lines.filterNot { line -> posts.any { it.id == line.id } }
        .map { l -> l.toSquadPost(members.firstOrNull { it.spec.id == l.member }?.spec?.role, live = true) }
    if (extra.isEmpty()) return this
    return copy(posts = (posts + extra).sortedBy { it.timestamp })
}

/** The combine collector owns this cache. A token changes a public post, not every seat,
 * task, archived post and other room. New model choices invalidate projections immediately. */
internal class SquadRoomProjection {
    private class Entry(val source: SquadRoom, val static: UiRoom) {
        var live: List<RoomLine>? = null
        var projected: UiRoom = static
    }
    private val byId = mutableMapOf<String, Entry>()
    private var modelRevision: Any? = null

    fun rooms(rooms: List<SquadRoom>, live: Map<String, List<RoomLine>>, revision: Any,
              modelId: (ModelRef) -> String?): List<UiRoom> {
        if (modelRevision !== revision) { byId.clear(); modelRevision = revision }
        byId.keys.retainAll(rooms.mapTo(hashSetOf()) { it.id })
        return rooms.map { room ->
            val existing = byId[room.id]
            val entry = if (existing != null && existing.source === room) existing else
                Entry(room, presentSquadRoom(room, emptyList(), modelId)).also { byId[room.id] = it }
            val lines = live[room.id].orEmpty()
            if (entry.live !== lines) {
                entry.projected = entry.static.withLivePosts(lines)
                entry.live = lines
            }
            entry.projected
        }
    }
}
