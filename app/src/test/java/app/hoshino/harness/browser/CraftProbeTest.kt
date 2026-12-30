package app.hoshino.harness.browser

import android.app.Application
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class, manifest = Config.NONE)
class CraftProbeTest {
    private fun req(a: Any, b: Any) = JSONObject().put("links", JSONArray().put(JSONArray().put(a).put(b)))

    @Test fun validatedPartsAndTimeAreTheOnlyInputs() {
        val r = req("关节-1", "Gear.9").put("at", 400).put("script", "unrelated")
        assertTrue(CraftWebProbe.seek(r).endsWith("(400)"))
        assertTrue(CraftWebProbe.inspect(r).endsWith("""([["关节-1","Gear.9"]])"""))
        assertFalse(CraftWebProbe.inspect(r).contains("unrelated"))
        assertTrue(CraftWebProbe.seek(JSONObject()).endsWith("(0)"))
        assertTrue(CraftWebProbe.inspect(JSONObject()).endsWith("([])"))
    }
    @Test fun doesNotTreatMalformedRequestAsAnInstruction() {
        for (time in listOf<Any>(-1, 10001, 1.25, "400")) {
            assertTrue(runCatching { CraftWebProbe.seek(JSONObject().put("at", time)) }.isFailure)
        }
        for (r in listOf(req(1, 2), req("x", "x"), req(")", "part"), req("", "b"), req("a", "b".repeat(65)),
            JSONObject().put("links", "a"), JSONObject().put("links", JSONArray().apply { repeat(57) { put("x") } }))) {
            assertTrue(runCatching { CraftWebProbe.inspect(r) }.isFailure)
        }
    }
}
