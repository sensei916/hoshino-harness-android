# 288 全模型协议级快速层适配说明（`0.3.2-m3.6-visible.5`）

## 目标与红线

在 **100% 保持 286/287 自由度与无审批（`none`）默认模式**（不新增任何审批门、确认弹窗或跨 App 限制，仅保留用户主动 Stop / 手动接管）且 **不 fork/修改上游 `@deepseek-ai/dsh`** 的前提下，将 287 的 GPT 专属快速层升级为**去名字依赖的全模型协议级快速层**，覆盖 Responses、Chat Completions、Anthropic Messages、Gemini Native 以及任意自定义中转站（任意 `base_url` + 任意模型别名）。

## 关键改动一览

### 1. 去名字依赖：协议优先 + 响应观测 + 路由级能力学习（`plugins/android-api/model-fast.ts`）
- **不再用 `^(gpt-|o[1-9])` 正则作唯一触发条件**：改为按路由协议（`chatgpt` / `responses` / `chat` / `anthropic` / `gemini-native`）+ 线缆请求字段 + 响应流实时观测（`reasoning_content` / `reasoning` / `reasoning_tokens` / `thought` / `thoughtsTokenCount`）+ 400/422 学习降级触发快速层。名字正则至多作探测候选排序的初始提示。
- **按路由记住能力与降级**（内存 LRU，按 `origin + pathname + model` 隔离，不落盘、不写密钥）：中转站首次拒绝某字段（如 `prompt_cache_key`、`cache_control`、`detail`、`temperature`、`thinking`、`enable_thinking`、`reasoning_effort`、`mediaResolution`、`previous_response_id`）时自动删字段/回退并重试，记住该路由能力，后续请求 1 RTT 直达。
- **保留向后兼容**：`plugins/android-api/gpt-fast.ts` 完整 re-export `model-fast.ts`，已有 `stability.json` 与 `androidGptFast` 接口平滑升级。

### 2. 非 GPT 专属快速层
- **Anthropic Messages（官方 + 第三方中转/别名）**：
  - **`cache_control` 前缀缓存**（`applyAnthropicCacheBreakpoints` + `anthropic-compat.ts`）：不再对非 `api.anthropic.com` 中转站一刀切剥离工具 `cache_control`；自动整理 ≤4 个最优断点（`tools[last]` + `system[last]` + 上轮 `user` 精确命中锚点 + 本轮 `messages[last]`），第三方中转省略 `ttl` 仅发 `{ type: "ephemeral" }`；遇中转 400/422 拒收自动剥离全部 `cache_control` 重试并记住。
  - **机械步 thinking 预算分档**（`adaptModelReasoning('anthropic')`）：规划步（Step 1）与纠错步（出错/无变化/树盲/稀疏图/需接管/连续 12 轮）保留完整用户预算；干净机械续步对 adaptive 模式降 `output_config.effort → low`，对预算模式当本轮已有签名 `thinking` 块时降至最小合法预算 `1024`（保持签名链连续，避免纠错步触发 Anthropic 400），本轮无 `thinking` 块时直接设为 `disabled`。
- **Gemini Native（官方 + 自定义中转/别名，`plugins/android-api/gemini-fetch.ts`）**：
  - **`thinkingBudget` / `thinkingLevel` 分档**：规划步与纠错步保留原预算/等级；干净机械续步对明确非 lite 的 2.5 Pro/Flash 降至 `256`、对未知别名/flash-lite 降至通用安全下限 `512`（遇 400 自动升档至 `512` 或还原并记住），Gemini 3/4 `thinkingLevel` 由 `HIGH`/`MEDIUM` 降至 `LOW`；未声明 `thinkingConfig` 的未知别名若首步流式响应观测到 `thought` / `thoughtsTokenCount > 0`，续步自动探测 `thinkingBudget: 512`。
  - **隐式缓存前缀对齐**（`alignGeminiImplicitCachePrefix` + `hoshino-stability`）：从 `systemInstruction` 剥离易变 `DELEGATION_HINT` / 时间戳行，并将动态时间快照排在静态上下文之后（静态前置、动态后置）；全协议启用 `shapeImagesCacheAligned` 与 `compactPhoneHistory`。
  - **视觉分辨率分级**：当请求内所有实时 `inlineData` 截图均附带丰富原生 UI 树时，自动设 `generationConfig.mediaResolution = "MEDIA_RESOLUTION_LOW"`（400 自动剥离重试并记住）。
- **OpenAI 兼容国产模型（DeepSeek / Qwen / GLM 等）与任意中转别名**：
  - 显式字段自动降档：`reasoning_effort → low`、`enable_thinking: true → false`、`thinking: { type: "enabled" } → { type: "disabled" }`（DeepSeek 组合拒收禁用时自动保留 `thinking: enabled` + `reasoning_effort: low`）、`chat_template_kwargs.enable_thinking → false`、`thinking_budget → 512`。
  - **无元数据别名探测式适配**：`transformChat` 零额外解析观测 `reasoning_content` / `reasoning` / `reasoning_tokens`，续步乐观探测 `thinking` / `enable_thinking` / `reasoning_effort`；400 拒收立刻切换下一候选并记住，若某候选 200 但仍输出大量推理（静默忽略）则下一步自动顺延至下一候选，命中即锁定。
  - 修复 `gradeImageDetail` 对 `pi-ai` Chat Completions 真实线缆结构（`role: "tool"` 后紧跟 `role: "user"` `"Attached image(s) from tool result:"` 载体消息）的识别，并去除 `isGptModel` 限制。

### 3. 全模型通用增强（Node + Android）
- **缓存对齐淘汰与易变提示锚定**（`plugins/hoshino-stability/index.ts`）：`shapeImagesCacheAligned` 扩至所有模型与协议（非 GPT 10 步视觉循环前缀命中率 `11.1% → 55.6%`）；`splitVolatileSystemHint` 扩至 `anthropic` / `gemini-native` 并修复续步锚点位置，绝不破坏 `role: tool` 尾消息；`gemini-native` 别名默认启用严格 Schema 与角色交替；`anthropic` / `gemini-native` 别名按协议默认开启视觉输入。
- **Android 侧辅助图尺寸分级**（`PhoneSpeed.kt`、`PhoneController.kt`）：当同一快照已含丰富原生 UI 树（`actionable_nodes >= 3` 且非 OCR / 非局部裁剪）时，辅助截图按 `ShotScale.MAX_LONG_AUX = 768` 编码（1080×2400 → `346×768`：JPEG `-29.8%` vs 1024 / `-50.4%` vs 286，Claude 视觉 token `-43.7%`，Gemini 768² 瓦片 `2 → 1` / `-50.0%`，Qwen-VL/GLM-V 28² patch `-42.1%`）；稀疏屏/OCR/裁剪/纯截屏仍保持 `1024`。
