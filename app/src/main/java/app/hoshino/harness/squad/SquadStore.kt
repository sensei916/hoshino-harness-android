package app.hoshino.harness.squad

import android.util.AtomicFile
import app.hoshino.harness.core.ModelRef
import app.hoshino.harness.core.ReasoningEffort
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

internal data class RoomMember(
    val seat: Seat,
    val model: ModelRef,
    val effort: ReasoningEffort,
    val session: String? = null,
    val brief: String = "",
    val reasoningChoice: String? = null, // absent in 278; empty is a saved automatic policy
    val avatar: String = "", val profileId:String?=null,
)

internal enum class RoomStepStatus { Waiting, Running, Responded, Blocked, Cancelled }

internal data class RoomStep(
    val id: String,
    val member: String,
    val phase: RoundRole,
    val after: List<String> = emptyList(),
    val status: RoomStepStatus = RoomStepStatus.Waiting,
    val detail: String = "",
)

internal data class RoomLine(
    val id: String,
    val member: String?,
    val body: String,
    val at: Long,
    val model: String? = null,
    val effort: String? = null,
    val sample: Int? = null,
    val note: Boolean = false,
    val interrupted: Boolean = false,
    val files: List<SquadFileInfo> = emptyList(), val cardSession:String?=null,val cardCalls:List<String> = emptyList(),
)

internal data class SquadRoom(
    val id: String,
    val title: String,
    val members: List<RoomMember>,
    val mode: RoomMode,
    val lines: List<RoomLine> = emptyList(),
    val steps: List<RoomStep> = emptyList(),
    val paused: Boolean = false,
    val rounds: Int = 2,
)

internal class SquadStore(target: File) {
    // Android AtomicFile does not provide reader/writer locking across instances.
    private companion object { val diskLock = Any() }
    private val file = AtomicFile(target)
    private var tombstones = emptyMap<String,Set<String>>()
    fun retired() = tombstones.toMap()
    fun read(): List<SquadRoom> = synchronized(diskLock) { readLocked() }
    private fun readLocked(): List<SquadRoom> {
        if (!file.baseFile.exists() && !File(file.baseFile.path + ".bak").exists()) return emptyList()
        val bytes = file.readFully()
        check(bytes.size <= 6 * 1024 * 1024) { "群聊记录超出本机读取上限" }
        val json=String(bytes, Charsets.UTF_8).trimStart()
        val rooms=if(json.startsWith("[")) {
            tombstones=emptyMap()
            JSONArray(json) // 271–276 legacy format
        } else {
            val snapshot=JSONObject(json)
            val retired=snapshot.getJSONObject("removed")
            tombstones=retired.keys().asSequence().associateWith { k ->
                val values=retired.getJSONArray(k)
                (0 until values.length()).mapTo(hashSetOf()){values.getString(it)}
            }
            snapshot.getJSONArray("rooms")
        }
        return rooms.objects(12).map { room ->
            val members = room.getJSONArray("members").objects(SquadPlan.MaxMembers).map {
                RoomMember(Seat(it.getString("id"), it.getString("name"), it.getString("role")),
                    ModelRef(it.getString("provider"), it.getString("model")),
                    ReasoningEffort.parse(it.getString("effort")) ?: error("群聊成员推理档位无法识别"),
                    it.optional("session"), it.optString("brief"),
                    reasoningChoice = it.optional("reasoningChoice"),
                    profileId=it.optional("profileId")?.take(96), avatar = it.optString("avatar").takeIf(app.hoshino.harness.ui.squad.SquadAvatars::valid).orEmpty())
            }
            val lines = room.getJSONArray("lines").objects(60).map {
                RoomLine(it.getString("id"), it.optional("member"), it.getString("body"), it.getLong("time"),
                    it.optional("model"), it.optional("effort"), it.optInt("sample", -1).takeIf { n -> n >= 0 },
                    it.optBoolean("note"), it.optBoolean("interrupted"),
                    it.optJSONArray("files")?.objects(SQUAD_MAX_FILES)?.map { f ->
                        SquadFileInfo(f.getString("id"), f.getString("name").take(140), f.optLong("bytes",-1L).let{n->if(f.optBoolean("reference"))n.coerceAtLeast(-1L) else n.coerceIn(0L,SQUAD_MAX_FILE_BYTES.toLong())},
                            f.optBoolean("readable"),f.optString("kind").take(24),f.optBoolean("partial"),f.optBoolean("reference"))
                    }.orEmpty(),cardSession=it.optional("cardSession"),cardCalls=it.optJSONArray("cardCalls")?.let { ids->(0 until minOf(ids.length(),8)).mapNotNull { i->ids.optString(i).takeIf { key->key.length in 1..256 } } }.orEmpty())
            }
            val steps = room.getJSONArray("steps").objects(SquadPlan.MaxRounds).map {
                val after = it.getJSONArray("after")
                val was = RoomStepStatus.valueOf(it.getString("status"))
                RoomStep(it.getString("id"), it.getString("member"), RoundRole.valueOf(it.getString("phase")),
                    List(after.length()) { index -> after.getString(index) },
                    if (was == RoomStepStatus.Running || was == RoomStepStatus.Waiting) RoomStepStatus.Cancelled else was,
                    if (was == RoomStepStatus.Running) "工作室已重开；不会自行重跑" else it.getString("detail"))
            }
            SquadRoom(room.getString("id"), room.getString("title"), members, RoomMode.valueOf(room.getString("mode")),
                lines, steps, room.optBoolean("paused"), room.optInt("rounds", 2).coerceIn(1,2))
        }
    }

    fun write(rooms: List<SquadRoom>) = snapshot(rooms,tombstones)
    fun remove(remaining: List<SquadRoom>,id:String,sessions:Set<String>) {
        check(remaining.none{it.id==id})
        snapshot(remaining,tombstones+(id to sessions.toSet()))
    }
    fun acknowledgeRemoval(remaining:List<SquadRoom>,id:String) = snapshot(remaining,tombstones-id)

    private fun snapshot(rooms: List<SquadRoom>, retired:Map<String,Set<String>>) = synchronized(diskLock) {
        require(rooms.size <= 12)
        val data = JSONArray()
        rooms.forEach { room ->
            val members = JSONArray()
            room.members.forEach { a -> members.put(JSONObject()
                .put("id", a.seat.id).put("name", a.seat.name).put("role", a.seat.role)
                .put("provider", a.model.providerId).put("model", a.model.modelId).put("effort", a.effort.key)
                .apply { a.reasoningChoice?.let { put("reasoningChoice", it) } }
                .apply{a.profileId?.let{put("profileId",it)}}.put("session", a.session ?: JSONObject.NULL).put("brief", a.brief).put("avatar",a.avatar)) }
            val lines = JSONArray()
            room.lines.takeLast(60).forEach { a -> lines.put(JSONObject()
                .put("id", a.id).put("member", a.member ?: JSONObject.NULL).put("body", a.body)
                .put("time", a.at).put("model", a.model ?: JSONObject.NULL).put("effort", a.effort ?: JSONObject.NULL)
                .put("sample", a.sample ?: JSONObject.NULL).put("note", a.note).put("interrupted", a.interrupted)
                .apply{if(a.cardSession!=null && a.cardCalls.isNotEmpty()){put("cardSession",a.cardSession);put("cardCalls",JSONArray(a.cardCalls))}}
                .put("files", JSONArray(a.files.map { JSONObject().put("id", it.id).put("name", it.name).put("bytes", it.bytes).put("readable", it.readable).put("kind",it.kind).put("partial",it.partial).put("reference",it.reference) }))) }
            val steps = JSONArray()
            room.steps.forEach { a -> steps.put(JSONObject().put("id", a.id).put("member", a.member)
                .put("phase", a.phase.name).put("after", JSONArray(a.after)).put("status", a.status.name)
                .put("detail", a.detail)) }
            data.put(JSONObject().put("id", room.id).put("title", room.title).put("members", members)
                .put("mode", room.mode.name).put("lines", lines).put("steps", steps).put("paused", room.paused).put("rounds",room.rounds))
        }
        val json = if(retired.isEmpty()) data.toString() else {
            val queue=JSONObject()
            retired.forEach { (id,ids) -> queue.put(id,JSONArray(ids.toList())) }
            JSONObject().put("rooms",data).put("removed",queue).toString()
        }
        val bytes = json.toByteArray(Charsets.UTF_8)
        check(bytes.size <= 6 * 1024 * 1024)
        val stream = file.startWrite()
        try { stream.write(bytes); file.finishWrite(stream); tombstones=retired }
        catch (e: Exception) { file.failWrite(stream); throw e }
    }

    private fun JSONArray.objects(limit: Int): List<JSONObject> {
        check(length() <= limit)
        return List(length()) { getJSONObject(it) }
    }
    private fun JSONObject.optional(key: String) = if (isNull(key)) null else getString(key)
}
