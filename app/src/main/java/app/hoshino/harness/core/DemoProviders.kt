package app.hoshino.harness.core

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.update

internal suspend fun DemoClientState.upsertProvider(provider: Provider) {
    _providers.update { list ->
        if (list.any { it.id == provider.id }) list.map { if (it.id == provider.id) provider else it } else list + provider
    }
    // 首个模型自动成为主对话模型
    val r = _routing.value
    val first = provider.models.firstOrNull()
    if (r.main == null && first != null) {
        val ref = ModelRef(provider.id, first.id)
        _routing.value = ModelRouting(ref, ref, ref, provider.models.firstOrNull { it.vision }?.let { ModelRef(provider.id, it.id) })
    }
}

internal suspend fun DemoClientState.deleteProvider(providerId: String) {
    _providers.update { list -> list.filterNot { it.id == providerId } }
    _routing.update { r ->
        fun ModelRef?.keep() = if (this?.providerId == providerId) null else this
        ModelRouting(r.main.keep(), r.subagent.keep(), r.compact.keep(), r.vision.keep())
    }
}

internal suspend fun DemoClientState.setProviderEnabled(providerId: String, enabled: Boolean) =
    _providers.update { list -> list.map { if (it.id == providerId) it.copy(enabled = enabled) else it } }

internal suspend fun DemoClientState.testProvider(provider: Provider): Result<String> {
    delay(900)
    return if (provider.baseUrl.isBlank()) Result.failure<String>(IllegalArgumentException("Base URL 不能为空"))
    else if (provider.apiKey.isBlank() && provider.catalogId != "ollama") Result.failure<String>(IllegalArgumentException("缺少 API Key"))
    else Result.success("连接成功 · 延迟 ${180 + provider.name.length * 7} ms（模拟）")
}

internal suspend fun DemoClientState.fetchModels(provider: Provider): List<ModelInfo> {
    delay(800)
    fun m(id: String, name: String, ctx: Int, out: Int, vision: Boolean, reasoning: Boolean, e: ReasoningEffort) =
        ModelInfo(id, name, ctx, out, vision, reasoning, e)
    return when (provider.catalogId) {
        "anthropic" -> listOf(
            m("claude-sonnet-4-5", "Claude Sonnet 4.5", 200_000, 64_000, true, true, ReasoningEffort.Medium),
            m("claude-opus-4-1", "Claude Opus 4.1", 200_000, 32_000, true, true, ReasoningEffort.High),
            m("claude-haiku-4-5", "Claude Haiku 4.5", 200_000, 64_000, true, true, ReasoningEffort.Off),
        )
        "openai" -> listOf(
            m("gpt-5", "GPT-5", 400_000, 128_000, true, true, ReasoningEffort.Medium),
            m("gpt-5-mini", "GPT-5 mini", 400_000, 128_000, true, true, ReasoningEffort.Low),
        )
        "deepseek" -> listOf(
            m("deepseek-chat", "deepseek-chat", 128_000, 8_000, false, false, ReasoningEffort.Off),
            m("deepseek-reasoner", "deepseek-reasoner", 128_000, 64_000, false, true, ReasoningEffort.High),
        )
        "gemini" -> listOf(m("gemini-2.5-pro", "Gemini 2.5 Pro", 1_000_000, 64_000, true, true, ReasoningEffort.Medium))
        "moonshot" -> listOf(m("kimi-k2", "Kimi K2", 128_000, 16_000, false, false, ReasoningEffort.Off))
        "zhipu" -> listOf(m("glm-4.6", "GLM-4.6", 200_000, 128_000, false, true, ReasoningEffort.Medium))
        "ollama" -> listOf(m("qwen3:8b", "Qwen3 8B（本地）", 32_000, 8_000, false, true, ReasoningEffort.Low))
        else -> listOf(m("model-a", "Model A", 128_000, 8_000, false, false, ReasoningEffort.Off))
    }
}

internal suspend fun DemoClientState.setRouting(routing: ModelRouting) {
    _routing.value = routing
}

internal suspend fun DemoClientState.upsertPreset(preset: AgentPreset) = _presets.update { list ->
    if (list.any { it.id == preset.id }) list.map { if (it.id == preset.id) preset else it } else list + preset
}

internal suspend fun DemoClientState.deletePreset(presetId: String) = _presets.update { list -> list.filterNot { it.id == presetId && !it.builtIn } }
