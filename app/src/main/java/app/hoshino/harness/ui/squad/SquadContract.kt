package app.hoshino.harness.ui.squad

import app.hoshino.harness.squad.SquadFile
import app.hoshino.harness.squad.SquadFileInfo
import kotlinx.coroutines.flow.StateFlow

/** App-local projections only. Never put provider keys, private reasoning or raw tool payloads here. */
enum class SquadMode { MANAGED, DISCUSS, MENTION }
enum class SquadPhase { IDLE, QUEUED, WORKING, CHECKING, BLOCKED, PAUSED, WAITING_FOR_OPENING }
enum class SquadStage { TODO, ACTIVE, REVIEW, PASS, BLOCK }
enum class SquadAuthor { USER, MEMBER, SYSTEM }
data class SquadModelChoice(val id: String, val label: String, val provider: String, val efforts: List<String> = emptyList())
data class SquadMemberSpec(
    val id: String, val name: String, val role: String, val modelId: String, val effort: String = "",
    val brief: String = "", val tools: List<String> = emptyList(), val avatar: String = "", val profileId:String?=null,
)
data class SquadMember(
    val spec: SquadMemberSpec, val phase: SquadPhase = SquadPhase.IDLE, val activity: List<String> = emptyList(),
    val tokens: Long? = null,
)
data class SquadEvidence(val label: String, val detail: String = "", val file: String? = null)
data class SquadPost(
    val id: String, val author: SquadAuthor, val text: String, val memberId: String? = null,
    val evidence: List<SquadEvidence> = emptyList(), val timestamp: Long = 0,
    val roleLabel: String? = null, val modelLabel: String? = null, val effortLabel: String? = null,
    val streaming: Boolean = false, val interrupted: Boolean = false, val files: List<SquadFileInfo> = emptyList(), val cardSession:String?=null,val cardCalls:List<String> = emptyList(),
)
data class SquadTask(
    val id: String, val title: String, val ownerId: String?, val stage: SquadStage,
    val paths: List<String> = emptyList(), val dependencies: List<String> = emptyList(),
    val evidence: List<SquadEvidence> = emptyList(), val note: String = "",
)
data class SquadRoom(
    val id: String, val name: String, val members: List<SquadMember>, val mode: SquadMode = SquadMode.MANAGED,
    val paused: Boolean = false, val posts: List<SquadPost> = emptyList(), val tasks: List<SquadTask> = emptyList(),
    val rounds: Int = 2, val busy: Boolean = false, val blockedReason: String? = null,
)
data class SquadState(
    val rooms: List<SquadRoom> = emptyList(), val models: List<SquadModelChoice> = emptyList(),
    val tools: List<String> = emptyList(), val busy: Boolean = false, val error: String? = null,
)
sealed interface SquadAction {
    data object Refresh : SquadAction
    data class Create(val name: String, val members: List<SquadMemberSpec>, val mode: SquadMode, val rounds: Int = 2) : SquadAction
    data class Configure(val roomId: String, val members: List<SquadMemberSpec>) : SquadAction
    data class EditMember(val roomId: String, val memberId: String, val name: String, val avatar: String, val effort: String) : SquadAction
    data class Route(val roomId: String, val mode: SquadMode, val rounds: Int) : SquadAction
    data class Send(val roomId: String, val text: String, val memberIds: List<String>, val files: List<SquadFile> = emptyList()) : SquadAction
    data class Pause(val roomId: String, val paused: Boolean) : SquadAction
    data class Rename(val roomId:String,val name:String) : SquadAction
    data class Delete(val roomId: String) : SquadAction
}
interface SquadController {
    val state: StateFlow<SquadState>
    /** Completes after an action is durably accepted (not after a model finishes).
     * Create returns the new room ID; other actions may return null. Failure must preserve drafts. */
    suspend fun perform(action: SquadAction): Result<String?>
}
