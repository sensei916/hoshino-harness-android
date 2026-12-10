package dev.hoshino.bridge

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class GeminiProviderTest {
    @Test fun normalizesNativeButRejectsCompatibilityEndpointAndResourceIds() {
        assertEquals("https://google.example/v1beta", providerBaseURL(GEMINI_NATIVE, "https://google.example/"))
        assertEquals("https://relay.example/gemini/v1", providerBaseURL(GEMINI_NATIVE, "https://relay.example/gemini/v1/models/gemini-2.5-pro:streamGenerateContent/"))
        assertThrows(IllegalArgumentException::class.java) { providerBaseURL(GEMINI_NATIVE, "https://google.example/v1beta/openai/") }
        assertThrows(IllegalArgumentException::class.java) { providerBaseURL(GEMINI_NATIVE, "https://google.example/v1beta?key=fixture") }
        assertFalse(isGeminiModelId("models/gemini-2.5-pro"))
        assertFalse(isGeminiModelId("../secret"))
    }

    @Test fun readsOnlyGenerationModelsAndKeepsPaginationOnConfiguredEndpoint() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("""{"models":[
                {"name":"models/gemini-2.5-flash","displayName":"Flash","supportedGenerationMethods":["generateContent"],
                 "inputTokenLimit":1000000,"outputTokenLimit":65000,"thinking":true},
                {"name":"models/embedding","supportedGenerationMethods":["embedContent"]}],
                "nextPageToken":"a&b"}"""))
            server.enqueue(MockResponse().setBody("""{"models":[
                {"name":"models/gemini-2.5-pro","supportedGenerationMethods":["generateContent"]},
                {"name":"models/gemini-2.5-flash","supportedGenerationMethods":["generateContent"]}]}"""))
            val rows = runBlocking {
                ProviderProbe(now = { 1L }).models(Provider("gemini-probe-fixture", GEMINI_NATIVE,
                    server.url("/relay/v1beta/models").toString(), emptyList()), "fixture-key", mapOf("X-Test" to "fixture"))
            }
            assertEquals(2, rows.length())
            assertEquals("gemini-2.5-flash", rows.getJSONObject(0).getString("id"))
            assertEquals(1000000, rows.getJSONObject(0).getInt("contextLength"))
            assertEquals(65000, rows.getJSONObject(0).getInt("maxOutput"))
            assertTrue(rows.getJSONObject(0).getBoolean("reasoning"))
            assertEquals("gemini-2.5-pro", rows.getJSONObject(1).getString("id"))
            val first = server.takeRequest()
            assertEquals("GET", first.method)
            assertEquals("/relay/v1beta/models", first.path)
            assertEquals("fixture-key", first.getHeader("x-goog-api-key"))
            assertEquals("fixture", first.getHeader("X-Test"))
            assertNull(first.getHeader("Authorization"))
            val second = server.takeRequest()
            assertEquals("a&b", second.requestUrl?.queryParameter("pageToken"))
            assertEquals("/relay/v1beta/models", second.requestUrl?.encodedPath)
        }
    }

    @Test fun connectionUsesNativeGenerateAndVerifiesVisibleReply() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("""{"candidates":[{"content":{"parts":[{"text":"hidden","thought":true}]}}]}"""))
            server.enqueue(MockResponse().setBody("""{"candidates":[{"content":{"parts":[{"text":"OK"}]}}]}"""))
            val models = listOf("gemini-2.5-pro", "gemini-2.0-flash")
            val result = runBlocking { ProviderLiveTest().test(GEMINI_NATIVE, server.url("/").toString(), "fixture-key", emptyMap(), models) }
            assertTrue(result.ok)
            assertEquals("gemini-2.0-flash", result.model)
            assertEquals(listOf(LiveKind.ModelUnavailable, LiveKind.Passed), result.tried.map { it.second.kind })
            val first = server.takeRequest()
            assertEquals("POST", first.method)
            assertEquals("/v1beta/models/gemini-2.5-pro:generateContent", first.path)
            assertEquals("fixture-key", first.getHeader("x-goog-api-key"))
            assertNull(first.getHeader("Authorization"))
            val body = JSONObject(first.body.readUtf8())
            assertEquals("user", body.getJSONArray("contents").getJSONObject(0).getString("role"))
            assertEquals(128, body.getJSONObject("generationConfig").getInt("maxOutputTokens"))
            assertEquals("/v1beta/models/gemini-2.0-flash:generateContent", server.takeRequest().path)
        }
    }
}
