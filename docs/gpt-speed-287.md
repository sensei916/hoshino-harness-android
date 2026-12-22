# 287 GPT 模型操作速度深度适配说明（`0.3.2-m3.6-visible.4`）

## 目标与红线

在 **100% 保持 286 自由度与无审批默认**（不新增任何审批门、确认弹窗或跨 App 限制，仅保留用户主动 Stop / 手动接管）且 **不 fork/修改 `@deepseek-ai/dsh`** 的前提下，系统性消除 GPT-5.x / GPT-6.x 驱动手机 Agent 的端到端延迟瓶颈。

## 关键改动一览

### 1. 提示词与工具面（首步命中 + 降低首 Token 延迟）
- **首步操控提示词修复**（`plugins/android-phone/index.ts`、`steps.ts`）：`main.ts` 启用 `includeRuntimeContext: false` 后，`required: false` 的 `PHONE_PROMPT` / `NO_APPROVAL_PHONE_PROMPT` 在 286 中被静默丢弃。287 改为 `required: true`，并通过 `agent/pre-step` 在回合边界（`step === 1`）锁存手机任务会话：首步即下发精简批处理 / 免冗余 `phone_observe` / 零中间旁白规则，回合内不再变更前缀，闲聊零额外开销。
- **工具快照与粘性**（`plugins/hoshino-stability/unified.ts`、`index.ts`）：`groups.device` 补全 `phone_list_apps`、`phone_extract`、`phone_find`、`phone_collect`、`phone_finish`，并扩展中英文 App 触发词；已进入 `device` 模式的会话，后续短指令（如“搜索张三”“点第二个”）保持 `device` 工具集不抖动。
- **Schema 与回执压缩**（`plugins/android-phone/index.ts`、`steps.ts`）：精简重复嵌套参数描述，EV3 `phone` 工具 Schema 由 24,592 字符降至 21,953 字符（`-10.7%`）；`render()` 剥离 null 与逐步骤 `ms` 细节（4 步批处理输出 `-51.2%`）；只读手机工具与 `discover_tools` 声明 `isConcurrencySafe: () => true`。

### 2. GPT 协议与推理深度适配（`plugins/android-api/gpt-fast.ts`、`hosted-search.ts`）
- **分步推理降档**：规划步（用户消息后的第 1 步）与纠错步（出错/无变化/树盲/需接管）维持用户原推理档；干净的机械续步自动降至 `low` 并去掉 `summary: "auto"`，连续 12 轮自动回升防隧道视野。可通过 `stability` 工具的 `gptFast` 配置随时调整或关闭。
- **Phone-only 跳过托管搜索**：当工具面仅含手机工具且不含 `web_search`（且非强制 `mode: "on"`）时，跳过 OpenAI 托管 `web_search` / `web_search_options` 注入与探测。
- **Responses `previous_response_id` 增量链**：在非 ChatGPT 套餐的 Responses 通道上为手机多步循环启用 `store: true` + `previous_response_id` 增量传输，且在 `response.completed` 帧到达时立即记录（防止 SDK 提前结束流漏记）。10 步任务线上上传字节减少约 66%；遇中转站拒绝（400/404/422/5xx 或流内失败）自动无损回退无状态全量请求并对该路由记住降级。
- **Chat 中转站 `prompt_cache_key`**：为未带缓存键的 OpenAI 兼容 GPT 路由自动附加确定性 `prompt_cache_key`，若中转站报 400/422 自动移除并学习跳过。
- **视觉 `detail` 确定性分级**：当同一工具输出已含丰富原生 UI 树（`actionable_nodes >= 3` 且非 OCR / 非局部 crop）时，图片自动标 `detail: "low"`（85 tokens），稀疏屏与局部裁剪保持高清晰度 `auto`。

### 3. 上下文缓存与观测载荷（Node + Android）
- **缓存对齐淘汰与历史折叠**（`plugins/hoshino-stability/core.ts`、`index.ts`）：图片滑动窗口改为步长对齐淘汰（`shapeImagesCacheAligned`），10 步视觉前缀缓存命中率由 `11.1%` 升至 `55.6%`；长手机任务按 4 步 epoch 折叠过期屏幕树（`compactPhoneHistory`），保留数据读取工具结果与错误信息。
- **GPT 视觉瓦片对齐与无变化跳图**（`PhoneSpeed.kt`、`VisualDelta.kt`、`PhoneController.kt`、`DshHarnessClient.kt`）：
  - `ShotScale.MAX_LONG` 由 `1280` 调整为 `1024`（1080×2400 缩放为 461×1024 = 2 个 512×512 瓦片，GPT 视觉 token `1,105 → 425`、`-61.5%`，JPEG 体积 `-30.2%`）。
  - `PhoneController.screenshot` 复用匹配 `observation_id` 的已有快照避免 `phone_view` 二次读屏/OCR；帧序号或 32×18 瓦片无变化时直接返回 `unchanged_image: true`（0 字节、0 视觉 token）。
  - `app_screenshot` 改为单次内存缩放 + JPEG 72，消除临时文件与二次 JPEG 90 重压。

### 4. 本地步循环与连接复用（Android + Node）
- **`StepRunner` 本地快路**（`StepRunner.kt`、`AndroidPhoneScreen.kt`、`LaunchReady.kt`）：自由模式下首步为 `open_app` 时跳过空白虚拟屏预读；`open_app` 已由 `LaunchReady` 确认可交互后跳过重复 `ChangeWait`（省 250–350 ms）；多步批处理中若下一步存在当前屏尚不存在的新目标（`resource_id` / `target` / 聚焦输入框），事件唤醒命中即早返；聚焦/输入读回与启动放置轮询间隔由 `50/150/100 ms` 收紧至 `20/50/50 ms`。
- **HTTP Keep-Alive**（`node-host/src/main.ts`）：将 undici 全局连接池空闲保活由默认 4 s 提升至 55 s（保留代理配置并强制 `127.0.0.1/localhost/::1` 直连），避免每次 4–6 s 手机批处理后重做 TCP+TLS 握手。
