package app.hoshino.harness.core

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.json.JSONObject
import java.util.UUID

// An empty version reads the pre-296 slot. Published slots are immutable, including during a lost RPC reply.
internal fun executorSlot(ref: String, version: String): String {
    if (version.isEmpty()) return ref
    require(version.matches(Regex("[A-F0-9]{32}")))
    return "${ref}_$version"
}

internal suspend fun configureExecutorCredential(
    ref: String, bearer: String, clear: Boolean, read: (String) -> String?, write: (String, String) -> Unit,
    remove: (String) -> Unit, configure: suspend (String?) -> JSONObject,
): JSONObject {
    if (bearer.isBlank() && !clear) return configure(null)
    require(bearer.none { it.isWhitespace() }) { "访问令牌不能包含空白字符" }
    val version = if (bearer.isEmpty()) "clear" else java.util.UUID.randomUUID().toString().replace("-", "").uppercase()
    if (version != "clear") {
        val slot = executorSlot(ref, version)
        write(slot, bearer)
        check(read(slot) == bearer) { "访问令牌存储更新失败" }
    }
    // The host rename commits address, version and gate together. A timeout can mean either outcome.
    val reply = configure(version)
    check(reply.optString("credentialVersion") == version) { "执行器配置版本未确认，请刷新状态" }
    val old = reply.getString("previousVersion")
    if (old != "clear" && old != version) remove(executorSlot(ref, old))
    return reply
}
