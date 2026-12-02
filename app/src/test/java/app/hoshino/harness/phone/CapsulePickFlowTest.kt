package app.hoshino.harness.phone

import app.hoshino.harness.core.Attachment
import app.hoshino.harness.core.AttachmentKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import app.hoshino.harness.phone.CapsulePickFlow.Phase as P

/** m2.27 选附件挂起状态机：各种结束路径都把卡片放回来，且全程不看前台包名。 */
class CapsulePickFlowTest {
    @Test fun happyPath() {
        val f = CapsulePickFlow()
        assertFalse(f.holdsCard)
        assertTrue(f.start(0))
        assertEquals(P.Launching, f.phase); assertTrue(f.hidesCard); assertTrue(f.holdsCard)
        f.trampolineCreated(100)
        assertEquals(P.Open, f.phase)
        // 选择器开很久（澎湃 OS 相册包名不在白名单也一样）不会超时
        assertFalse(f.tick(60_000)); assertEquals(P.Open, f.phase)
        assertTrue(f.result(70_000, empty = false))
        assertEquals(P.Returning, f.phase)
        // 结果回来那一刻卡片就不再隐藏，但仍被「持有」——蹦床还在前台也不会被收掉（m2.26 消失的根因）
        assertFalse(f.hidesCard); assertTrue(f.holdsCard)
        assertEquals(CapsulePickFlow.End.Result, f.lastEnd)
        assertFalse(f.trampolineDestroyed(70_100))
        assertEquals(P.Idle, f.phase); assertFalse(f.holdsCard)
    }

    @Test fun cancelInPicker() {
        val f = CapsulePickFlow(); f.start(0); f.trampolineCreated(10)
        assertTrue(f.result(500, empty = true))
        assertEquals(CapsulePickFlow.End.Cancelled, f.lastEnd)
        assertFalse(f.hidesCard)
    }

    @Test fun trampolineBlockedTimesOut() {
        val f = CapsulePickFlow(); f.start(0)
        assertFalse(f.tick(CapsulePickFlow.LAUNCH_TIMEOUT_MS - 1))
        assertEquals(CapsulePickFlow.LAUNCH_TIMEOUT_MS, f.nextCheckAt())
        assertTrue(f.tick(CapsulePickFlow.LAUNCH_TIMEOUT_MS))
        assertEquals(P.Idle, f.phase)
        assertEquals(CapsulePickFlow.End.LaunchTimeout, f.lastEnd)
    }

    @Test fun trampolineUpNeverTimesOutOnLaunch() {
        val f = CapsulePickFlow(); f.start(0); f.trampolineCreated(3_900)
        assertFalse(f.tick(10_000)); assertEquals(P.Open, f.phase)
    }

    @Test fun trampolineKilledWithoutResult() {
        val f = CapsulePickFlow(); f.start(0); f.trampolineCreated(10)
        assertTrue(f.trampolineDestroyed(2_000)) // 需要补空结果
        assertEquals(P.Idle, f.phase)
        assertEquals(CapsulePickFlow.End.TrampolineGone, f.lastEnd)
        // 进程被杀重建后蹦床交回了真结果：仍然收下
        assertTrue(f.result(5_000, empty = false))
        assertEquals(P.Returning, f.phase)
    }

    @Test fun lateEmptyAfterEndIgnored() {
        val f = CapsulePickFlow(); f.start(0)
        assertTrue(f.tick(CapsulePickFlow.LAUNCH_TIMEOUT_MS))
        assertFalse(f.result(5_000, empty = true))
    }

    @Test fun duplicateResultIgnored() {
        val f = CapsulePickFlow(); f.start(0); f.trampolineCreated(1)
        assertTrue(f.result(10, empty = false))
        assertFalse(f.result(11, empty = false))
    }

    @Test fun ceilingAndUserCancel() {
        val f = CapsulePickFlow(); f.start(0); f.trampolineCreated(1)
        assertTrue(f.tick(1 + CapsulePickFlow.OPEN_CEILING_MS))
        assertEquals(CapsulePickFlow.End.Ceiling, f.lastEnd)
        // 蹦床还活着：留一个宽限期再回 Idle
        assertEquals(P.Returning, f.phase)
        f.tick(1 + CapsulePickFlow.OPEN_CEILING_MS + CapsulePickFlow.RETURN_GRACE_MS)
        assertEquals(P.Idle, f.phase)

        val g = CapsulePickFlow(); g.start(0)
        g.userCancel(5)
        assertEquals(CapsulePickFlow.End.User, g.lastEnd); assertFalse(g.hidesCard)
    }

    @Test fun returningGraceEndsEvenIfTrampolineLingers() {
        val f = CapsulePickFlow(); f.start(0); f.trampolineCreated(1); f.result(100, empty = false)
        f.tick(100 + CapsulePickFlow.RETURN_GRACE_MS - 1); assertEquals(P.Returning, f.phase)
        f.tick(100 + CapsulePickFlow.RETURN_GRACE_MS); assertEquals(P.Idle, f.phase)
        assertNull(f.nextCheckAt())
    }

    @Test fun cannotStartTwice() {
        val f = CapsulePickFlow(); assertTrue(f.start(0)); assertFalse(f.start(1))
        f.launchFailed(); assertEquals(P.Idle, f.phase); assertTrue(f.start(2))
    }

    @Test fun inboxPersistenceRoundTrip() {
        val r = CapsuleAttachInbox.Result(listOf(
            Attachment("00000000-0000-0000-0000-000000000001", "IMG 1.jpg", AttachmentKind.Image, "12 KB"),
            Attachment("00000000-0000-0000-0000-000000000002", "报告.pdf", AttachmentKind.File, "300 KB"),
        ), null, 1234L)
        assertEquals(r, CapsuleAttachInbox.decode(CapsuleAttachInbox.encode(r)))
        val e = CapsuleAttachInbox.Result(emptyList(), "出错", 5L)
        assertEquals(e, CapsuleAttachInbox.decode(CapsuleAttachInbox.encode(e)))
    }

    @Test fun trampolineClassRecognised() {
        assertTrue(CapsuleAttachInbox.isTrampoline("app.hoshino.harness.phone.AttachPickActivity"))
        assertFalse(CapsuleAttachInbox.isTrampoline("app.hoshino.harness.MainActivity"))
        assertFalse(CapsuleAttachInbox.isTrampoline(null))
    }
}
