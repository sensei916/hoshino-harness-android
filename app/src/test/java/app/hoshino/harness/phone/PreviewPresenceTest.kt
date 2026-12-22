package app.hoshino.harness.phone

import org.junit.Assert.*
import org.junit.Test

class PreviewPresenceTest {
    private val sessions = PreviewPresence()
    private val display = Any()
    private val pip = Any()
    private val full = Any()

    @Test fun attachmentDoesNotCountUntilTheRendererShowsAFrame() {
        assertEquals(PreviewPresence.State.NOT_VISIBLE, sessions.state(display, 1))
        sessions.mount(pip, display, 1)
        assertEquals(PreviewPresence.State.WAITING_FRAME, sessions.state(display, 1))
        assertFalse(sessions.frame(pip, true))
        assertEquals(PreviewPresence.State.READY, sessions.state(display, 1))
        assertTrue(sessions.frame(pip, false))
        assertEquals(PreviewPresence.State.WAITING_FRAME, sessions.state(display, 1))
    }

    @Test fun fullscreenSharesTheGateButCannotBorrowReadinessFromAnotherView() {
        sessions.mount(pip, display, 1)
        sessions.frame(pip, true)
        sessions.mount(full, display, 1)
        assertTrue(sessions.unmount(pip))
        assertEquals(PreviewPresence.State.WAITING_FRAME, sessions.state(display, 1))
        assertFalse(sessions.frame(pip, true)) // Late callback from the destroyed surface.
        sessions.frame(full, true)
        assertEquals(PreviewPresence.State.READY, sessions.state(display, 1))
        assertTrue(sessions.unmount(full))
        assertEquals(PreviewPresence.State.NOT_VISIBLE, sessions.state(display, 1))
    }

    @Test fun lastReadyViewRevokesAndOldGenerationNeverAuthorizesCurrentDisplay() {
        sessions.mount(pip, display, 1)
        sessions.frame(pip, true)
        assertEquals(PreviewPresence.State.NOT_VISIBLE, sessions.state(display, 2))
        assertEquals(PreviewPresence.State.NOT_VISIBLE, sessions.state(Any(), 1))
        sessions.mount(full, display, 1)
        sessions.frame(full, true)
        assertFalse(sessions.unmount(pip))
        assertEquals(PreviewPresence.State.READY, sessions.state(display, 1))
        assertTrue(sessions.unmount(full))
    }
}
