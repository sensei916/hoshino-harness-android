package app.hoshino.harness.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelUnavailableTest {
    private val generic = "内核拒绝请求：Select an available model before sending a message."
    private val facts = ModelUnavailable.Facts(modelName = "GPT-6.2-Sol", providerName = "我的中转")

    private fun noRawEnglish(text: String) = assertFalse(text, text.contains("Select an available model") || text.contains("内核拒绝请求"))

    @Test fun reasonFromHoshinoIsShownAsIs() {
        val text = ModelUnavailable.message("内核拒绝请求：连不上 ChatGPT 授权服务，请检查网络后重试", facts.copy(chatGpt = true))
        assertTrue(text.startsWith("「GPT-6.2-Sol」现在用不了：连不上 ChatGPT 授权服务，请检查网络后重试。"))
        assertTrue(text.contains("模型名换一个模型"))
        noRawEnglish(text)
    }

    @Test fun genericKernelAnswerBecomesAPointedHint() {
        assertTrue(ModelUnavailable.message(generic, facts.copy(providerEnabled = false)).contains("服务商「我的中转」已停用"))
        assertTrue(ModelUnavailable.message(generic, facts.copy(hasKey = false)).contains("还没有保存 API Key。请到 设置 → 模型 → 我的中转 填写"))
        assertTrue(ModelUnavailable.message(generic, facts.copy(chatGpt = true, chatGptSignedIn = false)).contains("ChatGPT 还没有登录或登录已失效"))
        assertTrue(ModelUnavailable.message(generic, facts.copy(chatGpt = true, proxySet = true)).contains("设置 → 网络与代理 里的代理"))
        val fallback = ModelUnavailable.message(generic, facts)
        assertTrue(fallback.contains("检查 API Key、地址和模型名"))
        for (f in listOf(facts, facts.copy(hasKey = false), facts.copy(chatGpt = true))) noRawEnglish(ModelUnavailable.message(generic, f))
    }

    @Test fun unusableKeyIsNamedWithoutTheEnglishText() {
        val text = ModelUnavailable.message("内核拒绝请求：llm-pi-ai: the API key resolved from KEY_X contains characters no HTTP header can carry", facts)
        assertTrue(text.contains("保存的 API Key 不能用"))
        assertFalse(text.contains("llm-pi-ai"))
    }

    @Test fun longEnoughForTheFullErrorDialog() {
        assertTrue(app.hoshino.harness.ui.chat.ChatErrors.isFullError(ModelUnavailable.message(generic, facts)))
    }
}
