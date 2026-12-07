package app.hoshino.harness.core

/**
 * People-facing text for the kernel's `session/model-unavailable` (m3.5-beta.3).
 *
 * DSH (`dsh-api-session-controller`, `requireModel` → `modelAvailable`) answers "Select an available model before sending a
 * message." whenever the selected route is not registered or its adapter lists no models. pi-ai lists no models for a
 * route whose credential resolves empty, so a provider whose key is missing — or whose ChatGPT token could not be
 * refreshed — looked like "no model selected" although the picker showed one. The kernel now raises the real reason when
 * Android knows it (plugins/android-credentials); this turns either answer into one Chinese sentence that says where to
 * look, never the raw English.
 */
object ModelUnavailable {
    const val CODE = "session/model-unavailable"

    /** What the app itself can see about the selected model, used when the kernel gave no specific reason. */
    data class Facts(
        val modelName: String,
        val providerName: String,
        val providerEnabled: Boolean = true,
        val hasKey: Boolean = true,
        val chatGpt: Boolean = false,
        val chatGptSignedIn: Boolean = true,
        val proxySet: Boolean = false,
    )

    private val han = Regex("\\p{IsHan}")

    fun message(raw: String?, facts: Facts): String {
        val reason = raw.orEmpty().removePrefix("内核拒绝请求：").trim()
        val head = "「${facts.modelName}」现在用不了"
        val where = "设置 → 模型 → ${facts.providerName}"
        // A reason worded in Chinese came from Hoshino itself (sign-in, token service, missing key): show it as is.
        if (han.containsMatchIn(reason)) return "$head：${reason.trimEnd('。')}。也可以点输入框上方的模型名换一个模型。"
        return when {
            !facts.providerEnabled -> "$head：服务商「${facts.providerName}」已停用。请到 $where 打开它，或点输入框上方的模型名换一个模型。"
            facts.chatGpt && !facts.chatGptSignedIn -> "$head：ChatGPT 还没有登录或登录已失效。请到 $where 重新登录，或换一个模型。"
            !facts.chatGpt && !facts.hasKey -> "$head：服务商「${facts.providerName}」还没有保存 API Key。请到 $where 填写，或换一个模型。"
            Regex("api key.*(blank|characters)", RegexOption.IGNORE_CASE).containsMatchIn(reason) ->
                "$head：保存的 API Key 不能用（为空或含有无法发送的字符）。请到 $where 重新粘贴密钥。"
            facts.chatGpt -> "$head：没能取得 ChatGPT 的登录凭据。请检查网络${if (facts.proxySet) "与 设置 → 网络与代理 里的代理" else "（需要时在 设置 → 网络与代理 填写代理）"}，或到 $where 重新登录。"
            else -> "$head：内核里没有找到这个模型的可用配置。请到 $where 检查 API Key、地址和模型名后保存一次，或点输入框上方的模型名换一个模型。"
        }
    }
}
