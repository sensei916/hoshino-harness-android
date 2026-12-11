package app.hoshino.harness.core

import app.hoshino.harness.ui.chat.ApprovalReviewActivity
import android.app.Application
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import android.os.Looper
import android.os.PowerManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Android notification/PI/manifest receiver and live kernel-decision fixture, not physical biometric or OEM UI. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class ApprovalSurfaceTest {
    private val ctx get()=RuntimeEnvironment.getApplication()
    private val entries = mutableListOf<ApprovalSurfaceLedger.Entry>()
    private val kg get()=shadowOf(ctx.getSystemService(KeyguardManager::class.java))
    private val power get()=shadowOf(ctx.getSystemService(PowerManager::class.java))
    private suspend fun CompletableDeferred<ApprovalDecision>.verdict() = withTimeout(2_000L) { await() }
    private fun card(id: String)=ChatItem.Approval(id,"title-private","path-private","command-private",null)
    private fun make(tool: String, session: String="session-private"): ApprovalSurfaceLedger.Entry {
        val id=java.util.UUID.randomUUID().toString()
        val body=JSONObject().put("kind","tool").put("sessionId",session).put("tool",tool)
            .put("arguments",JSONObject()).put("command","")
        return M2Notifications.ledger.register(session,card(id),SurfacePolicy.from(body),CompletableDeferred()).also {
            entries.add(it); M2Notifications.postApproval(ctx,it)
        }
    }
    private fun notification(e: ApprovalSurfaceLedger.Entry): Notification =
        shadowOf(ctx.getSystemService(NotificationManager::class.java)).getNotification("approval:"+e.id,1)
    private fun tap(action: android.app.PendingIntent) {
        action.send()
        shadowOf(Looper.getMainLooper()).idle()
    }
    @Before fun resetSecurity() { kg.setKeyguardLocked(false);kg.setIsDeviceLocked(false);power.setIsInteractive(true) }
    @After fun clean() { entries.forEach{M2Notifications.dismissApproval(ctx,it)} }

    @Test fun actualNotificationAndManifestReceiverResolveOnlyTheExactWaitingRequest() = runBlocking {
        val first=make("phone_status")
        val other=make("phone_status","other-private")
        val n=notification(first)
        assertEquals(listOf("允许一次","拒绝"),n.actions.map{it.title.toString()})
        assertTrue(n.actions.all{it.isAuthenticationRequired && it.actionIntent.isImmutable})
        assertEquals(Notification.VISIBILITY_PRIVATE,n.visibility)
        assertTrue(n.publicVersion.actions.isNullOrEmpty())
        assertEquals("Hoshino 等待审批",n.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        assertEquals("检查手机连接状态",n.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
        assertEquals("Hoshino 有待处理请求",n.publicVersion.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        val surfaced=n.extras.toString()+n.publicVersion.extras.toString()+n.actions.map{shadowOf(it.actionIntent).savedIntent.toUri(0)}
        for (secret in listOf(first.id,first.session,"title-private","path-private","command-private"))
            assertFalse("leaked $secret",surfaced.contains(secret))
        tap(n.actions[0].actionIntent)
        assertEquals(ApprovalDecision.AllowOnce,first.decision.verdict())
        assertTrue(other.decision.isActive)
        tap(n.actions[1].actionIntent)
        assertEquals(ApprovalDecision.AllowOnce,first.decision.verdict())
        assertEquals(1,M2Notifications.pendingApprovalActions(ctx).size)
        tap(M2Notifications.pendingApprovalActions(ctx).single().deny)
        assertEquals(ApprovalDecision.Deny,other.decision.verdict())
    }

    @Test fun denyOrAllowOnLockedDarkOrInactiveDisplayNeverResolves() = runBlocking {
        val e=make("phone_status")
        val a=M2Notifications.pendingApprovalActions(ctx).single()
        val once=requireNotNull(a.allowOnce)
        kg.setKeyguardLocked(true)
        tap(once);tap(a.deny)
        assertTrue(e.decision.isActive)
        kg.setKeyguardLocked(false);kg.setIsDeviceLocked(true)
        tap(once);tap(a.deny)
        assertTrue(e.decision.isActive)
        kg.setIsDeviceLocked(false);power.setIsInteractive(false)
        tap(once);tap(a.deny)
        assertTrue(e.decision.isActive)
        power.setIsInteractive(true);tap(a.deny)
        assertEquals(ApprovalDecision.Deny,e.decision.verdict())
    }

    @Test fun sensitiveRequestsAndForgedOrOldBroadcastsCannotApproveAnything() {
        val e=make("system_shell")
        val n=notification(e)
        val a=M2Notifications.pendingApprovalActions(ctx).single()
        assertNull(a.allowOnce)
        assertEquals("验证并查看",n.actions[0].title)
        assertTrue(shadowOf(n.actions[0].actionIntent).isActivityIntent)
        val base=shadowOf(a.deny).savedIntent
        val forged=Intent(base).setData(base.data!!.buildUpon().path("/${e.token}/once").build())
        M2ActionReceiver().onReceive(ctx,forged)
        M2ActionReceiver().onReceive(ctx,Intent("approval.${e.id}.AllowSession").putExtra("id",e.id)
            .putExtra("decision","AllowSession").putExtra("session",e.session))
        assertTrue(e.decision.isActive)
        assertTrue(M2Notifications.pendingApprovalActions(ctx).single().allowOnce == null)
        kg.setKeyguardLocked(true)
        val act=Robolectric.buildActivity(ApprovalReviewActivity::class.java,shadowOf(a.review).savedIntent).create().get()
        assertTrue(act.isFinishing)
        assertTrue(e.decision.isActive)
    }

    @Test fun serverFieldsAreNotTrustedRiskHints() {
        val base=JSONObject("""{"kind":"tool","tool":"phone_status","sessionId":"s","command":"","arguments":{}}""")
        assertEquals(SurfacePolicy.PhoneStatus,SurfacePolicy.from(base))
        for (key in listOf("command","path","before","risk","title","after","tool","kind","arguments","sessionId")) {
            val p=JSONObject(base.toString())
            if(key=="sessionId")p.put(key,"") else p.put(key,if(key=="arguments") JSONObject().put("once",true) else "untrusted")
            assertEquals(key,SurfacePolicy.ReviewOnly,SurfacePolicy.from(p))
        }
    }

    @Test fun expiredRestartedOrOtherRequestCannotConsumeCapabilityAndUIRaceCannotOverwrite() = runBlocking {
        var now=10L
        val ledger=ApprovalSurfaceLedger { now }
        val first=ledger.register("a",card("same"),SurfacePolicy.PhoneStatus,CompletableDeferred())
        val other=ledger.register("b",card("same"),SurfacePolicy.PhoneStatus,CompletableDeferred())
        val restarted=ApprovalSurfaceLedger { now }
        assertFalse(restarted.act(first.token,true){true})
        // Same textual request id across two sessions does not alias their capabilities.
        assertTrue(ledger.act(other.token,false){true})
        assertEquals(ApprovalDecision.Deny,other.decision.verdict())
        assertTrue(first.decision.isActive)
        now+=ApprovalSurfaceLedger.LIFETIME_MS
        assertNull(ledger.lookup(first.token));assertFalse(ledger.act(first.token,true){true})
        assertFalse(ledger.verifiedOnce(first){true})
        ledger.retire(first)
        assertEquals(ApprovalDecision.Deny,first.decision.verdict())
        val ui=ledger.register("a",card("next"),SurfacePolicy.ReviewOnly,CompletableDeferred())
        ui.decision.complete(ApprovalDecision.Deny)
        assertFalse(ledger.verifiedOnce(ui){true});assertTrue(ledger.recent().isEmpty())
    }

    @Test fun liveTurnEndCannotRetireAnotherTurnOrSessionAndExplicitStopInvalidatesUnknownTurn() = runBlocking {
        val ledger=ApprovalSurfaceLedger{10L}
        fun pending(session: String,turn: Long?)=ledger.register(session,card(java.util.UUID.randomUUID().toString()),SurfacePolicy.PhoneStatus,CompletableDeferred(),turn)
        val old=pending("a",1);val next=pending("a",2);val unknown=pending("a",null);val other=pending("b",1)
        ledger.revokeSession("a",1)
        assertEquals(ApprovalDecision.Deny,old.decision.verdict());assertNull(ledger.lookup(old.token))
        assertTrue(next.decision.isActive);assertTrue(unknown.decision.isActive);assertTrue(other.decision.isActive)
        ledger.revokeSession("a")
        assertFalse(ledger.act(next.token,true){true});assertFalse(ledger.act(unknown.token,true){true})
        assertTrue(other.decision.isActive)
    }
    @Test fun authenticatedInAppPathRechecksLockAndCannotGrantAnotherOrAnAlreadyDecidedCard() = runBlocking {
        val e=make("clipboard_read")
        val another=make("clipboard_read","other")
        assertFalse(M2Notifications.ledger.verifiedOnce(e){false})
        assertTrue(e.decision.isActive)
        assertTrue(M2Notifications.ledger.verifiedOnce(e){true})
        assertEquals(ApprovalDecision.AllowOnce,e.decision.verdict())
        assertFalse(M2Notifications.ledger.verifiedOnce(e){true})
        assertTrue(another.decision.isActive)
    }
}
