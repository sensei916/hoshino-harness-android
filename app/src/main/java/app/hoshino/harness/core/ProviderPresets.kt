package app.hoshino.harness.core

private fun compatible(id: String, name: String, endpoint: String) =
    CatalogProvider(id, name, ProviderProtocol.OpenAICompatible, endpoint)

/** Endpoint templates only. Keys and enabled models are supplied by the device owner. */
internal val providerPresets = listOf(
    CatalogProvider("anthropic", "Anthropic", ProviderProtocol.Anthropic, "https://api.anthropic.com"),
    compatible("openai", "OpenAI", "https://api.openai.com/v1"),
    compatible("deepseek", "DeepSeek", "https://api.deepseek.com/v1"),
    compatible("openrouter", "OpenRouter", "https://openrouter.ai/api/v1"),
    CatalogProvider("gemini-native", "Google Gemini（原生）", ProviderProtocol.GeminiNative, dev.hoshino.bridge.GEMINI_NATIVE_URL),
    compatible("gemini", "Google Gemini", "https://generativelanguage.googleapis.com/v1beta/openai"),
    compatible("qwen-cn", "阿里云百炼", "https://dashscope.aliyuncs.com/compatible-mode/v1"),
    compatible("qwen-sg", "Qwen Model Studio (Singapore)", "https://dashscope-intl.aliyuncs.com/compatible-mode/v1"),
    compatible("moonshot", "Kimi", "https://api.moonshot.cn/v1"),
    compatible("zhipu", "智谱 GLM", "https://open.bigmodel.cn/api/paas/v4"),
    compatible("siliconflow", "硅基流动", "https://api.siliconflow.cn/v1"),
    compatible("ark", "火山方舟", "https://ark.cn-beijing.volces.com/api/v3"),
    compatible("xai", "xAI", "https://api.x.ai/v1"),
    compatible("groq", "Groq", "https://api.groq.com/openai/v1"),
    compatible("mistral", "Mistral", "https://api.mistral.ai/v1"),
    compatible("fireworks", "Fireworks AI", "https://api.fireworks.ai/inference/v1"),
    compatible("together", "Together AI", "https://api.together.xyz/v1"),
    compatible("cerebras", "Cerebras", "https://api.cerebras.ai/v1"),
    compatible("nvidia", "NVIDIA NIM", "https://integrate.api.nvidia.com/v1"),
    compatible("perplexity", "Perplexity", "https://api.perplexity.ai"),
    compatible("huggingface", "Hugging Face Inference Providers", "https://router.huggingface.co/v1"),
    compatible("sambanova", "SambaNova", "https://api.sambanova.ai/v1"),
    compatible("ollama", "Ollama", "http://127.0.0.1:11434/v1"),
    compatible("lmstudio", "LM Studio", "http://127.0.0.1:1234/v1"),
    compatible("llamacpp", "llama.cpp", "http://127.0.0.1:8080/v1"),
    compatible("custom", "自定义供应商", ""),
)
