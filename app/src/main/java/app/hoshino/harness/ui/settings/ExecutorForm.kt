package app.hoshino.harness.ui.settings

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import org.json.JSONObject
import java.net.URI

/** 设置页文案与输入检查（纯函数，单测覆盖）。 */
internal object ExecutorForm {
    private val LOOPBACK_HOSTS = setOf("127.0.0.1", "localhost", "::1", "[::1]")

    fun addressProblem(value: String): String? {
        val v = value.trim()
        if (v.isEmpty()) return "请填写地址"
        if (Regex("^wss?://\\S+$").matches(v)) {
            val uri = runCatching { URI(v) }.getOrNull() ?: return "WebSocket 地址格式无效"
            if (uri.userInfo != null || uri.query != null || uri.fragment != null) {
                return "地址不能包含凭据、查询参数或片段"
            }
            return null
        }
        if (Regex("^/\\S+$").matches(v)) {
            if (v.split('/').any { it == ".." }) return "本机路径不能包含 .."
            return null
        }
        return "填写电脑上的 ws://地址:端口（或 wss://），或本机程序的完整路径（以 / 开头）"
    }

    fun isLoopbackWs(value: String): Boolean {
        val v = value.trim()
        if (!v.startsWith("ws://")) return false
        val uri = runCatching { URI(v) }.getOrNull() ?: return false
        return uri.userInfo == null && uri.query == null && uri.fragment == null &&
            uri.host?.lowercase() in LOOPBACK_HOSTS
    }

    fun supportsBearerToken(value: String): Boolean {
        val v = value.trim()
        return v.startsWith("wss://") || isLoopbackWs(v)
    }

    fun bModeAddressNote(value: String): String? {
        val v = value.trim()
        if (v.isEmpty() || addressProblem(v) != null) return null
        return when {
            v.startsWith("/") -> "本机程序（stdio）：符合 B 模式传输门禁"
            isLoopbackWs(v) -> "本机回环 WebSocket：符合 B 模式传输门禁（支持 adb reverse / 本机守护）"
            v.startsWith("wss://") -> "加密远端 WebSocket：配置 Keystore 令牌后符合 B 模式传输门禁"
            else -> "明文远端 ws:// 仅限可选委派；B 模式远端连接必须使用 wss:// + 独立令牌"
        }
    }

    fun hashProblem(value: String): String? =
        if (Regex("^(sha256[:=])?[0-9a-fA-F]{64}$").matches(value.trim())) null else "校验值应为 64 位十六进制（SHA-256）"

    fun urlProblem(value: String): String? {
        val v = value.trim()
        return if (v.startsWith("https://") || Regex("^http://(127\\.0\\.0\\.1|localhost)([:/].*)?$").matches(v)) null else "下载地址需要以 https:// 开头"
    }

    fun connectionLabel(status: JSONObject?): String = when {
        status == null -> "读取中…"
        status.optBoolean("connected") -> "已连接"
        status.optString("endpoint").isBlank() || status.isNull("endpoint") -> "未设置地址"
        else -> "未连接"
    }

    fun bGateBadge(status: JSONObject?): String = when {
        status == null -> "读取中…"
        status.optBoolean("available") -> {
            val ver = status.optJSONObject("probe")?.optString("serverVersion").orEmpty()
            if (ver.isNotBlank()) "已通过 6 项门禁 · $ver" else "已通过 6 项门禁"
        }
        status.optJSONObject("probe")?.optBoolean("ok") == false -> "未通过门禁"
        status.optBoolean("canAutoProbe") -> "已就绪（开启时自动校验 6 项门禁）"
        status.optString("endpoint").isBlank() || status.isNull("endpoint") -> "未配置地址"
        status.optBoolean("requiresToken") && !status.optBoolean("hasToken") -> "缺少 Keystore 访问令牌"
        else -> "未通过门禁"
    }

    fun inputChanged(status: JSONObject?, address: String, bearer: String): Boolean =
        bearer.isNotBlank() || address.trim() != (status?.takeUnless { it.isNull("endpoint") }?.optString("endpoint") ?: "")

    fun canProbeInput(address: String, bearer: String): Boolean =
        addressProblem(address) == null && (address.trim().startsWith("/") || isLoopbackWs(address) ||
            address.trim().startsWith("wss://") && bearer.isNotBlank())

    fun canToggleB(status: JSONObject?, hasSession: Boolean, currentDriver: String?): Boolean =
        hasSession && (currentDriver == "B" || status?.optBoolean("available") == true || status?.optBoolean("canAutoProbe") == true)

    fun canToggleDefaultB(status: JSONObject?): Boolean =
        status?.optString("defaultDriver") == "B" || status?.optBoolean("available") == true || status?.optBoolean("canAutoProbe") == true
}

internal class ExecutorRefreshOrder {
    private var latest = 0L
    fun begin(): Long = ++latest
    fun current(request: Long) = request == latest
}
