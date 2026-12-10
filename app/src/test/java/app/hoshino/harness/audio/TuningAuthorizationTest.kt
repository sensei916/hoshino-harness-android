package app.hoshino.harness.audio

import android.app.Application
import app.hoshino.harness.core.M2SafeMode
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class, manifest = Config.NONE)
class TuningAuthorizationTest {
    @Test fun permissionIsOptInAudioOnlyRevocableAndSafeModeWins() {
        val context = RuntimeEnvironment.getApplication()
        val engine = TuningMaster.of(context)
        val preset = JSONObject().put("action", "preset").put("profile", "quiet")

        assertFalse(engine.result().getBoolean("aiControlAllowed"))
        assertNull(engine.applyIfDelegated(preset))
        val pending = engine.prepare(preset)
        engine.setAiAllowed(true)
        assertThrows(IllegalStateException::class.java) { engine.apply(pending) }

        val delegated = checkNotNull(engine.applyIfDelegated(preset))
        assertEquals("audio-only-delegation", delegated.getString("authorization"))
        assertTrue(delegated.getBoolean("saved"))
        assertFalse(delegated.getBoolean("attached"))
        assertEquals("Off", delegated.getString("mode"))
        assertNotNull(delegated.optJSONArray("anchors"))
        assertThrows(IllegalStateException::class.java) {
            engine.applyIfDelegated(JSONObject().put("action", "start_mix"))
        }

        engine.setAiAllowed(false)
        assertNull(engine.applyIfDelegated(preset))

        engine.setAiAllowed(true)
        M2SafeMode.set(context, true)
        assertTrue(engine.result().getBoolean("safeMode"))
        assertFalse(engine.result().getBoolean("aiControlAllowed"))
        assertThrows(IllegalStateException::class.java) { engine.applyIfDelegated(preset) }
        engine.exitSafeMode()
        assertFalse(engine.result().getBoolean("safeMode"))

        engine.setOfficial(false)
        assertThrows(IllegalStateException::class.java) { engine.applyIfDelegated(preset) }
        engine.setOfficial(true)
        assertFalse(engine.result().getBoolean("aiControlAllowed"))
        assertNull(engine.applyIfDelegated(preset))
    }
}
