package app.hoshino.harness.mcp

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** 加解密一段文本（生产用 Android Keystore AES-GCM；单测可注入假实现）。 */
interface SecretBox { fun seal(plain: String): String; fun open(sealed: String): String }

/** 键值存储（生产用 SharedPreferences；单测用内存 Map）。 */
interface KvStore { fun get(key: String): String?; fun put(key: String, value: String?) }

class KeystoreBox(private val alias: String = "hoshino.mcp") : SecretBox {
    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }
    override fun seal(plain: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        return Base64.encodeToString(cipher.iv + cipher.doFinal(plain.toByteArray()), Base64.NO_WRAP)
    }
    override fun open(sealed: String): String {
        val bytes = Base64.decode(sealed, Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes.copyOfRange(0, 12))) }
        return String(cipher.doFinal(bytes.copyOfRange(12, bytes.size)))
    }
}

class PrefsKv(context: Context, name: String = "hoshino-mcp") : KvStore {
    private val prefs = context.getSharedPreferences(name, Context.MODE_PRIVATE)
    override fun get(key: String): String? = prefs.getString(key, null)
    override fun put(key: String, value: String?) { check(prefs.edit().apply { if (value == null) remove(key) else putString(key, value) }.commit()) }
}

/**
 * m2.31 MCP 配置存储：公开部分（名字、命令、参数、URL、开关、环境变量与请求头的「键」）明文存；
 * 所有密钥值（环境变量值、请求头值、OAuth client secret）与 OAuth 令牌/PKCE/注册信息整体用 Keystore 加密存。
 * 不写日志；导出给内核只走带令牌的本机桥。
 */
class McpStore(private val kv: KvStore, private val box: SecretBox) {
    companion object {
        @Volatile private var instance: McpStore? = null
        fun of(context: Context): McpStore = instance ?: synchronized(this) { instance ?: McpStore(PrefsKv(context.applicationContext), KeystoreBox()).also { instance = it } }
    }
    private fun sealedJson(key: String): JSONObject = kv.get(key)?.let { runCatching { JSONObject(box.open(it)) }.getOrNull() } ?: JSONObject()
    private fun putSealed(key: String, o: JSONObject) = kv.put(key, if (o.length() == 0) null else box.seal(o.toString()))

    @Synchronized fun list(): List<McpServerConfig> {
        val rows = kv.get("servers")?.let { runCatching { JSONArray(it) }.getOrNull() } ?: return emptyList()
        val secrets = sealedJson("secrets")
        return (0 until rows.length()).mapNotNull { i ->
            val row = rows.getJSONObject(i); val name = row.optString("name")
            val s = secrets.optJSONObject(name)
            runCatching {
                // 公开行里的 env/headers 只有键（值为空串），密钥从加密块补回。
                s?.optJSONObject("env")?.let { env -> row.optJSONObject("env")?.let { pub -> env.keys().forEach { pub.put(it, env.getString(it)) } } }
                s?.optJSONObject("headers")?.let { h -> row.optJSONObject("headers")?.let { pub -> h.keys().forEach { pub.put(it, h.getString(it)) } } }
                s?.optString("oauthClientSecret")?.takeIf { it.isNotEmpty() }?.let { secret -> (row.optJSONObject("oauth") ?: JSONObject().also { row.put("oauth", it) }).put("clientSecret", secret) }
                McpConfig.fromEntry(name, row)
            }.getOrNull()
        }
    }
    @Synchronized private fun write(list: List<McpServerConfig>) {
        val rows = JSONArray(); val secrets = JSONObject()
        for (c in list) {
            rows.put(McpConfig.entry(c, withSecrets = false).put("name", c.name))
            val s = JSONObject()
            if (c.env.isNotEmpty()) s.put("env", JSONObject(c.env))
            if (c.headers.isNotEmpty()) s.put("headers", JSONObject(c.headers))
            if (c.oauthClientSecret.isNotEmpty()) s.put("oauthClientSecret", c.oauthClientSecret)
            if (s.length() > 0) secrets.put(c.name, s)
        }
        kv.put("servers", rows.toString())
        putSealed("secrets", secrets)
    }
    /** 新增或按名字替换（保持原顺序）。keepUserFlags=true 时保留原有的信任/停用工具设置（AI 改配置不能顺手改信任）。 */
    @Synchronized fun put(items: List<McpServerConfig>, keepUserFlags: Boolean = false) {
        val current = list().toMutableList()
        for (c in items) {
            val i = current.indexOfFirst { it.name == c.name }
            if (i < 0) { current += c; continue }
            val old = current[i]
            current[i] = if (keepUserFlags) c.copy(trusted = old.trusted, disabledTools = old.disabledTools) else c
            if (!sameEndpoint(old, c)) clearOauth(c.name)
        }
        write(current)
    }
    private fun sameEndpoint(a: McpServerConfig, b: McpServerConfig) = a.stdio == b.stdio && a.url == b.url
    @Synchronized fun remove(name: String) { write(list().filterNot { it.name == name }); clearOauth(name) }
    @Synchronized fun update(name: String, change: (McpServerConfig) -> McpServerConfig) { write(list().map { if (it.name == name) change(it) else it }) }
    @Synchronized fun get(name: String) = list().firstOrNull { it.name == name }

    @Synchronized internal fun capsuleData(): JSONObject = JSONObject()
        .put("servers", JSONArray(list().map { McpConfig.entry(it, withSecrets = true).put("name", it.name) }))
        .put("oauth", sealedJson("oauth"))

    @Synchronized internal fun restoreCapsule(value: JSONObject) {
        val array = value.getJSONArray("servers")
        require(array.length() <= 128)
        val configurations = (0 until array.length()).map { index ->
            val row = array.getJSONObject(index)
            McpConfig.fromEntry(row.getString("name"), row)
        }
        write(configurations)
        putSealed("oauth", value.getJSONObject("oauth"))
    }

    // OAuth 等内核托管的秘密（server → key → value）
    @Synchronized fun secret(server: String, key: String): String? = sealedJson("oauth").optJSONObject(server)?.optString(key)?.takeIf { it.isNotEmpty() }
    @Synchronized fun putSecret(server: String, key: String, value: String?) {
        val all = sealedJson("oauth"); val row = all.optJSONObject(server) ?: JSONObject()
        if (value == null) row.remove(key) else row.put(key, value)
        if (row.length() == 0) all.remove(server) else all.put(server, row)
        putSealed("oauth", all)
    }
    @Synchronized fun clearOauth(server: String) { val all = sealedJson("oauth"); if (all.has(server)) { all.remove(server); putSealed("oauth", all) } }
    @Synchronized fun hasOauthTokens(server: String) = secret(server, "oauth.tokens") != null
}
