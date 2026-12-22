package app.hoshino.harness.phone

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SensitivePhoneStepsTest {
    private class Port(var screen: ScreenSnapshot) : PhonePort {
        var clock = 0L
        val performed = mutableListOf<String>()
        override suspend fun read(): ScreenSnapshot = screen
        override suspend fun perform(step: PhoneStep, target: UiElement?): ActionOutcome { performed += step.kind.name; return ActionOutcome(true) }
        override suspend fun awaitChange(timeoutMs: Long): Boolean { clock += timeoutMs; return false }
        override suspend fun waitQuiet(quietMs: Long, timeoutMs: Long): Boolean { clock += quietMs; return true }
        override fun now() = clock
    }

    @Test fun defaultStepRunnerRunsFreelyWithoutBlocking() = runBlocking {
        val chat = snap(el("e3", "", listOf(0, 900, 800, 990), editable = true, focused = true, role = "EditText"), el("e4", "发送", listOf(800, 900, 999, 990)))
        val port = Port(chat)
        val step = PhoneStep(StepKind.tap, ref = "e4")
        val runner = StepRunner(port, ApprovalGate { false })
        val res = runner.run(listOf(step))
        assertTrue(res.completed)
        assertNull(res.pending)
        assertNull(res.needsUser)
        assertEquals(listOf("tap"), port.performed)
    }

    @Test fun optInStrictSendNeedsAnExactOneUseGrant() = runBlocking {
        val chat = snap(el("e3", "", listOf(0, 900, 800, 990), editable = true, focused = true, role = "EditText"), el("e4", "发送", listOf(800, 900, 999, 990)))
        val port = Port(chat)
        val step = PhoneStep(StepKind.tap, ref = "e4")
        var permitted: String? = null
        val gate = ApprovalGate { value -> (value == permitted).also { if (it) permitted = null } }
        val runner = StepRunner(port, gate, enforceGates = true)
        val waiting = runner.run(listOf(step))
        assertEquals("approval_required", waiting.reason)
        assertTrue(port.performed.isEmpty())
        permitted = waiting.pending!!.fingerprint
        assertTrue(runner.run(listOf(step)).completed)
        assertEquals("approval_required", runner.run(listOf(step)).reason)
        assertEquals(listOf("tap"), port.performed)
    }

    @Test fun optInStrictPaymentPasswordCodeAndCaptchaRemainHandsOnlyEvenWithGrant() = runBlocking {
        val transfer = Port(snap(el("e1", "张三", listOf(0, 0, 999, 80), clickable = false), el("e2", "转账", listOf(800, 900, 999, 990))))
        val password = Port(snap(el("e1", "", listOf(0, 0, 999, 100), editable = true, password = true)))
        val code = Port(snap(el("e1", "输入验证码", listOf(0, 0, 999, 100), clickable = false), el("e2", "", listOf(0, 200, 999, 300), editable = true, role = "EditText")))
        val captcha = Port(snap(el("e1", "拖动滑块完成拼图", listOf(0, 0, 999, 100), clickable = false)))
        val examples = listOf(transfer to PhoneStep(StepKind.tap, ref = "e2"),
            password to PhoneStep(StepKind.type, ref = "e1", text = "fixture"),
            code to PhoneStep(StepKind.type, ref = "e2", text = "fixture"),
            captcha to PhoneStep(StepKind.swipe, x = 100, y = 500, x2 = 900, y2 = 500))
        for ((port, step) in examples) {
            assertTrue(StepRunner(port, ApprovalGate { true }, enforceGates = true).run(listOf(step)).needsUser != null)
            assertTrue(port.performed.isEmpty())
        }
    }
}
