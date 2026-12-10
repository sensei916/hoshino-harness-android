package app.hoshino.harness.core

import android.app.Application
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.os.Bundle
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import app.hoshino.harness.MainActivity
import app.hoshino.harness.R
import app.hoshino.harness.preview.PreviewApplication
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = PreviewApplication::class, sdk = [36], qualifiers = "en-w411dp-h914dp-port")
class M2WidgetTest {
    private val app get() = ApplicationProvider.getApplicationContext<Application>()
    private val manager get() = AppWidgetManager.getInstance(app)
    private val launcher get() = shadowOf(manager)
    private val seededRows = MutableStateFlow(listOf(row(true), row(true, archived = true), row(false)))
    private val connection = MutableStateFlow(ConnectionState.Connected)
    private val entries = mutableListOf<ApprovalSurfaceLedger.Entry>()

    @Before fun setUp() {
        val base = Hoshino.client
        Hoshino.client = object : HarnessClient by base {
            override val sessions = seededRows
            override val connection = this@M2WidgetTest.connection
        }
    }

    @After fun cleanUp() {
        M2Widget().onDisabled(app)
        entries.forEach { M2Notifications.ledger.retire(it) }
    }

    private fun row(running: Boolean, archived: Boolean = false) = SessionInfo("id-never-on-launcher",
        "private medical appointment", "private-folder", "private-preset", PermissionTier.ReadOnly, 1, 2,
        running = running, archived = archived)

    private fun request(name: String, policy: SurfacePolicy = SurfacePolicy.ReviewOnly): ApprovalSurfaceLedger.Entry =
        M2Notifications.ledger.register("private-account-$name",
            ChatItem.Approval("secret-operation-$name", "sensitive-title", "sensitive-details",
                "sensitive-command", null), policy, CompletableDeferred()).also(entries::add)

    private fun texts(view: View): List<String> = buildList {
        if (view.visibility != View.VISIBLE) return@buildList
        if (view is TextView) add(view.text.toString())
        view.contentDescription?.let { add(it.toString()) }
        if (view is ViewGroup) for (i in 0 until view.childCount) addAll(texts(view.getChildAt(i)))
    }

    private fun hosted() = launcher.createWidget(M2Widget::class.java, R.layout.m2_widget)
    private fun primary(view: View) = view.findViewById<TextView>(R.id.m2_widget_new)
    private fun deny(view: View) = view.findViewById<View>(R.id.m2_widget_deny)
    private fun status(view: View) = view.findViewById<TextView>(R.id.m2_widget_status).text.toString()
    private fun pump() { shadowOf(Looper.getMainLooper()).idle() }

    private fun await(message: String, condition: () -> Boolean) {
        val end = System.nanoTime() + 4_000_000_000L
        do { pump(); if (condition()) return; Thread.sleep(12) } while (System.nanoTime() < end)
        fail(message)
    }

    @Test fun actualLauncherEntryUpdatesRunningCountAndPreservesNewTask() {
        val id = hosted()
        val initial = launcher.getViewFor(id)
        assertEquals("Running: 1", status(initial))
        assertEquals("New task", primary(initial).text.toString())
        assertEquals(View.GONE, deny(initial).visibility)
        assertFalse(texts(initial).joinToString().contains("private"))
        primary(initial).performClick(); pump()
        val open = shadowOf(app).nextStartedActivity
        assertEquals(MainActivity::class.java.name, open.component!!.className)
        assertTrue(open.getBooleanExtra("hoshino.new", false))
        assertNull(open.data)
        seededRows.value = listOf(row(true), row(true))
        await("pinned widget didn't pick up a running-count change") { status(launcher.getViewFor(id)) == "Running: 2" }
        connection.value = ConnectionState.Disconnected
        await("a stale running count remained after disconnect") { status(launcher.getViewFor(id)) == "Kernel offline" }
    }

    @Test fun actualWidgetOffersOnlyExactReviewEvenWhenBrokerWouldPermitOneTapAllow() {
        val req = request("title-not-on-home", SurfacePolicy.PhoneStatus)
        val capabilities = M2Notifications.pendingApprovalActions(app).single()
        assertNotNull(capabilities.allowOnce) // also proves this test exercises the riskier variant
        assertTrue(shadowOf(capabilities.review).isImmutable)
        val id = hosted()
        val view = launcher.getViewFor(id)
        assertEquals("Pending: 1 · Running: 1", status(view))
        assertEquals("Review", primary(view).text.toString())
        assertEquals(View.VISIBLE, deny(view).visibility)
        val rendered = texts(view).joinToString()
        for (privateText in listOf(req.session, req.id, req.token, "medical", req.card.title, req.card.detail, req.card.command, capabilities.label, "Allow"))
            assertFalse("leaked $privateText", rendered.contains(privateText))
        primary(view).performClick(); pump()
        val launched = shadowOf(app).nextStartedActivity
        val expected = shadowOf(capabilities.review).savedIntent
        assertTrue(expected.filterEquals(launched))
        assertNull(launched.extras?.getString("session"))
        assertNull(launched.extras?.getString("id"))
        assertEquals(req.token, launched.data?.pathSegments?.first())
        assertTrue("displaying/clicking the widget approved an operation", req.decision.isActive)
    }

    @Test fun multipleRequestsHaveNoBulkActionAndRerenderCannotReusePreviousDeny() {
        val a = request("first")
        val id = hosted()
        assertEquals(View.VISIBLE, deny(launcher.getViewFor(id)).visibility)
        val b = request("second")
        await("approval-change flow failed to repaint existing widget") {
            status(launcher.getViewFor(id)) == "Pending: 2 · Running: 1"
        }
        val many = launcher.getViewFor(id)
        assertEquals(View.GONE, deny(many).visibility)
        assertEquals("Review first", primary(many).text.toString())
        deny(many).performClick(); pump()
        assertTrue(a.decision.isActive && b.decision.isActive)
        primary(many).performClick(); pump()
        val shown = shadowOf(app).nextStartedActivity
        val firstReview = shadowOf(M2Notifications.pendingApprovalActions(app).first().review).savedIntent
        assertTrue(shown.filterEquals(firstReview))
        assertTrue(a.decision.isActive && b.decision.isActive)
        M2Notifications.ledger.retire(a)
        await("second request didn't become separately actionable") {
            deny(launcher.getViewFor(id)).visibility == View.VISIBLE
        }
        M2Notifications.ledger.retire(b)
        await("widget still showed a decision after all requests ended") {
            primary(launcher.getViewFor(id)).text == "New task"
        }
        assertEquals(View.GONE, deny(launcher.getViewFor(id)).visibility)
    }

    @Test fun nonHomeHostReceivesNoCountsOrDecisionsAndDoesNotCreateTaskOnOpen() {
        request("lock-screen")
        val id = hosted()
        val opts = Bundle().apply {
            putInt(AppWidgetManager.OPTION_APPWIDGET_HOST_CATEGORY, AppWidgetProviderInfo.WIDGET_CATEGORY_KEYGUARD)
        }
        manager.updateAppWidgetOptions(id, opts)
        M2Widget().onAppWidgetOptionsChanged(app, manager, id, opts)
        val v = launcher.getViewFor(id)
        assertEquals("Open app to view status", status(v))
        assertEquals("Open app", primary(v).text)
        assertEquals(View.GONE, deny(v).visibility)
        primary(v).performClick(); pump()
        val intent = shadowOf(app).nextStartedActivity
        assertEquals(MainActivity::class.java.name, intent.component!!.className)
        assertFalse(intent.hasExtra("hoshino.new"))
        assertNull(intent.data)
    }

    @Test fun compactWidgetKeepsReviewAndHidesClippedButtons() {
        val req = request("compact")
        val id = hosted()
        val narrow = Bundle().apply {
            putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 155)
            putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 80)
        }
        manager.updateAppWidgetOptions(id, narrow)
        M2Widget().onAppWidgetOptionsChanged(app, manager, id, narrow)
        val v = launcher.getViewFor(id)
        assertEquals(View.GONE, v.findViewById<View>(R.id.m2_widget_brand).visibility)
        assertEquals(View.GONE, deny(v).visibility)
        assertEquals("Review", primary(v).text)
        assertTrue(req.decision.isActive)
    }

    @Test fun blockedBrokerRendersUnknownRatherThanAFalseAllClear() {
        val parent = FrameLayout(app)
        val safe = M2Widget.views(app, 47, Bundle(), WidgetSnapshot(ConnectionState.Connected, 0, null))
            .apply(app, parent)
        assertEquals("Waiting for status", status(safe))
        assertEquals("Open app", primary(safe).text)
        assertEquals(View.GONE, deny(safe).visibility)
    }
}
