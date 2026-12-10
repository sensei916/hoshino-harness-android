package app.hoshino.harness.phone

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ApplicationProvider
import app.hoshino.harness.preview.PreviewApplication
import app.hoshino.harness.ui.theme.HoshinoTheme
import app.hoshino.harness.ui.tools.AuditContent
import app.hoshino.harness.ui.tools.TweaksScreen
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(application = PreviewApplication::class, sdk = [36], qualifiers = "w411dp-h914dp-port")
class DeviceDiagnosticsUiTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()
    @After fun revoke() { DevicePermissionStatus.selection.clear() }
    private fun waitText(text: String, partial: Boolean=false) = ui.waitUntil(12_000) {
        ui.onAllNodesWithText(text,substring=partial).fetchSemanticsNodes().isNotEmpty()
    }

    @Test fun toolboxWithoutDebugPairingReachesRealAuditAndExplicitSinglePackagePreview() {
        val ctx=ApplicationProvider.getApplicationContext<Context>()
        val pkg="app.fixture.single"
        shadowOf(ctx.packageManager).installPackage(PackageInfo().apply {
            packageName=pkg; applicationInfo=ApplicationInfo().also { it.packageName=pkg; it.enabled=true; it.flags=ApplicationInfo.FLAG_INSTALLED }
            requestedPermissions=arrayOf("android.permission.SYSTEM_ALERT_WINDOW"); requestedPermissionsFlags=intArrayOf(0)
        })
        ui.setContent { HoshinoTheme { TweaksScreen({}, { throw AssertionError("read-only tool tried to open privileged setup") }) } }
        ui.onNodeWithText("本机体检").performClick()
        ui.onNodeWithText("只读检查 · 不需要调试通道").assertExists()
        ui.onNodeWithTag("audit-target").performScrollTo()
        ui.onNode(hasSetTextAction() and hasAnyAncestor(hasTestTag("audit-target")), useUnmergedTree = true)
            .performTextReplacement(pkg)
        ui.onNodeWithText("读取该应用").performScrollTo().performClick()
        waitText("正在查看：$pkg")
        ui.onNodeWithText("不可读取 · 清单已声明").assertExists()
        assertFalse(DevicePermissionStatus.selection.matches(pkg,DevicePermissionStatus.Profile.MT))
        ui.onNodeWithText("允许 Agent 查看本项 10 分钟").performScrollTo().performClick()
        assertTrue(DevicePermissionStatus.selection.matches(pkg,DevicePermissionStatus.Profile.MT))
        ui.onNodeWithText("撤销 Agent 只读预览").performScrollTo().performClick()
        assertFalse(DevicePermissionStatus.selection.matches(pkg,DevicePermissionStatus.Profile.MT))
    }

    @Test fun settingsNeedsTapAndReturningReReadsInsteadOfTrustingGrant() {
        val responses=AtomicInteger()
        var allowed=false
        var launches=0
        val pkg="app.fixture.single"
        val reader: (String, DevicePermissionStatus.Profile)->DevicePermissionStatus.Preview = { p, profile ->
            responses.incrementAndGet()
            DevicePermissionStatus.Preview(p,profile,true,listOf(DevicePermissionStatus.Row(DevicePermissionStatus.Item.OVERLAY,
                true,if (allowed) DevicePermissionStatus.Status.ALLOWED else DevicePermissionStatus.Status.DENIED)),null)
        }
        ui.setContent { HoshinoTheme { AuditContent(pkg,{},reader,{ p,i ->
            assertEquals(pkg,p);assertEquals(DevicePermissionStatus.Item.OVERLAY,i); launches++;false
        }) } }
        waitText("未允许 · 清单已声明")
        assertEquals(0,launches)
        ui.onNodeWithText("悬浮窗").performScrollTo().performClick()
        assertEquals(1,launches)
        ui.onNodeWithText("此系统未提供可打开的可信设置页",substring=true).assertExists()
        ui.onNodeWithText("未允许 · 清单已声明").assertExists()
        val before=responses.get()
        ui.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
        allowed=true
        ui.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        waitText("已允许 · 清单已声明")
        assertTrue(responses.get()>before)
        assertEquals(1,launches)
    }
}
