package app.hoshino.harness.mcp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

/** m2.31 MCP 配置存储：密钥（环境变量值、请求头值、OAuth 令牌）只以密文落盘；明文部分不含任何密钥。 */
class McpStoreTest {
    private class MemKv : KvStore {
        val map = linkedMapOf<String, String>()
        override fun get(key: String) = map[key]
        override fun put(key: String, value: String?) { if (value == null) map.remove(key) else map[key] = value }
    }
    /** 假密码盒：可逆但不含明文（真机用 Android Keystore AES-GCM）。 */
    private class FakeBox : SecretBox {
        var sealed = 0
        override fun seal(plain: String): String { sealed++; return "S:" + Base64.getEncoder().encodeToString(plain.reversed().toByteArray()) }
        override fun open(sealed: String): String = String(Base64.getDecoder().decode(sealed.removePrefix("S:"))).reversed()
    }
    private val cfg = McpConfig.parse("""{"mcpServers":{
        "fs":{"command":"npx","args":["-y","pkg"],"env":{"GITHUB_TOKEN":"ghp_supersecret123","DEBUG":"1"}},
        "remote":{"url":"https://api.example.com/mcp","headers":{"Authorization":"Bearer tok-abcdef"},"oauth":{"clientId":"cid","clientSecret":"csecret-999"}}}}""")
    // JVM 单测里的 org.json 不保序（Android 上保序），按名字取。
    private val fs get() = cfg.first { it.name == "fs" }
    private val remote get() = cfg.first { it.name == "remote" }

    @Test fun secretsNeverStoredInPlaintext() {
        val kv = MemKv(); val box = FakeBox(); val store = McpStore(kv, box)
        store.put(cfg)
        val disk = kv.map.values.joinToString("\n")
        for (secret in listOf("ghp_supersecret123", "tok-abcdef", "csecret-999")) assertFalse("$secret leaked", disk.contains(secret))
        assertTrue(kv.map["servers"]!!.contains("GITHUB_TOKEN"))  // 键名可见，值在密文里
        assertEquals(cfg.sortedBy { it.name }, store.list().sortedBy { it.name })
        assertTrue(box.sealed > 0)
    }
    @Test fun oauthSecretsEncryptedAndClearedOnRemove() {
        val kv = MemKv(); val store = McpStore(kv, FakeBox()); store.put(cfg)
        store.putSecret("remote", "oauth.tokens", """{"access_token":"at-777"}""")
        assertFalse(kv.map.values.any { it.contains("at-777") })
        assertTrue(store.hasOauthTokens("remote"))
        store.remove("remote")
        assertNull(store.secret("remote", "oauth.tokens")); assertEquals(listOf("fs"), store.list().map { it.name })
    }
    @Test fun agentUpdatesKeepUserTrust() {
        val store = McpStore(MemKv(), FakeBox()); store.put(cfg)
        store.update("fs") { it.copy(trusted = true, disabledTools = setOf("delete")) }
        store.put(listOf(fs.copy(args = listOf("-y", "pkg@2"), trusted = false)), keepUserFlags = true)
        val saved = store.get("fs")!!
        assertTrue(saved.trusted); assertEquals(setOf("delete"), saved.disabledTools); assertEquals("pkg@2", saved.args[1])
    }
    @Test fun changingEndpointDropsOauthTokens() {
        val store = McpStore(MemKv(), FakeBox()); store.put(cfg)
        store.putSecret("remote", "oauth.tokens", "x")
        store.put(listOf(remote.copy(headers = mapOf("A" to "b"))))
        assertTrue(store.hasOauthTokens("remote"))
        store.put(listOf(remote.copy(url = "https://other.example.com/mcp")))
        assertFalse(store.hasOauthTokens("remote"))
    }
}
