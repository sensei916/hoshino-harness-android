package app.hoshino.harness.connectors

import android.content.Context
import app.hoshino.harness.mcp.KeystoreBox
import org.json.JSONArray
import org.json.JSONObject

/** Connector secrets and request configuration use one encrypted transaction per write. */
internal class ConnectorStore private constructor(context: Context) {
    private val prefs = context.getSharedPreferences("hoshino_connectors", Context.MODE_PRIVATE)
    private val box = KeystoreBox("hoshino.connectors")

    private fun rows(): JSONObject = prefs.getString("entries", null)?.let { JSONObject(box.open(it)) } ?: JSONObject()

    @Synchronized fun capsuleData(): JSONObject = rows()

    @Synchronized fun restoreCapsule(value: JSONObject) {
        require(value.length() <= 24)
        for (id in value.keys()) {
            val row = value.getJSONObject(id)
            require(id == row.getJSONObject("spec").getString("id"))
            require(row.getJSONObject("auth").optString("kind") in setOf("none", "bearer", "basic", "header", "query", "hmac", "oauth"))
        }
        write(value)
    }

    @Synchronized fun list(): JSONArray {
        val entries = rows()
        return JSONArray().apply { entries.keys().forEach { put(entries.getJSONObject(it).getJSONObject("spec")) } }
    }

    @Synchronized fun auth(id: String): JSONObject =
        rows().optJSONObject(id)?.getJSONObject("auth") ?: error("连接器已移除")

    @Synchronized fun requestAuth(id: String): JSONObject {
        val entries = rows()
        val item = entries.optJSONObject(id) ?: error("连接器已移除")
        var credentials = item.getJSONObject("auth")
        if (credentials.optString("kind") != "oauth") return credentials
        val expiry = credentials.optLong("expires_at")
        if (expiry > 0 && expiry - System.currentTimeMillis() < 30_000) {
            credentials = ConnectorOAuth.refresh(credentials)
            item.put("auth", credentials)
            write(entries)
        }
        return JSONObject().put("kind", "bearer").put("value", credentials.getString("value"))
    }

    @Synchronized fun save(spec: JSONObject, auth: JSONObject) {
        val id = spec.optString("id")
        require(id.matches(Regex("[a-z][a-z0-9_]{0,31}"))) { "连接器编号无效" }
        require(spec.toString().length <= 98_000)
        require(auth.optString("kind") in setOf("none", "bearer", "basic", "header", "query", "hmac", "oauth"))
        val value = auth.optString("value")
        require(value.length <= 4096 && '\r' !in value && '\n' !in value && '\u0000' !in value) { "鉴权字段无效" }
        require(auth.optString("kind") == "none" || value.isNotBlank()) { "请输入用于此连接器的凭据" }
        val entries = rows()
        require(entries.has(id) || entries.length() < 24) { "最多保存 24 个连接器" }
        entries.put(id, JSONObject().put("spec", spec).put("auth", auth))
        write(entries)
    }

    @Synchronized fun remove(id: String) {
        val entries = rows()
        entries.remove(id)
        write(entries)
    }

    private fun write(entries: JSONObject) {
        check(prefs.edit().putString("entries", box.seal(entries.toString())).commit()) { "配置没有保存，请检查设备存储" }
    }

    companion object {
        @Volatile private var instance: ConnectorStore? = null
        fun of(context: Context): ConnectorStore = instance ?: synchronized(this) {
            instance ?: ConnectorStore(context.applicationContext).also { instance = it }
        }
    }
}
