package app.hoshino.harness.ui.chat

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.hoshino.harness.BuildConfig
import app.hoshino.harness.ui.workbench.M4Note
import org.json.JSONObject

/** Version labels are rendered from the installed client and live host separately. */
internal data class CurrentRuntime(
    val name: String,
    val version: String,
    val build: Int,
    val dsh: String,
    val codex: String,
    val node: String,
    val kernel: String,
    val matches: Boolean,
    val verifiedSource: Boolean,
    val embedded: Boolean,
    val last: String?,
) {
    companion object {
        fun read(
            payload: JSONObject,
            clientVersion: String = BuildConfig.VERSION_NAME,
            clientBuild: Int = BuildConfig.VERSION_CODE,
            clientPackage: String = BuildConfig.APPLICATION_ID,
        ): CurrentRuntime? {
            val data = payload.optJSONObject("runtime") ?: return null
            val app = data.optJSONObject("native")
            val name = data.optString("release").takeIf { it.matches(Regex("M[0-9]+(\\.[0-9]+)?")) } ?: return null
            val version = data.optString("appVersion")
            val build = data.optInt("build")
            val kernel = app?.optString("kernelSha256").orEmpty()
            val match = data.optString("source") == "matched" && build == clientBuild &&
                version == clientVersion && app != null && app.optString("packageId") == clientPackage &&
                app.optInt("build") == build && app.optString("version") == version &&
                kernel.matches(Regex("[a-f0-9]{64}"))
            val last = when (payload.optJSONObject("last")?.optString("core")) {
                "dsh" -> "DSH"
                "codex" -> "Codex"
                else -> null
            }
            return CurrentRuntime(name, version, build, data.optString("dshVersion"), data.optString("codexVersion"),
                data.optString("nodeVersion"), kernel, match, app != null, payload.optBoolean("embedded"), last)
        }
    }
}

@Composable
internal fun CurrentRuntimeDialog(
    current: CurrentRuntime?,
    online: Boolean,
    refresh: () -> Unit,
    close: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = close,
        title = { Text("运行环境") },
        text = {
            SelectionContainer {
                Column(
                    modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(9.dp),
                ) {
                    Text("已安装  " + BuildConfig.VERSION_NAME + " · Build " + BuildConfig.VERSION_CODE,
                        fontWeight = FontWeight.SemiBold)
                    M4Note(BuildConfig.APPLICATION_ID)
                    HorizontalDivider()
                    if (online && current != null) {
                        Text("当前内核  ${current.name} · Build ${current.build}", fontWeight = FontWeight.Bold)
                        Text(when {
                            current.matches -> "应用与内核版本一致"
                            !current.verifiedSource -> "仅收到内核版本，尚未核对安装包"
                            else -> "版本未匹配，请重启应用后重查"
                        })
                        M4Note("DSH  ${current.dsh}\nNode.js  ${current.node}\n内置 Codex  ${current.codex}" +
                            if (current.embedded) " · 已启用" else " · 当前不可用")
                        current.last?.let { M4Note("最近一次执行    $it") }
                        if (current.kernel.length == 64) M4Note("内核 SHA-256\n${current.kernel}")
                    } else {
                        Text(if (online) "正在等待内核返回版本" else "内核尚未连接，请稍后刷新")
                    }
                    HorizontalDivider()
                    M4Note("旧对话继续使用当前内核。历史消息和自定义源码副本会保留原文，不能用来判断运行版本。")
                }
            }
        },
        confirmButton = { TextButton(close) { Text("关闭") } },
        dismissButton = { TextButton(refresh, enabled = online) { Text("刷新") } },
    )
}
