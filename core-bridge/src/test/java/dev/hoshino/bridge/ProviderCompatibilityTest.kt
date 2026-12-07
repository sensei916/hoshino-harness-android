package dev.hoshino.bridge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProviderCompatibilityTest {
    @Test fun keysCopiedOverMaskOrFromAuthorizationRemainUsable() {
        assertEquals("sk-example",normalizeApiKey("  ••••••••Bearer sk-example  "))
        assertEquals("sk-example",normalizeApiKey("bearer sk-example"))
        assertEquals("",normalizeApiKey("••••••••"))
        assertEquals("a.b+c",normalizeApiKey("a.b+c"))
    }
    @Test fun nativeSdkAndModelListShareTheSameBase() {
        assertEquals("https://relay.example/api",providerBaseURL("anthropic","https://relay.example/api/v1/messages/"))
        assertEquals("https://relay.example",providerBaseURL("anthropic","https://relay.example/v1"))
        assertEquals("https://relay.example/v1",providerBaseURL("openai-compatible","https://relay.example/v1/chat/completions"))
        assertEquals("http://127.0.0.1:11434/v1",providerBaseURL("openai-compatible","http://127.0.0.1:11434/"))
    }

    @Test fun missingApiKeyReasonNamesTheProviderAndWhereToFillIt() {
        // m3.5-beta.3: the kernel shows this instead of "Select an available model before sending a message."
        val reason = missingKeyReason(Provider("relay", "openai-compatible", "https://api.example.cn/v1", listOf("gpt-6.2-sol"), org.json.JSONObject().put("name", "我的中转")))!!
        assertTrue(reason.contains("「我的中转」还没有保存 API Key"))
        assertTrue(reason.contains("设置 → 模型 → 我的中转"))
        assertFalse(Regex("[A-Za-z]{6,}").containsMatchIn(reason.replace("API Key", "").replace("Ollama", "")))
        assertTrue(missingKeyReason(Provider("p-x", "openai-compatible", "https://x.example/v1", listOf("m")))!!.contains("「p-x」"))
        assertNull(missingKeyReason(null))
    }
}
