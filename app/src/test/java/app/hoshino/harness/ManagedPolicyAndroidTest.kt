package app.hoshino.harness

import android.app.Application
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import androidx.test.core.app.ApplicationProvider
import app.hoshino.harness.core.ManagedPolicyStatus
import app.hoshino.harness.core.ManagedPolicyStatus.Role
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
class ManagedPolicyAndroidTest {
    @Test fun readsProvisioningFromAndroidAndDoesNotTakeItsPermissions() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        assertEquals(Role.NotOwner, ManagedPolicyStatus.read(app).dhizuku)
        val manager = app.getSystemService(DevicePolicyManager::class.java)
        shadowOf(manager).setDeviceOwner(ComponentName("com.rosan.dhizuku", "FixtureOwner"))
        val state = ManagedPolicyStatus.read(app)
        assertEquals(Role.DeviceOwner, state.dhizuku)
        assertEquals(Role.NotOwner, state.hoshino)
    }
}
