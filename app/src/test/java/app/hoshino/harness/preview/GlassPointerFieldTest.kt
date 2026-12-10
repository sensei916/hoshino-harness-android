package app.hoshino.harness.preview

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.runtime.snapshots.SnapshotStateObserver
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import app.hoshino.harness.appearance.GlassAim
import app.hoshino.harness.ui.components.HButton
import app.hoshino.harness.ui.theme.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = PreviewApplication::class, sdk = [36], qualifiers = "w411dp-h914dp-port-420dpi")
class GlassPointerFieldTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @Test fun realGlassButtonReceivesFingerDirectionWithoutLosingItsClick() = checkInput(ThemeStyle.Glass, MotionLevel.Standard, true)
    @Test fun motionOffLeavesButtonStillAndClickable() = checkInput(ThemeStyle.Glass, MotionLevel.Off, false)
    @Test fun originalButtonHasNoOpticalObserver() = checkInput(ThemeStyle.Original, MotionLevel.Standard, false)

    @Test fun denseGlassControlInvalidationTailQuiesces() = checkDenseControls(ThemeStyle.Glass, MotionLevel.Standard)
    @Test fun denseOriginalControlsDoNotJoinOpticalField() = checkDenseControls(ThemeStyle.Original, MotionLevel.Standard)
    @Test fun denseReducedMotionControlsDoNotJoinOpticalField() = checkDenseControls(ThemeStyle.Glass, MotionLevel.Off)

    private fun checkDenseControls(style: ThemeStyle, motion: MotionLevel) {
        val readers = arrayOfNulls<() -> GlassAim>(12)
        val ids = intArrayOf(1, 5, 10)
        val changed = IntArray(readers.size)
        val last = Array(readers.size) { GlassAim.Rest }
        var taps = 0
        compose.setContent {
            HoshinoTheme(mode = ThemeMode.Light, style = style, motion = motion) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        repeat(readers.size) { i ->
                            val receiver = rememberGlassLightReceiver()
                            val measured = androidx.compose.runtime.remember { arrayOf(IntSize.Zero) }
                            SideEffect { readers[i] = {
                                receiver.aimAt(measured[0].width / 2f, measured[0].height / 2f)
                            } }
                            HButton("操作 $i", { if (i == ids[1]) taps++ },
                                modifier = Modifier.size(144.dp, 44.dp).testTag("dense-$i")
                                    .then(receiver.modifier).onSizeChanged { measured[0] = it })
                        }
                    }
                }
            }
        }
        val target = compose.onNodeWithTag("dense-${ids[1]}")
        val dynamic = style == ThemeStyle.Glass && motion.enabled
        // Hosted Android may skip actual draw. Observe the same snapshot reads that
        // the painter uses and count its invalidation opportunities, not frames drawn.
        val observer = SnapshotStateObserver { it() }
        val scopes = Array(readers.size) { Any() }
        val indices = scopes.withIndex().associate { it.value to it.index }
        val callback: (Any) -> Unit = { scope -> changed[indices.getValue(scope)]++ }
        fun sample() = compose.runOnIdle {
            for (i in ids) observer.observeReads(scopes[i], callback) { last[i] = readers[i]!!() }
            ids.map { changed[it] }
        }
        compose.mainClock.autoAdvance = false
        fun frames(n: Int) = repeat(n) { compose.mainClock.advanceTimeBy(16); compose.waitForIdle(); sample() }
        observer.start()
        try {
            frames(4)
            val begin = sample()
            target.performTouchInput { down(Offset(center.x * .45f, center.y)) }
            frames(8)
            target.performTouchInput { moveTo(Offset(center.x * 1.45f, center.y)) }
            frames(4)
            val live = last[ids[1]]
            if (dynamic) assertTrue("touched control follows drag: $live", live.x > .8f)
            else assertEquals(GlassAim.Rest, live)
            target.performTouchInput { up() }
            frames(75)
            val rest = sample()
            val work = rest.zip(begin).map { (a,b) -> a - b }
            frames(75)
            val quiet = sample()
            println("dense optics probe style=$style motion=$motion invalidations=$work tail=${rest.zip(quiet).map { (a,b) -> b-a }}")
            assertEquals("optics invalidation at rest", rest, quiet)
            compose.runOnIdle { assertEquals(1, taps) }
            assertTrue(ids.all { last[it] == GlassAim.Rest })
            if (dynamic) {
                assertTrue("touched control must receive optical invalidations: $work", work[1] > 8)
                assertEquals("separated siblings must never wake for the touch", listOf(0, 0), listOf(work[0], work[2]))
            } else assertEquals(listOf(0,0,0), work)
        } finally {
            observer.stop()
            observer.clear()
            compose.mainClock.autoAdvance = true
        }
    }

    @Test fun dismissingPopupDoesNotEraseAnAlreadyStartedActivityPress() {
        val field = GlassPointerField()
        val popup = Any()
        val activity = Any()
        val initial = Offset(12f, 40f)
        val next = Offset(90f, 120f)
        field.observe(popup, initial, true)
        assertTrue(field.active)
        assertEquals(initial, field.position)
        field.observe(activity, next, true)
        field.observe(popup, null, false)
        assertTrue(field.active)
        assertEquals(next, field.position)
        field.observe(activity, next, false)
        assertFalse(field.active)
    }

    private fun checkInput(style: ThemeStyle, motion: MotionLevel, enabled: Boolean) {
        var read: (() -> GlassAim)? = null
        var clicks = 0
        compose.setContent {
            HoshinoTheme(mode = ThemeMode.Light, style = style, motion = motion) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    val receiver = rememberGlassLightReceiver()
                    val size = androidx.compose.runtime.remember { arrayOf(IntSize.Zero) }
                    SideEffect { read = { receiver.aimAt(size[0].width / 2f, size[0].height / 2f) } }
                    HButton("打开", { clicks++ }, modifier = Modifier.size(144.dp,48.dp)
                        .testTag("button").then(receiver.modifier).onSizeChanged { size[0] = it })
                }
            }
        }
        val button = compose.onNodeWithTag("button")
        compose.mainClock.autoAdvance = false
        fun settle(cycles: Int) = repeat(cycles) { compose.mainClock.advanceTimeBy(16); compose.waitForIdle() }
        try {
            compose.runOnIdle { assertEquals(GlassAim.Rest, read!!()) }
            button.performTouchInput { down(Offset(center.x*.4f, center.y)) }
            try {
                settle(20)
                compose.runOnIdle {
                    val left = read!!()
                    if (enabled) { assertTrue("held light active: $left", left.mix > .5f); assertTrue(left.x < -.8f) }
                    else assertEquals(GlassAim.Rest,left)
                }
                button.performTouchInput { moveTo(Offset(center.x*1.6f,center.y)) }
                settle(2)
                compose.runOnIdle {
                    val right = read!!()
                    if (enabled) assertTrue("retargeted actual pointer: $right", right.x > .8f)
                    else assertEquals(GlassAim.Rest,right)
                }
            } finally { button.performTouchInput { up() } }
            settle(76)
            compose.runOnIdle { assertEquals(GlassAim.Rest,read!!()); assertEquals(1,clicks) }
        } finally { compose.mainClock.autoAdvance = true }
    }
}
