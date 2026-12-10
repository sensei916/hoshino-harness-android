package app.hoshino.harness.phone

import android.app.Application
import android.app.KeyguardManager
import android.content.Context
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.ProviderInfo
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.LocalDate

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
class DeviceDiagnosticsTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val pkg = "app.fixture.preview"
    private val profile = DevicePermissionStatus.Profile.MT
    private fun app() = ApplicationInfo().apply {
        packageName = pkg; enabled = true; flags = ApplicationInfo.FLAG_DEBUGGABLE or ApplicationInfo.FLAG_INSTALLED
    }
    private fun fixture() = PackageInfo().apply {
        packageName=pkg; applicationInfo=app()
        activities=arrayOf(ActivityInfo().apply { name="Public"; packageName=pkg; enabled=true; exported=true },
            ActivityInfo().apply { name="Guarded"; packageName=pkg; enabled=true; exported=true; permission="app.fixture.READ" },
            ActivityInfo().apply { name="Private"; packageName=pkg; enabled=true; exported=false })
        providers=arrayOf(ProviderInfo().apply {name="Documented"; packageName=pkg; enabled=true; exported=true; readPermission="app.fixture.READ"; writePermission="app.fixture.WRITE"; authority="app.fixture.provider"})
        requestedPermissions=arrayOf("android.permission.SYSTEM_ALERT_WINDOW")
        requestedPermissionsFlags=intArrayOf(0)
    }
    private fun unlock() {
        val guard = shadowOf(ctx.getSystemService(KeyguardManager::class.java))
        guard.setIsDeviceLocked(false); guard.setKeyguardLocked(false)
    }
    private fun args() = JSONObject().put("op","app_configure_preview").put("packageName",pkg).put("profile", profile.id).put("sessionId","s")

    @After fun revoke() { DevicePermissionStatus.selection.clear() }

    @Test fun comparesDatedReferenceWithoutTurningPatchDatesIntoAClaimOfSafety() {
        val now=LocalDate.of(2026,12,10)
        listOf(null,"", "yesterday", "2026-1-05", "2026-02-30","2027-01-01").forEach {
            assertEquals("unknown", DeviceSecurityAudit.patch(it,35,now).relation)
        }
        assertEquals("earlier", DeviceSecurityAudit.patch("2026-12-01",35,now).relation)
        val same = DeviceSecurityAudit.patch("2026-12-05",35,now)
        assertEquals("at_or_after",same.relation); assertFalse(same.json().getBoolean("network_used"))
        assertEquals("stale",DeviceSecurityAudit.patch("2026-12-05",35,now.plusMonths(2)).referenceStatus)
        assertEquals("clock_before_reference",DeviceSecurityAudit.patch("2026-11-01",35,now.minusMonths(1)).referenceStatus)
    }

    @Test fun componentReportDistinguishesExportsFromUnguardedManifestDeclarations() {
        val input=fixture()
        val m=DeviceSecurityAudit.metadata(input)!!
        assertEquals(3,m.exported);assertEquals(1,m.withoutDeclaredGuard);assertTrue(m.debuggable)
        assertFalse(m.json().toString().contains("app.fixture.READ"))
        input.applicationInfo!!.permission="app.fixture.ALL"
        assertEquals(0,DeviceSecurityAudit.metadata(input)!!.withoutDeclaredGuard)
    }

    @Test fun exactSelectionExpiresAndNeverMatchesAnotherProfileOrPackage() {
        var clock=5L
        val s=DevicePermissionStatus.Selection { clock }
        s.allow(pkg,profile)
        assertTrue(s.matches(pkg,profile)); assertFalse(s.matches(pkg,DevicePermissionStatus.Profile.DEV)); assertFalse(s.matches("app.other",profile))
        clock += 600_000L
        assertFalse(s.matches(pkg,profile)); s.allow(pkg,profile); s.clear(); assertFalse(s.matches(pkg,profile))
    }

    @Test fun nativeEntryEnforcesSelectionStrictKeysAndUnknownInsteadOfFalse() = runBlocking {
        unlock()
        val sm=shadowOf(ctx.packageManager)
        sm.installPackage(fixture())
        assertEquals("selection_required",AgentTweaks.handle(ctx,args()).getString("error"))
        DevicePermissionStatus.selection.allow(pkg,profile)
        val r=AgentTweaks.handle(ctx,args())
        assertEquals(r.toString(),true,r.getBoolean("ok")); assertFalse(r.getBoolean("changed"))
        val overlay=(0 until r.getJSONArray("rows").length()).map {r.getJSONArray("rows").getJSONObject(it)}.single {it.getString("item")=="overlay"}
        assertEquals(true,overlay.getBoolean("declared"));assertEquals("unknown",overlay.getString("state"))
        assertEquals("invalid_arguments",AgentTweaks.handle(ctx,args().put("value","allow")).getString("error"))
        assertEquals("invalid_package",AgentTweaks.handle(ctx,args().put("packageName",JSONObject.NULL)).getString("error"))
        val kg=shadowOf(ctx.getSystemService(KeyguardManager::class.java))
        kg.setIsDeviceLocked(true)
        assertEquals("selection_required",AgentTweaks.handle(ctx,args()).getString("error"))
    }

    @Test fun missingPackageIsUnavailableAndPatchToolAcceptsNoTargetOrMutation() = runBlocking {
        val snapshot=DevicePermissionStatus.read(ctx,pkg,profile)
        assertFalse(snapshot.available);assertEquals("unavailable_or_not_visible",snapshot.json().getString("target_state"))
        val request=JSONObject().put("op","device_security_audit").put("scope","patch_status").put("sessionId","s")
        assertTrue(AgentTweaks.handle(ctx,request).getBoolean("ok"))
        assertEquals("invalid_arguments",AgentTweaks.handle(ctx,request.put("packageName",pkg)).getString("error"))
    }

    @Test fun publicSettingsNeverLaunchATargetPackageAsAnActivity() {
        assertFalse(DevicePermissionStatus.openSettings(ctx,"bad package",DevicePermissionStatus.Item.OVERLAY))
        assertNull(shadowOf(ctx as Application).nextStartedActivity)
    }
}
