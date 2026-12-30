package dev.hoshino.bridge

import org.junit.Assert.*
import org.junit.Test

class LocalOllamaTest {
    private fun local(endpoint: String, id: String = "custom", protocol: String = "openai-compatible") =
        localOllama(Provider(id, protocol, endpoint, listOf("qwen3:8b")))

    @Test fun noKeyOnThePhoneOrOwnLan() {
        for (address in listOf("127.0.0.1", "localhost", "[::1]", "10.2.3.4", "172.16.0.5", "192.168.0.9"))
            assertTrue(address, local("http://$address:11434/v1"))
        assertTrue(local("http://127.0.0.1:4321/v1", "ollama"))
    }
    @Test fun neverFallbackOnUnrelatedProviderOrPublicService() {
        for (address in listOf("172.32.0.4", "example.invalid", "127.0.0.1.example.invalid", "192.168.999.1",
            "100.0.0.1", "012.1.1.1", "localhost@192.168.0.2"))
            assertFalse(address, local("http://$address:11434/v1", "ollama"))
        assertFalse(local("https://127.0.0.1:1234/v1"))
        assertFalse(local("http://localhost:11434/v1", protocol = "openai-codex"))
    }
}
