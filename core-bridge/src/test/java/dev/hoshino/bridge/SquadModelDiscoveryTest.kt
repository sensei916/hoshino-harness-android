package dev.hoshino.bridge

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class SquadModelDiscoveryTest {
    @Test fun runtimeDoesNotRegisterAnInvalidOffOnlyProviderOrMutateVaultSettings() {
        fun row(id:String, vararg levels:String) = org.json.JSONObject().put("id",id).put("reasoningLevels",JSONArray(levels.toList()))
        val meta=org.json.JSONObject().put("enabled",true).put("models",JSONArray(listOf(
            row("none","none","future"),row("custom","low"," High "),row("disabled","high").put("reasoning",false),
            org.json.JSONObject().put("id","opaque"))))
        val before=meta.toString()
        val out=runtimeReasoningCatalog(meta).getJSONArray("models")
        assertEquals(before,meta.toString())
        assertFalse(out.getJSONObject(0).getBoolean("reasoning"))
        assertEquals(listOf("low","high"),out.getJSONObject(1).getJSONArray("reasoningLevels").let{a->(0 until a.length()).map{a.getString(it)}})
        assertTrue(out.getJSONObject(1).getBoolean("reasoning"))
        assertFalse(out.getJSONObject(2).getBoolean("reasoning"))
        assertFalse(out.getJSONObject(3).has("reasoning"))
    }

    @Test fun bothPublicCatalogShapesAreRecognizedWithoutMakingGenerationRequests() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("""{"data":[{"id":"mixed","supported_reasoning_levels":[{"effort":"LOW"},"medium",{"effort":"xhigh"},"ultra",null,{"bad":true}]},{"id":"opaque"},{"id":"none","supported_reasoning_levels":[]}]}"""))
            val result = runBlocking { ProviderProbe(now = { 1L }).models(Provider("p-local","openai-compatible",server.url("/v1").toString(),emptyList()),"fixture",emptyMap()) }
            assertEquals(listOf("low","medium","xhigh"),result.getJSONObject(0).getJSONArray("reasoningLevels").let { a -> (0 until a.length()).map { a.getString(it) } })
            assertFalse(result.getJSONObject(1).has("reasoningLevels"))
            assertEquals(0,result.getJSONObject(2).getJSONArray("reasoningLevels").length())
            assertEquals("GET",server.takeRequest().method)
            assertEquals(1,server.requestCount)
        }
    }
}
