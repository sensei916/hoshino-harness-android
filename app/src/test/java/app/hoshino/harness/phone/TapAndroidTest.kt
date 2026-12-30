package app.hoshino.harness.phone

import android.app.Application
import android.graphics.Rect
import android.os.Build
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import dev.hoshino.bridge.phone.IHoshinoPhoneShell
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.lang.reflect.Proxy

internal fun testDisplayShell(send: (String, Array<out Any?>) -> Boolean): IHoshinoPhoneShell {
    val type = IHoshinoPhoneShell::class.java
    return Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, method, args ->
        when (method.name) {
            "createDisplay" -> 8
            "releaseDisplay" -> null
            else -> send(method.name, args.orEmpty())
        }
    } as IHoshinoPhoneShell
}

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
class TapAndroidTest {
    private fun node(name: String, bounds: Rect) = AccessibilityNodeInfo().apply {
        className = "android.widget.Button"
        packageName = "com.test"
        text = name
        isEnabled = true
        isVisibleToUser = true
        setBoundsInScreen(bounds)
        shadowOf(this).setRefreshReturnValue(true)
    }

    private fun window(n: AccessibilityNodeInfo, type: Int = AccessibilityWindowInfo.TYPE_APPLICATION) =
        AccessibilityWindowInfo().apply {
            shadowOf(this).setType(type)
            shadowOf(this).setBoundsInScreen(Rect(10, 30, 900, 1500))
            shadowOf(this).setRoot(n)
            shadowOf(this).setId(14)
            shadowOf(this).setDisplayId(8)
            shadowOf(n).setAccessibilityWindowInfo(this)
        }

    @Test fun positiveSliverActionListAndWindowOffsetArePreservedAndOverlaysExcluded() {
        val root = node("info", Rect(-120, 10, 13, 32))
        root.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK)
        root.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_LONG_CLICK)
        val outside = node("outside", Rect(120, 0, 150, 20)).apply { isClickable = true }
        shadowOf(root).addChild(outside)
        val overlay = window(node("cursor", Rect(20, 40, 80, 80)), AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY)
        val read = AccessibilityReader.read(listOf(overlay, window(root)), 1080, 2400)
        val e = read.elements.single()
        assertEquals("info", e.name)
        assertEquals(PxRect(10, 30, 3, 2), e.pixels)
        assertEquals(11 to 31, e.px to e.py)
        assertTrue(e.clickable && e.longClickable)
        assertEquals(e.windowId, read.nodes.single().windowId)
        assertEquals(listOf("info"), read.texts)
    }

    @Test fun ancestorMustActuallyOwnThePointAndBeEnabledAndVisible() {
        val parent = node("row", Rect(100, 100, 300, 180)).apply { isClickable = true }
        val label = node("label", Rect(90, 110, 170, 140))
        shadowOf(parent).addChild(label)
        assertNotNull(AccessibilityReader.actionNode(label, 110, 115, false))
        assertNull(AccessibilityReader.actionNode(label, 99, 115, false))
        assertNull(AccessibilityReader.actionNode(label, 110, 115, true))
        parent.isEnabled = false
        assertNull(AccessibilityReader.actionNode(label, 110, 115, false))
        parent.isEnabled = true
        parent.isVisibleToUser = false
        assertNull(AccessibilityReader.actionNode(label, 110, 115, false))
    }

    private suspend fun withDisplay(
        check: suspend (AndroidPhoneScreen, PhoneAccessibilityService, List<List<Any?>>) -> Unit,
    ) {
        val calls = mutableListOf<List<Any?>>()
        val shell = testDisplayShell { method, args -> calls.add(listOf(method) + args); true }
        val display = AgentDisplay(shell, 1000, 1600, 320)
        val service = Robolectric.buildService(PhoneAccessibilityService::class.java).create().get()
        // Connect only the event source, without starting the floating panel and its permissions wizard.
        @Suppress("UNCHECKED_CAST")
        val connection = PhoneAccessibilityService::class.java.getDeclaredField("_instance").run {
            isAccessible = true
            get(null) as MutableStateFlow<PhoneAccessibilityService?>
        }
        connection.value = service
        try {
            check(AndroidPhoneScreen(service, 8, { shell }, display, { null }), service, calls)
        } finally {
            connection.value = null
            display.release()
        }
    }

    @Test fun androidPortRespectsRealBoundsAndRoutesGestureOnlyToItsOwnDisplay() = runBlocking {
        withDisplay { port, service, calls ->
            val receiver = node("Details", Rect(10, 80, 900, 210)).apply {
                addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK)
            }
            var accepted = true
            var actions = 0
            shadowOf(receiver).setOnPerformActionListener { action, _ ->
                assertEquals(AccessibilityNodeInfo.ACTION_CLICK, action)
                actions++
                accepted
            }
            shadowOf(service).setWindowsOnDisplay(8, listOf(window(receiver)))
            shadowOf(service).setCanDispatchGestures(true)
            val snap = port.read()
            val e = snap.elements.single()
            val tap = PhoneStep(StepKind.tap, ref = e.ref)
            assertEquals(TapRoute.Node, port.perform(tap, e).tapRoute)
            assertEquals(1, actions)
            assertTrue(calls.isEmpty())
            accepted = false
            assertEquals(TapRoute.Point, port.perform(tap, e).tapRoute)
            assertEquals(listOf("injectTap", 8, 455, 145), calls.single())
            assertEquals(2, actions)
            val point = PhoneStep(StepKind.tap, x = 44, y = 64)
            assertEquals(TapRoute.Point, port.perform(point, e).tapRoute)
            assertEquals(listOf("injectTap", 8, 44, 102), calls.last())
            assertEquals(2, actions)
            val result = async { port.perform(tap.copy(retry = TapRoute.Gesture), e) }
            val dispatch = withTimeout(2000) {
                while (shadowOf(service).gesturesDispatched.isEmpty()) delay(1)
                shadowOf(service).gesturesDispatched.single()
            }
            assertEquals(8, dispatch.description().displayId)
            assertEquals(AndroidPhoneScreen.TAP_MS, dispatch.description().getStroke(0).duration)
            dispatch.callback().onCompleted(dispatch.description())
            assertEquals(TapRoute.Gesture, result.await().tapRoute)
            assertEquals(TapRoute.Hold, port.perform(tap.copy(retry = TapRoute.Hold), e).tapRoute)
            val stroke = calls.last()
            assertEquals("injectStroke", stroke[0])
            assertEquals(8, stroke[1])
            assertArrayEquals(intArrayOf(455, 455), stroke[2] as IntArray)
            assertArrayEquals(intArrayOf(145, 145), stroke[3] as IntArray)
            assertArrayEquals(longArrayOf(0, 650), stroke[4] as LongArray)
            assertFalse(port.perform(point, e) { false }.ok)
            val main = AndroidPhoneScreen(service, 0, { null }, null, { null })
            assertFalse(main.perform(point, null).ok)
            assertEquals(3, calls.size)
            assertEquals(1, shadowOf(service).gesturesDispatched.size)
        }
    }

    @Test @Config(sdk = [29, 36])
    fun unavailableSecondaryGestureUsesATimedHelperStrokeWithoutMainDisplayInput() = runBlocking {
        withDisplay { port, service, calls ->
            // Android 10 would send an unqualified gesture to the primary display.
            shadowOf(service).setCanDispatchGestures(Build.VERSION.SDK_INT < 30)
            val step = PhoneStep(StepKind.tap, x = 367, y = 999, retry = TapRoute.Gesture)
            assertEquals(TapRoute.Gesture, port.perform(step, null).tapRoute)
            val stroke = calls.single()
            assertEquals("injectStroke", stroke[0])
            assertEquals(8, stroke[1])
            assertArrayEquals(intArrayOf(367, 367), stroke[2] as IntArray)
            assertArrayEquals(intArrayOf(1599, 1599), stroke[3] as IntArray)
            assertArrayEquals(longArrayOf(0, 60), stroke[4] as LongArray)
            assertTrue(shadowOf(service).gesturesDispatched.isEmpty())
        }
    }

    @Test fun cancelledGestureNeverFallsThroughToAnotherInjection() = runBlocking {
        withDisplay { port, service, calls ->
            shadowOf(service).setCanDispatchGestures(true)
            val step = PhoneStep(StepKind.tap, x = 5, y = 71, retry = TapRoute.Gesture)
            val result = async { port.perform(step, null) }
            val dispatch = withTimeout(2000) {
                while (shadowOf(service).gesturesDispatched.isEmpty()) delay(1)
                shadowOf(service).gesturesDispatched.single()
            }
            dispatch.callback().onCancelled(dispatch.description())
            assertFalse(result.await().ok)
            assertTrue(calls.isEmpty())
        }
    }

    @Test fun onlyTheAgentDisplaysClickEventsCountAsADeliveryReceipt() = runBlocking {
        withDisplay { port, service, _ ->
            fun publish(display: Int, type: Int) {
                val event = AccessibilityEvent(type)
                event.javaClass.getMethod("setDisplayId", Int::class.javaPrimitiveType).invoke(event, display)
                service.onAccessibilityEvent(event)
            }
            for (type in listOf(AccessibilityEvent.TYPE_VIEW_CLICKED, AccessibilityEvent.TYPE_VIEW_LONG_CLICKED)) {
                port.watch { probe ->
                    publish(0, type)
                    publish(8, AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
                    assertTrue(probe.awaitEventAfter(0, 500))
                    assertEquals(1L, probe.events())
                    assertFalse(probe.clickAcknowledged())
                    publish(8, type)
                    assertTrue(probe.awaitEventAfter(1, 500))
                    assertTrue(probe.clickAcknowledged())
                }
            }
        }
    }

    @Test fun anInvalidatedRefCanRecoverButNeverTapsWhereAMovedButtonUsedToBe() = runBlocking {
        withDisplay { port, service, calls ->
            val control = node("Details", Rect(40, 80, 120, 130)).apply { isClickable = true }
            shadowOf(control).setRefreshReturnValue(false)
            shadowOf(control).setOnPerformActionListener { _, _ -> false }
            shadowOf(service).setWindowsOnDisplay(8, listOf(window(control)))
            val target = port.read().elements.single()
            val tap = PhoneStep(StepKind.tap, ref = target.ref)
            assertEquals(TapRoute.Point, port.perform(tap, target).tapRoute)
            assertEquals(listOf("injectTap", 8, 80, 105), calls.single())
            val moved = node("Details", Rect(140, 80, 220, 130)).apply { isClickable = true }
            shadowOf(service).setWindowsOnDisplay(8, listOf(window(moved)))
            assertEquals("tap target changed", port.perform(tap, target).detail)
            assertEquals(1, calls.size)
        }
    }
}
