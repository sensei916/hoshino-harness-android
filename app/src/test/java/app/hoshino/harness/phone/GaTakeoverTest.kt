package app.hoshino.harness.phone

import app.hoshino.harness.ui.phone.phoneStatusLabel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GaTakeoverTest {
    @Test fun handoffIsDistinctFromIdleAndUserTakeover() {
        val waiting = PhoneTaskState(status = PhoneTaskState.Status.WaitingForUser)
        assertEquals("等待你操作", phoneStatusLabel(waiting, manual = false))
        assertEquals("等待你操作", phoneStatusLabel(waiting, manual = true))
        val inline = PhoneTakeover.Pending("session", "请登录", 23)
        assertTrue(inline.acceptsInput)
        assertFalse(inline.copy(movedToMain = true).acceptsInput)
    }

    @Test fun defaultActionSummaryHidesTechnicalParameters() {
        val step = PhoneStep(StepKind.type, ref = "e4", x = 382, y = 31, text = "secret example", enter = true)
        assertEquals("正在输入并确认", step.userSummary())
        assertTrue(step.describe().contains("@382,31"))
        assertFalse(step.describe().contains("secret example"))
    }

    @Test fun downscaledCanvasMapsToOriginalPixels() {
        val map = PreviewTransform(1920, 1080, 480, 480)
        assertEquals(null, map.toDisplay(240f, 100f))
        assertEquals(960 to 540, map.toDisplay(240f, 240f))
    }
    @Test fun firewallRulesDistinguishTransportAndScreenState() {
        val rule = FirewallRule("example.app", wifi = false, mobile = true, dark = true)
        assertFalse(rule.blocks(ActiveTransport.Wifi, quiet = false))
        assertTrue(rule.blocks(ActiveTransport.Mobile, quiet = false))
        assertTrue(rule.blocks(ActiveTransport.Wifi, quiet = true))
        assertTrue(rule.blocks(ActiveTransport.Unknown, quiet = false))
    }
}
