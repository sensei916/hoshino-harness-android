package app.hoshino.harness

import app.hoshino.harness.core.ManagedPolicyStatus
import app.hoshino.harness.core.ManagedPolicyStatus.Role
import org.junit.Assert.assertEquals
import org.junit.Test

class ManagedPolicyStatusTest {
    @Test fun externallyManagedDoesNotPromoteHoshino() {
        val s=ManagedPolicyStatus.inspect("dev.hoshino.app", {it=="com.rosan.dhizuku"}, {false})
        assertEquals(Role.NotOwner,s.hoshino)
        assertEquals(Role.DeviceOwner,s.dhizuku)
    }

    @Test fun profileOwnershipAndUnavailableEvidenceAreDifferent() {
        val s=ManagedPolicyStatus.inspect("dev.hoshino.app", {null}, {it=="dev.hoshino.app"})
        assertEquals(Role.ProfileOwner,s.hoshino)
        assertEquals(Role.Unknown,s.dhizuku)
    }

    @Test fun deviceAndProfileOwnershipDoNotAlterTheShellRoute() {
        val s=ManagedPolicyStatus.inspect("dev.hoshino.app", {true}, {true})
        assertEquals(Role.DeviceOwner,s.hoshino)
        val original=app.hoshino.harness.core.SystemAccess.route(false)
        assertEquals(app.hoshino.harness.core.SystemAccessRoute.None,original)
    }
}
