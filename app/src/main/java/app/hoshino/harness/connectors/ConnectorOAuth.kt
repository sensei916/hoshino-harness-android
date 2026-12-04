package app.hoshino.harness.connectors

import android.content.Context
import android.content.Intent
import android.net.Uri
import dev.hoshino.bridge.oauth.LoopbackCallback
import dev.hoshino.bridge.oauth.Pkce
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder
import java.security.MessageDigest

internal object ConnectorOAuth {
    data class Options(val authorize: String, val token: String, val client: String, val scope: String)

    private fun https(value: String): URI = URI(value).also { url ->
        require(url.scheme == "https" && url.userInfo == null && url.host != null && url.fragment == null && value.length <= 2048) {
            "OAuth 地址必须使用 HTTPS"
        }
    }

    suspend fun authorize(context: Context, options: Options): JSONObject = withContext(Dispatchers.IO) {
        require(options.client.isNotBlank() && options.client.length <= 512 && options.scope.length <= 512)
        val auth = https(options.authorize)
        https(options.token)
        val state = Pkce.state()
        val verifier = Pkce.verifier()
        LoopbackCallback.open().use { callback ->
            val url = Uri.parse(auth.toString()).buildUpon()
                .appendQueryParameter("response_type", "code")
                .appendQueryParameter("client_id", options.client)
                .appendQueryParameter("redirect_uri", callback.redirectUri)
                .appendQueryParameter("code_challenge", Pkce.challenge(verifier))
                .appendQueryParameter("code_challenge_method", "S256")
                .appendQueryParameter("state", state)
                .apply { if (options.scope.isNotBlank()) appendQueryParameter("scope", options.scope) }
                .build()
            withContext(Dispatchers.Main) {
                context.startActivity(Intent(Intent.ACTION_VIEW, url).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            var issued: JSONObject? = null
            callback.await(180_000, accept = { fields ->
                MessageDigest.isEqual(state.toByteArray(), fields["state"].orEmpty().toByteArray())
            }) { fields ->
                val code = fields["code"]?.takeIf { it.length in 1..4096 }
                if (code != null) issued = runCatching {
                    exchange(options.token, mapOf(
                        "grant_type" to "authorization_code", "code" to code, "code_verifier" to verifier,
                        "client_id" to options.client, "redirect_uri" to callback.redirectUri,
                    )).put("token_url", options.token).put("client_id", options.client)
                }.getOrNull()
                if (issued == null) "<p>Authorization did not complete. Return to Hoshino.</p>"
                else "<p>Authorization complete. You can return to Hoshino.</p>"
            }
            issued ?: error("连接器授权未完成")
        }
    }

    fun refresh(previous: JSONObject): JSONObject {
        val refresh = previous.optString("refresh", "")
        require(refresh.isNotEmpty()) { "连接器授权已到期，请重新授权" }
        val url = previous.getString("token_url")
        val client = previous.getString("client_id")
        val renewed = exchange(url, mapOf("grant_type" to "refresh_token", "refresh_token" to refresh, "client_id" to client))
        if (renewed.optString("refresh").isEmpty()) renewed.put("refresh", refresh)
        return renewed.put("token_url", url).put("client_id", client)
    }

    private fun exchange(address: String, fields: Map<String, String>): JSONObject {
        val conn = https(address).toURL().openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 8000
            conn.readTimeout = 8000
            conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            conn.setRequestProperty("Accept", "application/json")
            conn.doOutput = true
            val encoded = fields.entries.joinToString("&") { (name, value) -> "$name=${URLEncoder.encode(value, "UTF-8")}" }
            conn.outputStream.use { it.write(encoded.toByteArray(Charsets.UTF_8)) }
            check(conn.responseCode in 200..299) { "授权服务器未接受请求" }
            val response = conn.inputStream.bufferedReader().use { reader ->
                val chars = CharArray(16_384)
                var size = 0
                while (size < chars.size) {
                    val read = reader.read(chars, size, chars.size - size)
                    if (read < 0) break
                    size += read
                }
                require(size < chars.size)
                JSONObject(String(chars, 0, size)).also { chars.fill('\u0000') }
            }
            val token = response.getString("access_token")
            val type = response.optString("token_type", "Bearer")
            require(type.equals("Bearer", true) && token.length in 1..4096 && !token.any(Char::isWhitespace))
            val expiry = response.optLong("expires_in", 0).coerceIn(0, 31536000)
            return JSONObject().put("kind", "oauth").put("value", token)
                .put("expires_at", if (expiry == 0L) 0L else System.currentTimeMillis() + expiry * 1000)
                .put("refresh", response.optString("refresh_token", "").take(4096))
        } finally { conn.disconnect() }
    }
}
