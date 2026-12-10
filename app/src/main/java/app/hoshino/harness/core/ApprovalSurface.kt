package app.hoshino.harness.core

import android.app.KeyguardManager
import android.app.PendingIntent
import android.content.Context
import android.os.PowerManager
import android.os.SystemClock
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONObject
import java.util.UUID

/** The launcher/notification host gets only opaque, immutable capabilities. No session or task text. */
data class ApprovalSurfaceActions(
    val label: String,
    val review: PendingIntent,
    val allowOnce: PendingIntent?,
    val deny: PendingIntent,
)

internal enum class SurfacePolicy(val label: String) {
    PhoneStatus("检查手机连接状态"), ReviewOnly("待确认操作");
    companion object {
        // Exactly the no-argument diagnostic from android-phone. Do not trust a title, "lowRisk" hint,
        // tool-name prefix, free-form command, MCP tool or a generic "read" classification.
        fun from(body: JSONObject): SurfacePolicy {
            val allowed = setOf("kind","sessionId","tool","arguments","command")
            return if (body.opt("kind") == "tool" && body.opt("tool") == "phone_status" &&
                body.optString("sessionId").isNotBlank() && body.opt("command") == "" &&
                body.optJSONObject("arguments")?.length() == 0 && body.keys().asSequence().all { it in allowed }
            ) PhoneStatus else ReviewOnly
        }
    }
}

internal fun unlockedForApproval(context: Context): Boolean = runCatching {
    val gate = context.getSystemService(KeyguardManager::class.java) ?: return false
    val power = context.getSystemService(PowerManager::class.java) ?: return false
    power.isInteractive && !gate.isDeviceLocked && !gate.isKeyguardLocked
}.getOrDefault(false)

/** One random, process-local capability reaches one actual kernel callback, not a later request or a session-wide grant. */
internal class ApprovalSurfaceLedger(private val now: () -> Long = SystemClock::elapsedRealtime) {
    companion object { const val LIFETIME_MS = 290_000L }
    internal class Entry(
        val token: String, val session: String, val id: String, val policy: SurfacePolicy,
        val expires: Long, val decision: CompletableDeferred<ApprovalDecision>, val card: ChatItem.Approval, val turn: Long?,
    )
    private val entries = LinkedHashMap<String, Entry>()
    private val changed = MutableStateFlow(0L)
    val changes = changed.asStateFlow()
    @Synchronized fun register(
        session: String, card: ChatItem.Approval, policy: SurfacePolicy, decision: CompletableDeferred<ApprovalDecision>, turn: Long? = null,
    ): Entry {
        require(session.isNotBlank() && card.id.isNotBlank() && card.decision == null)
        val e = Entry(UUID.randomUUID().toString(),session,card.id,policy,now()+LIFETIME_MS,decision,card,turn)
        entries[e.token] = e
        changed.update { it + 1 }
        decision.invokeOnCompletion { synchronized(this) {
            if (entries.remove(e.token) != null) changed.update { it + 1 }
        } }
        return e
    }
    private fun live(e: Entry?) = e != null && e.decision.isActive && now() < e.expires
    @Synchronized fun lookup(token: String): Entry? = entries[token]?.takeIf { live(it) }
    @Synchronized fun recent(): List<Entry> = entries.values.filter { live(it) }.asReversed()
    /** Resolve the *same* Deferred that the UI/kernel is awaiting; complete() arbitrates duplicate taps and races. */
    @Synchronized fun act(token: String, allow: Boolean, isUnlocked: () -> Boolean): Boolean {
        val e = lookup(token) ?: return false
        if (!isUnlocked() || (allow && e.policy != SurfacePolicy.PhoneStatus)) return false
        return e.decision.complete(if (allow) ApprovalDecision.AllowOnce else ApprovalDecision.Deny)
    }
    /** Only the non-exported foreground review's fresh OS-auth callback uses this. Nothing in an Intent asserts authentication. */
    @Synchronized fun verifiedOnce(entry: Entry, isUnlocked: () -> Boolean): Boolean =
        lookup(entry.token) === entry && isUnlocked() && entry.decision.complete(ApprovalDecision.AllowOnce)
    /** A live end only revokes that dsh turn; an explicit user stop revokes the session's outstanding requests. */
    @Synchronized fun revokeSession(session: String, turn: Long? = null) {
        for (entry in entries.values.filter { it.session == session && (turn == null || it.turn == turn) }) {
            entry.decision.complete(ApprovalDecision.Deny)
        }
    }
    /** Always retire the capability on timeout, cancellation, shutdown or a failed bridge callback. */
    @Synchronized fun retire(e: Entry) {
        if (entries.remove(e.token) === e) {
            changed.update { it + 1 }
            e.decision.complete(ApprovalDecision.Deny)
        }
    }
}
