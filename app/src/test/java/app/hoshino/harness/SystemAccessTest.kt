package app.hoshino.harness

import app.hoshino.harness.core.PermissionTier
import app.hoshino.harness.core.SystemAccess
import app.hoshino.harness.core.SystemAccessRoute
import org.junit.Assert.*
import org.junit.Test

/** m2.8.1: full-access is no longer Shizuku-only; the built-in wireless-debugging helper counts as a system executor. */
class SystemAccessTest {
    @Test fun withoutExternalConsentThereIsNoFallback() {
        assertEquals(SystemAccessRoute.None, SystemAccess.route(false))
        assertFalse(SystemAccess.authorized(SystemAccess.route(false)))
        assertEquals(SystemAccessRoute.Shizuku, SystemAccess.route(true))
        assertTrue(SystemAccess.authorized(SystemAccess.route(true)))
    }

    @Test fun kernelTierIsAuthoritativeOverAStaleLocalRow() {
        // The bug: kernel had full-access (composer tier sent with the turn) while the local row still said workspace-write.
        assertTrue(SystemAccess.sessionAllowsSystemShell(PermissionTier.WorkspaceWrite, "full-access"))
        assertTrue(SystemAccess.sessionAllowsSystemShell(null, "full-access"))
        // A kernel that says anything else always refuses, even if the local row claims full-access.
        assertFalse(SystemAccess.sessionAllowsSystemShell(PermissionTier.FullAccess, "workspace-write"))
        assertFalse(SystemAccess.sessionAllowsSystemShell(PermissionTier.FullAccess, "read-only"))
        // Older kernels without a tier field: fall back to the local row.
        assertTrue(SystemAccess.sessionAllowsSystemShell(PermissionTier.FullAccess, null))
        assertTrue(SystemAccess.sessionAllowsSystemShell(PermissionTier.FullAccess, ""))
        assertFalse(SystemAccess.sessionAllowsSystemShell(PermissionTier.WorkspaceWrite, null))
        assertFalse(SystemAccess.sessionAllowsSystemShell(null, null))
    }



    @Test fun userFacingTextDoesNotRecommendRemovedComponent() {
        assertTrue(SystemAccess.REQUIREMENT.contains("Shizuku"))
        assertTrue(SystemAccess.UNAVAILABLE.contains("没有内置调试通道"))
        assertFalse(PermissionTier.FullAccess.description.contains("内置无线调试助手"))
    }
}
