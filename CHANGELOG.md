# 更新日志

## 0.4.0-m4.5 正式版（Build 299，2026-12-30）

[原版 APK](https://github.com/sensei916/hoshino-harness-android/releases/download/v0.4.0-m4.5/Hoshino-Harness-0.4.0-m4.5-arm64-v8a.apk) · [发布公告](docs/releases/M4.5-299-zh-CN.md) · [安装与升级](docs/m4.5.md)

与上一次 GitHub 正式发布的 Build 289 相比，本次主要变化如下。

- **虚拟屏支持离线中文语音。** 在全屏预览里点「语音」，可以说“返回上一级”“点击搜索”或“切换到二号屏”。语音模型随包提供，每次收音最多约 6 秒。重复步骤还能保存为[虚拟屏宏](docs/m45-phone.md)。
- **长任务能查进度。** 从聊天顶部进入「交付控制台 → 晨报」，查看步骤、失败原因和可打开的结果。恢复前请核对已经执行的操作，避免重复提交。
- **在一个工作台里看对话、文件和画面。** 手机底栏切换，宽屏可分栏。增加 SVG 预览、三维光照和线框、视频波形与帧位置检查。
- **同一项目可以沿用约定。** 支持按工作区查找本地笔记、按函数范围编辑代码、引用重复工具结果。启用笔记附加后，匹配内容可能发给当前模型。
- **内置两套运行工具。** Codex 0.180.0 与 DSH 0.4.0-rc.1 可以自动选择或手动切换。可选[电脑端工具](worker-cli/README.md)支持将部分渲染和测试交给可信设备。
- **版本信息更清楚。** 新建、恢复、分支和自定义角色会话使用当前运行环境。历史消息保留原文。请点聊天顶部 →「运行环境」核对 Build 299。

原版恢复使用正式发行证书，可对同包名、同签名的低版本发起覆盖更新。共存版只更新独立的 `dev.hoshino.app.m4`。升级前先备份。实体手机上的数据保留、息屏及麦克风表现仍待验证。

---

以下为历史构建记录，其中的签名和下载说明只适用于当时的版本。

## 0.4.0-m4.0（Build 298）

- M4 新旧会话统一从当前内核读取版本。双核菜单显示应用和内核的实际版本号。升级不会改写历史对话、模型设置或 DIY 源码副本。
- 继续使用 Build 297 的独立共存包名和测试签名。

## 0.4.0-m4.0（Build 297）

- 集成 DeepSeek Harness 0.4.0-rc.1、Codex 0.180.0 及本机工具。参见 docs/m4.md。

## 0.3.2-m3.6-visible.8（测试版，versionCode 291）

- [虚拟屏点按与光标](docs/virtual-tap-291.md)。统一点按、截图标注与预览坐标。小按钮可就近命中，显式坐标落在大容器内时保留原点。单步点击和长按支持 `resource_id`。
- 点击后核对界面变化和系统回执。无响应时在同一步内换用手势，满足条件才补长按。移动用小箭头，按下时短暂缩小变色，教学标注只保留空心圈。

## 0.3.2-m3.6-visible.7（测试版，versionCode 290）

- [修复模型切换时的输出预算溢出](docs/context-budget-290.md)。运行时自动限制过大的输出预留，小窗口同步缩减压缩余量。

## 0.3.2-m3.6-visible.6（测试版，versionCode 289）

- [修复多步工具调用回传 400](docs/reasoning-fix-289.md)。手机续步保持已有思考链，按工具调用 ID 分别恢复 Chat 别名的 `reasoning_content` 和 `reasoning`，保留原有屏幕树折叠和推理强度分档。

## 0.3.2-m3.6-visible.5（测试版，versionCode 288）

- **全模型协议级快速层适配（去名字依赖 + 非 GPT 专属提速，详见 [288 全模型适配说明](docs/all-model-adapt-288.md)）**：保持 286/287 自由度与无审批（`none`）默认不变、零修改上游 `@deepseek-ai/dsh`，将快速层从 GPT 名字正则升级为按协议与能力探测/学习驱动：
  - **去名字依赖与自定义中转全链路**：新增 `plugins/android-api/model-fast.ts`（`gpt-fast.ts` 保持兼容导出），按路由协议（`chatgpt` / `responses` / `chat` / `anthropic` / `gemini-native`）+ 响应流推理观测 + 路由级 400/422 学习降级触发快速层，自定义 `base_url` + 任意模型别名均可命中；遇中转拒收（`prompt_cache_key` / `cache_control` / `detail` / `temperature` / `thinking` / `enable_thinking` / `reasoning_effort` / `mediaResolution` / `previous_response_id`）自动删字段重试并记住，下次 1 RTT 直达。
  - **Anthropic 专属快速层**：第三方 Anthropic 中转不再一刀切剥离工具 `cache_control`（`anthropic-compat.ts`），统一规划 ≤4 个前缀缓存断点（`tools[last]` + `system[last]` + 上轮 `user` 锚点 + 本轮 `messages[last]`）并支持 400 剥离学习；干净机械续步对 adaptive 降 `output_config.effort → low`、对有签名思考链的预算模式降至 `1024`（防纠错步 400）、无思考块回合直接 `disabled`，规划步与纠错步保留原预算。
  - **Gemini 专属快速层（`plugins/android-api/gemini-fetch.ts`）**：干净机械续步将 `thinkingBudget` 降至 `256`（显式非 lite 2.5 Pro/Flash）或通用下限 `512`（别名/flash-lite，400 自动升档学习），`thinkingLevel` 降至 `LOW`，未声明 `thinkingConfig` 的别名若响应观测到 `thought`/`thoughtsTokenCount` 亦自动探测；`alignGeminiImplicitCachePrefix` 保障 `systemInstruction` 与多段用户消息“静态前置、动态后置”；全丰富树截图启用 `mediaResolution = MEDIA_RESOLUTION_LOW`（400 自动降级学习）。
  - **OpenAI 兼容国产模型与别名探测**：覆盖 DeepSeek（`thinking` + `reasoning_effort` 组合降档与部分拒收回退）、Qwen（`enable_thinking`）、GLM（`thinking`）、vLLM（`chat_template_kwargs`），对无元数据别名通过流式观测 `reasoning_content` / `reasoning_tokens` 自动探测 `thinking` / `enable_thinking` / `reasoning_effort` 并识别静默无效探测（200 仍重度推理时自动切换下一候选）。
  - **全模型通用补齐**：`shapeImagesCacheAligned` 扩至所有协议/模型（非 GPT 10 步视觉前缀缓存命中率 `11.1% → 55.6%`）；`splitVolatileSystemHint` 扩至 `anthropic`/`gemini-native` 并修复续步锚定；修复 Chat Completions 下 `pi-ai` 工具图载体消息的 `detail: "low"` 分级；Android 侧新增 `ShotScale.MAX_LONG_AUX = 768` 辅助图尺寸分级（富树场景 1080×2400 → `346×768`，Claude `-43.7%`、Gemini `-50.0%`、Qwen-VL `-42.1%` 视觉 token，稀疏/OCR/裁剪保持 `1024`）。

## 0.3.2-m3.6-visible.4（测试版，versionCode 287）

- **GPT 模型手机操作深度提速（全链路无限制化）**：在完全保持 286 无审批默认与跨 App 自由操作的前提下，定位并消除 GPT-5.x/6.x 驱动手机 Agent 的核心延迟瓶颈（详见 [287 GPT 提速说明](docs/gpt-speed-287.md)）：
  - **修复手机操控提示词被静默丢弃**：`main.ts` 关闭可选 runtime context 导致 286 中 `PHONE_PROMPT` / `NO_APPROVAL_PHONE_PROMPT` 未实际下发，现改为按回合边界（`agent/pre-step` step 1）触发 `required: true` 上下文，首步即注入批处理/免冗余 observe/零旁白指令，并保持回合内前缀缓存稳定；非手机闲聊零额外 token。
  - **工具目录与 Schema 精简**：扩展 `device` 初始工具快照覆盖完整手机读写/结束集，扩展中英文手机意图识别并在多轮手机任务中保持 `device` 模式粘性（避免中途 `discover_tools` 往返与缓存失效）；精简手机工具嵌套参数描述（EV3 `phone` schema `-2,639` 字符 / `-10.7%`）；只读手机工具标记 `isConcurrencySafe` 支持并行调用；`render()` 剥离 null 与逐步骤 `ms` 细节（4 步批输出 `-51.2%`）。
  - **GPT 协议与推理分档（`plugins/android-api/gpt-fast.ts`）**：规划步与纠错步保留用户设定推理档，干净机械续步自动降至 `low` 并去掉 `summary: "auto"`；phone-only 工具组自动跳过 OpenAI 托管 `web_search` 注入与探测；Responses 通道启用 `previous_response_id` 增量链（在 `response.completed` 到达即记录，10 步线上上传字节 `-66.0%`，中转站拒收自动无损回退无状态）；OpenAI 兼容 GPT 中转站自动附加确定性 `prompt_cache_key`（400 自动学习回退）；带丰富原生 UI 树的截图自动降级为 `detail: "low"`（85 vision tokens）。
  - **上下文缓存对齐与历史折叠**：历史截图改用步长对齐淘汰（`shapeImagesCacheAligned`，10 步视觉前缀缓存命中率 `11.1% → 55.6%`）；长手机任务按 4 步 epoch 折叠旧屏幕树（`compactPhoneHistory`，保留提取/采集数据与错误）。
  - **Android 端图传与本地步循环提速**：`ShotScale.MAX_LONG` 由 `1280` 调至 `1024` 对齐 GPT 512×512 视觉瓦片（1080×2400 视觉 token `1,105 → 425`，`-61.5%`，JPEG 字节 `-30.2%`）；`PhoneController.screenshot` 复用 `observation_id` 对应快照免二次读屏/OCR，并在帧序号或 32×18 瓦片无变化时返回 `unchanged_image`（零图传）；`app_screenshot` 改为单次内存编码；`StepRunner` 跳过 `open_app` 前空白屏预读与 `LaunchReady` 后的重复 `ChangeWait`，并在多步批处理中引入下一目标前置条件命中即早返；收紧输入读回与启动就绪轮询粒度；Node 侧开启 55s HTTP Keep-Alive 连接复用（回环直连免代理）。

## 0.3.2-m3.6-visible.3（测试版，versionCode 286）

- **彻底放宽虚拟屏与审批限制**：恢复「无审批（`none`）」模式并设为默认（与 `danger-full-access` 对齐，含子 Agent 继承与 Android 侧自动兜底，仍可随时切回手动 / 规则 / 审批模型 / 自动），不再被 284/285 安全门覆盖。
- **跨 App 与后台自由操作默认放行**：移除 284/285 叠加的计划门控（`ControlArbiter` / `PlanGuard` / 强制前台可见预览）、敏感操作 3 秒逐次确认弹窗、单屏所有者互斥拦截、同 App 主屏让行拦截（`START_IN_USE_ON_MAIN` / `yieldToUser`）、不可逆检测与 `handsOnly` / `needs_user` 遇意外停批，以及触摸/语音/切会话导致的预览中断；恢复 `phone_launch_app`、`phone_back`、`phone_swipe`、`phone_long_press`、`phone_press_key`、`phone_wait`、`phone_find`、`phone_collect`、`display` 等完整工具能力与「移到手机主屏」接管按钮。
- **仅保留用户主动控制边界**：用户随时可在对话、小窗、全屏虚拟屏与悬浮球点击「停止」或「手动接管」，立刻中断并交还控制权。
- **保留 284/285 有效增强**：保留虚拟屏小鼠标光标与按压扩散环（`GuideScene` / `CursorTrack` / `GuideOverlay` / 悬浮球 `drawGuide`）、教学标注（`phone_annotate`，放宽支持 `ref`/`target`/`x,y`）、单次 JPEG 内存编码与 32×18 局部变化裁剪（`AppMedia.jpegBlock` / `VisualDelta`）、帧序号缓存（`AgentDisplay.FrameStamp` / `ocrCache`）及本机计时追踪（`PhoneTrace` / `realtime.py` / `MovingTargetActivity`）。详见[286 自由控制说明](docs/free-control-286.md)。

## 0.3.2-m3.6-visible.1（测试版，versionCode 284）

- 保留 Studio、群聊、对话与内核预热改动。新增可见虚拟屏单应用确认、停止、精确短计划、指针、局部截图和本机计时。详见[使用与回归说明](docs/visible-control-284.md)。

正式发布的 APK 可在 [Releases](https://github.com/sensei916/hoshino-harness-android/releases) 下载。0.2.1-m2.11 及之后使用同一签名证书（SHA-256 `6189d0fefa988eb5153bbd5557e68c4d06754ff2d482bbf2209f285fae3c4502`），可以直接覆盖升级。

## 0.3.2-m3.6-squad.1（群聊成员设置，versionCode 279）

- 群内每位成员均可在讨论中改称呼和头像。六款内置头像都采用简洁的 Dot 风格，也可从手机选图；只保留本地缩略图，不会将头像发给模型。
- 档位可固定或自动。自动按本轮分工和任务难度从模型支持的档里选择；不支持调档的模型仍可按服务商默认聊天。不为选档追加模型调用，不派额外代理。
- 改动不打断正在生成的回复，未开始的后续步骤使用新设置。已有群聊、成员身份和会话不重建；任务板能区分正在开场与等候开场的成员。

## 0.3.2-m3.5-beta.3（M3.5 测试版热修复，versionCode 255，2026-12-07）

签名不变，可覆盖升级。

- **修复「请求未完成 / Select an available model before sending a message.」**：模型选择器里明明有模型，发消息却被拒。原因是这个模型所在服务商的凭据没取到（ChatGPT 登录的令牌刷新连不上授权服务，或 API Key 没有保存），内核就当它「没有可用模型」，真正的原因被丢掉了。现在：ChatGPT 的登录、令牌刷新改走你在「设置 → 网络与代理」里填的代理（和内核一致）；令牌还没真正过期时，刷新暂时失败也继续用当前令牌；取不到凭据时直接说清楚是哪里的问题。
- **这类错误改成中文提示**：会说明是哪个模型、为什么用不了、该去「设置 → 模型 → 服务商」检查什么，或者点输入框上方的模型名换一个，不再显示英文原文。发送前若内核的模型配置落后于 App，会先自动重新载入一次。
- **一个服务商配置有问题，不再连累其它服务商**：只跳过有问题的那一个。
- **修复 AI 操作手机时「执行 N 步」全部失败（Supply one of steps, script or goal）**：有的模型会把没用到的可选参数都填成空字符串或 null。现在所有工具统一把可选参数里的空字符串、null、空数组当作「没填」，空的 resource_id 也不会再被当成点击目标。

## 0.3.2-m3.5-beta.2（M3.5 测试版，versionCode 254，2026-12-06）

测试版，签名不变，可覆盖升级。部分能力需要真机验证，见 [M3.5 测试版说明](docs/m3.5-beta.md)。

- **看门狗、审批策略、回合策略并入统一内核层**：三者改为经内核服务注册，位置和行为不变；`kernel_status` 里能看到它们各自挂在哪个时机、调用次数和出错次数。
- **非首屏模块按需加载**：长目标在第一次用到时才加载，子代理池和定时调度在首屏之后的空闲时间加载；AI 调用这些工具时会自动先加载。加载失败会如实报出原因，可以用 `kernel_activate` 重试，不再静默忽略。系统提示因此变短。
- **交付文件全屏查看**：对话里的文件卡新增「全屏」，图片和 PDF 可双指缩放、拖动、双击复位，文本铺满整屏。
- **外部执行器设置页**：设置 → 外部执行器，可以开关、填写电脑上的地址或本机程序路径、查看协议版本、测试连接；也可以从你填的下载地址取得程序，校验 SHA-256 一致后才启用，不一致直接删除。Hoshino 本身不附带任何执行器程序。AI 也能用 `external_executor` 的 test / download。

## 0.3.2-m3.5-beta.1（M3.5 测试版，versionCode 253，2026-12-06）

测试版，签名不变，可覆盖升级。部分能力需要真机验证，见 [M3.5 测试版说明](docs/m3.5-beta.md)。

- **统一内核层**：各项能力改为经同一个内核服务注册，工具调用前后、出错、压缩前、回合结束五个时机共用一套钩子。AI 可以用 `kernel_status` 查看六层的组件、文件、实时计数和开关，用 `kernel_switch` 开关单项能力。
- **思考过程不再丢**：Gemini 的思考签名、Claude 的思考签名、GPT 的加密推理、DeepSeek / GLM / Qwen / Ollama 的推理字段在多轮工具调用中原样带回；Claude 官方接口自动开启系统提示缓存。
- **长文件不怕截断**：新工具 `artifact` 先写草稿、分块追加、检查结构再一次性替换目标文件；回答被截断后从断点继续写，已经做过的上传等副作用不会重做。
- **渲染自检更全**：SVG 增加矩形、线条、多边形、文字越界检查；HTML 检查横向溢出、元素出屏、文字被裁、图片加载失败、空白页；渲染进程崩溃自动重建一次；可给模型一张压缩过的复核图（每份内容一次）。
- **并行更安全**：写文件的子任务可以拿到独立副本（`isolated_workspace`），合并前检查冲突；同一时间只有一个任务能操作虚拟屏；带操作键的步骤不会被重复执行。
- **启动缓存按版本隔离**：编译缓存按 App 版本、处理器架构和内核指纹分开存放，升级后不会读到旧缓存。
- **可选外部执行器**：可以连接你自己电脑上运行的 Codex App Server（默认关闭，需手动打开），审批弹窗和步骤进度与内置一致，每个回合留下可接续的交接记录。不随 App 打包，不经过任何服务器。

## 0.3.2-m3.5-dev.1（开发检查点，versionCode 252，2026-12-06）

- 修复 Responses 终态正文丢失。默认根据本轮工具回执补充摘要，支持用户单独请求解释。
- Agent 首轮按任务发送核心工具。工具发现遵守模式和权限边界。默认关闭额外的自动意图、结局和改写请求。
- 增加按精确模型上限调整输出预算、分类记录用量、版本绑定的精准补丁和命令回执。
- 增加浏览器会话、快照引用、事件等待和动作状态，以及面向独立 HTML／SVG 文件的离线预览。
- 并行子代理默认只读。可导出已有步骤、Git 版本和附件校验值，供其他代理接续。

M3.5 测试版发布条件和剩余项目见 [开发检查点](docs/m3.5-development.md)。

## 0.3.2-m3.4（稳定性修订版，versionCode 251，2026-12-06）

本版以改善非上游原因的报错为主：半截工具调用、工具定义不兼容、参数不被接受、上下文过大、工具卡死这类由本机或会话本身引起的错误，现在会在发请求前修好或自动恢复。服务商宕机、限流、额度不足等上游问题无法根除，只能按规则重试并用人话说明。全部在手机本机完成，签名沿用，可直接覆盖升级。

**发请求前自动修好**
- 中途停止、超时、断网留下的半截工具调用自动补上「上次执行已中断」，不再一错到底；孤立结果移除、被隔开的结果归位、重复调用 id 正确配对、空块和坏图片引用清理。
- 工具定义自动消毒：超长或非法工具名可逆改名、剔除不兼容字段、补全对象结构、联合类型降级、`$ref` 内联，第三方 MCP / 连接器的脏定义不再拖垮整个对话。
- 模型能力适配：不接受 temperature 的模型自动去掉该参数；纯文本模型的历史图片改成文字占位；服务商以 400 拒绝图片 / 参数 / 工具定义 / 角色顺序时自动学习并重试一次。

**出错时自己扛**
- 限流、过载、断流按 Retry-After 或指数退避加抖动自动重试（默认 3 次，可调），对话里显示「3 秒后自动重试（2/3）」；Key 无效、余额不足、模型名错误不再白白重试。
- 半截或格式错的工具参数端侧修复、字段类型纠正；工具分级硬超时；同一 MCP 服务器连续失败自动隔离 2 分钟。
- 请求最终失败时，已经生成的那部分回答保留在对话里。

**看得懂、救得回**
- 人话错误卡：一句原因 + 一键自愈（重试 / 压缩上下文并继续 / 去掉图片继续 / 去检查模型设置 / 修改后重发）+ 折叠的技术详情。
- 一键导出本机脱敏诊断报告（自动擦除 Key、Token、Cookie、邮箱、手机号，不上传）。

**上下文瘦身**
- 超大工具输出存到本机，只把摘要和路径交给模型；请求里只保留最近 2 张截图原图（可调）。

**消息操作（长按消息）**
- 删除这一轮、撤回、编辑后重新生成、重新生成；截断后历史不留孤儿工具调用。

AI 可通过 `stability` 工具查看与调整以上设置、导出诊断。详见 docs/m3.4-stability.md。

## 0.3.1-m3.3（versionCode 250，2026-12-05）

- 新增 `phone_location` 工具：定位（GPS / 网络，附精度与地址）、地址与坐标互查、两点距离与方位，以及光线、气压、计步、指南针等传感器单次读取；缺权限时自动补授权。国行系统的地址查询可能不可用，会如实报错。详见 docs/m3.3-phone-location.md。

## 0.3.0（M3 正式版，versionCode 249，2026-12-04）

M3 正式版，合入 GA 开发验收构建（0.3.0-m3-ga-dev.1）的全部能力与 0.3.0-m3-test.2 的 `phone_media`。签名沿用，可从 0.2.1-m2.11 及之后任一版本直接覆盖升级。

**人工接管与虚拟屏**
- 遇到登录、验证码或黑屏时，任务进入独立的「等待人工处理」状态，与主动接管区分；虚拟屏触摸和输入法保留，可在虚拟屏页或悬浮卡里直接操作，处理完一键交还 AI 续跑。
- 操作摘要默认隐藏原始指令，可在设置里打开调试步骤。

**MCP 原生画布与唤醒**
- MCP 工具图片与已注册资源接入原生画布，可在全屏、聊天小窗或悬浮卡里查看。
- 声明 `hoshino_viewport_input` 的服务支持点按、双击、长按（右键）、滚动、拖拽和文字输入，服务返回新帧即刷新；支持 `virtual_screen_push_frame`。
- 远程设备唤醒与休眠：Wake-on-LAN、HTTPS 钩子（可 HMAC 签名）、健康探测、并发唤醒合并、指数退避、首帧资源与空闲休眠；配置加密保存，AI 可用 `mcp_health` / `mcp_wake` / `mcp_sleep`。

**玩机工具**
- 应用组件：列出组件、检查敏感权限声明，修改前快照、修改后回读，可还原。
- 场景调优：按场景设置刷新率与动画缩放，一键还原。
- ART 预编译：按应用以指定模式强制编译（cmd package compile）。
- 端侧联网拦截：只把命中规则的应用纳入本机 VPN 并丢弃数据包，可分 Wi-Fi / 蜂窝，不设上游服务器。

**自定义连接器**
- 把 REST / JSON、GraphQL（JSON）、出站 Webhook 接成 AI 工具；可导入 OpenAPI 3.x、Swagger 2.0 或单条 cURL。
- 鉴权支持 Bearer、Basic、Header、Query、HMAC 与公共客户端 OAuth PKCE；读请求限流重试，输出自动脱敏；附 GitHub 模板与手动测试。

**迁移与体验**
- 加密配置胶囊：会话与工作流备份、工作台、MCP、连接器、自动化和玩机还原点打成一个文件（PBKDF2-HMAC-SHA256 60 万轮 + AES-256-GCM，按块校验）；载入先整体校验，恢复前另存本机原有备份。模型服务商密钥需在新设备重新填写。
- 设备体检页：内核与插件、系统通道、后台电池限制、已配置连接器、近期崩溃，一键重启内核或跳转设置。
- 纯黑主题。

**媒体与手电筒（phone_media）**
- AI 工具 `phone_media`：读取任意 App 正在播放的曲目、状态和进度（需通知使用权），播放 / 暂停 / 切歌 / 跳转，单独调整某个 App 的音量。
- 手电筒开关、振动（总长封顶 5 秒）、本机 TTS 朗读（≤600 字）。

实现范围、验收条件与仍需真机验证的项目见 [docs/m3-ga-development.md](docs/m3-ga-development.md)。

## 0.3.0-m3-test.2（M3 测试版，versionCode 248，2026-12-04）

- 新增 AI 工具 phone_media：读取任意 App 正在播放的曲目、状态和进度（需通知使用权），可播放 / 暂停 / 切歌 / 跳转，并单独调整某个 App 的音量。
- 同一工具支持手电筒、振动（总长封顶 5 秒）和本机 TTS 朗读（≤600 字）。详见 [m3.2-phone-media.md](docs/m3.2-phone-media.md)。

## 0.3.0-m3-test.1（M3 测试版，versionCode 247）

- 新增 MCP 资源与近期工具画面预览，可前台自动刷新和缩放。
- 新增串联 MCP、虚拟屏和本地记录的流程编排，支持参数引用、逐步审批和失败中止。
- 虚拟屏按模型能力补图，支持简短批量动作语法。可将可定位的演示动作保存为参数化流程。
- 玩机工具箱加入 DPI / 分辨率 15 秒回滚、最近批量还原点和本地安装包检查。
- 设置首页可搜索常用入口。使用说明与覆盖范围见 [M3.0](docs/m3.md)。

## 0.2.1-m2.35（versionCode 245，2026-12-03）

- 工具台可连接用户自有电脑的原版 DSH，查看、新建会话并流式接收回复。支持 HTTPS 和已建立的 SSH 回环隧道。
- 加入跨设备加密派单文件。手机检查任务来源与有效期，确认后带到草稿，可将选定图片与结果文字加密返还。
- 会话长图入口支持离线导出分页 PDF。
- 虚拟屏可在手动接管时录制可访问点击、长按和滚动，自动标记可编辑控件为候选参数。
- 增加常用应用的内置参考、多机型后台运行步骤、主界面英语资源与语言切换，虚拟屏入场和返回使用弹簧。
- 详细入口、局域网部署条件与验收范围见 [m2.35-zero-cost.md](docs/m2.35-zero-cost.md)。

## 0.2.1-m2.34（versionCode 244，2026-12-03）

- 本地工作台新增饮水、开支、习惯等记录器。可通过 Agent 工具读写。
- 新增用户可编辑的偏好记忆、主屏演示转 Skill，以及通知、Wi-Fi、电量和充电触发器。
- 系统屏幕助手可将截图或圈选作为待发送附件。
- 新增应用使用时长、定时勿扰、按天/模型/供应商的 Token 用量和模型级费用预估。
- 浏览器保存登录和访问状态，可复制正文、选取上传文件、下载与授权同源页面读取。
- 添加供应商时可搜索 24 个常用端点预设。
- 入口、兼容性和未完成项见 [m2.34-local-workbench.md](docs/m2.34-local-workbench.md)。

## 0.2.1-m2.33（versionCode 243，2026-12-03）

- 对话正文中的网页和 Markdown 链接用短标签显示。轻触打开，长按查看完整地址、复制或分享。步骤流默认只显示域名与路径摘要。
- 正在运行的步骤与本轮计时每 0.1 秒更新，完成后锁定耗时。旧会话优先按原始日志时间恢复。
- 流式内容按屏幕帧合并。上滑看历史后，使用「回到底部」恢复跟随。下拉消息可收起键盘。
- 悬浮球和迷你对话卡双向使用弹簧。中途反向时延续当前位置和速度。
- MCP 服务器页新增「精选服务器」。包括工作区文件、AWS 文档和 GitHub 只读预设。
- 详细说明见 [m2.33-conversation-and-mcp-directory.md](docs/m2.33-conversation-and-mcp-directory.md)。

## 0.2.1-m2.32（versionCode 242，2026-12-03）

**推理等级改成滑块，新增 Ultra**

- 模型面板的推理等级换成离散滑块：关 / 低 / 中 / 高 / 超高 / Max / Ultra；拖动、点按、实体键盘 ←/→ 都能调，松手吸附，跨档轻触觉；上方当前档名 + 一句说明，下方写明这一档在当前模型上靠什么生效。
- 特效：Max = 已选轨道与档名上的流光；Ultra = 进入时一次性彩色流动 + 脉冲环 + 粒子，之后静态彩色；只在绘制阶段做，跟随系统「移除动画」与 App 动效强度。输入栏发送键在 Max / Ultra 下有一圈细环。
- **Ultra = Max 推理 + 派子代理**：新内核插件 hoshino-reasoning，`subagent_batch` 复用 dsh 原生子代理运行时，并行跑自足子任务（独立上下文、独立推理等级），并发上限（设置里 1–5，默认 3）、单个超时、点停止即全部中止，结果（含步数、耗时、token）回到主代理汇总；子代理推理等级保底「高」（可设 Max）。只在 Ultra 会话可见，子代理执行的工具照旧走审批。
- 步骤流：「并行子代理 Ultra · N 个」一步，里面每个子代理一组可折叠步骤（子代理 · 名称 + 自己的步骤 + 耗时 + token）。
- 每个模型都支持全部档：原生推理模型按声明档位取「不高于所选档的最高一档」（Max / Ultra 取最高）；不支持推理参数的模型不再被自动改成「推理」（以前会让不认识 `reasoning_effort` 的接口报 400），改用分档「深度思考」提示词，Ultra 照样派子代理。
- AI 工具 `reasoning_level`：查询 / 设置当前推理等级（设置后输入栏滑块跟着变）。
- 设置首页新增「推理等级 · Ultra」：子代理并发上限、子代理保底推理等级。
- 详细说明（含各模型映射表）：[m2.32-reasoning-slider-ultra.md](docs/m2.32-reasoning-slider-ultra.md)
- 下载：[Hoshino-Harness-0.2.1-m2.32-arm64-v8a.apk](https://github.com/sensei916/hoshino-harness-android/releases/download/v0.2.1-m2.32/Hoshino-Harness-0.2.1-m2.32-arm64-v8a.apk) · [Release 页](https://github.com/sensei916/hoshino-harness-android/releases/tag/v0.2.1-m2.32)

## 0.2.1-m2.31（versionCode 241，2026-12-03）

**MCP 客户端：两种协议都支持**

- 新内核插件 hoshino-mcp（官方 @modelcontextprotocol/sdk 1.32.2 客户端，纯 JS 打包进内核；dsh 本身没有 MCP 客户端）。
- 本地 stdio：在内置 Alpine 里起 `npx` / `uvx` / 任意命令（参数、环境变量、工作目录），stderr 进日志；npm / PyPI 自动测速选国内镜像；崩溃自动重连（10 分钟内最多 5 次）、空闲 10 分钟停进程、内核被杀遗留的进程下次启动清理。
- 远程：Streamable HTTP（MCP-Session-Id、SSE 流式响应、会话 404 自动重新初始化、DELETE 结束会话）与旧版 HTTP+SSE（2024-11-05）自动探测回退，也可强制其一；自定义请求头；OAuth 2.1（受保护资源元数据、动态客户端注册、PKCE、浏览器授权回到本机回环端口，令牌加密存 App）。
- 工具动态注册成 `mcp__<server>__<tool>`（带服务器的 JSON Schema，list_changed 即时刷新）；`mcp_resources` / `mcp_prompts`；AI 管理工具 `mcp_servers` / `mcp_add` / `mcp_remove` / `mcp_restart`。默认走审批，可在 App 里把服务器设为信任（AI 不能设）。
- 配置兼容 Claude Desktop / Cursor / VS Code 的 `mcpServers` JSON；密钥用 Android Keystore 加密。远程只允许 https 公网地址（http 仅限本机），拒绝局域网私有地址与 .local，DNS 解析与重定向同样校验。
- 新界面「MCP 服务器」：列表（传输、状态、工具数）、添加（表单 / 粘贴 JSON）、详情（重连 / 授权、启用、信任、单个工具开关、日志）；步骤流显示「调用 服务器 · 工具」。
- 修复 m2.30 phone_data 的号码比对：只比末 7 位会把不同号码当成同一个（联系人去重误合并），改为比末 11 位。
- 详细说明：[m2.31-mcp.md](docs/m2.31-mcp.md)
- 下载：[Hoshino-Harness-0.2.1-m2.31-arm64-v8a.apk](https://github.com/sensei916/hoshino-harness-android/releases/download/v0.2.1-m2.31/Hoshino-Harness-0.2.1-m2.31-arm64-v8a.apk) · [Release 页](https://github.com/sensei916/hoshino-harness-android/releases/tag/v0.2.1-m2.31)

## 0.2.1-m2.30（versionCode 240，2026-12-03）

**phone_data：AI 直接读写个人数据**

- 新工具 `phone_data`：联系人搜索 / 新建、通话记录（未接 / 已接 / 拨出 / 拒接筛选）、短信（只读，`code=true` 直接取最新验证码）、日历查看与静默新建（带提醒）、权限状态。
- 缺权限时经无线调试 `pm grant` 自动补；短信只读不发不删；银行卡号打码；写操作记审计。
- 详细说明：[m2.30-phone-data.md](docs/m2.30-phone-data.md)
- 下载：[Hoshino-Harness-0.2.1-m2.30-arm64-v8a.apk](https://github.com/sensei916/hoshino-harness-android/releases/download/v0.2.1-m2.30/Hoshino-Harness-0.2.1-m2.30-arm64-v8a.apk) · [Release 页](https://github.com/sensei916/hoshino-harness-android/releases/tag/v0.2.1-m2.30)

## 0.2.1-m2.29.1（versionCode 239，2026-12-02）

**应用内更新与全部链接统一到 sensei916/hoshino-harness-android**

- 应用内「检查更新」改为只查询本仓库 sensei916/hoshino-harness-android 的 Releases。
- 关于页 GitHub 链接、README、文档、工作流里的仓库地址统一为本仓库。
- m0 验收工作流改为只手动触发；新增手动触发的「上传 Release 附件」工作流。
- 其余功能与 0.2.1-m2.29 相同（步骤流、白底主题、插件市场国内多源下载，见下方 m2.29）。
- 注意：0.2.1-m2.29 及更早版本的应用内更新查不到本仓库的新版本，需要手动下载安装一次本版；之后应用内更新即可正常使用。
- 下载：[Hoshino-Harness-0.2.1-m2.29.1-arm64-v8a.apk](https://github.com/sensei916/hoshino-harness-android/releases/download/v0.2.1-m2.29.1/Hoshino-Harness-0.2.1-m2.29.1-arm64-v8a.apk) · [Release 页](https://github.com/sensei916/hoshino-harness-android/releases/tag/v0.2.1-m2.29.1)

## 0.2.1-m2.29（versionCode 238，2026-12-02）

**步骤流 + 白底主题 + 插件市场（国内多源下载）**

- 步骤流（ui/chat/StepModel.kt + StepStream.kt）：命令按类型归类（读取/列出/搜索/运行，搜索退出码 1 = 无结果不算失败）、工具动词摘要（含 phone_* 点击/输入/截图/读屏、web、插件「调用 名 · 参数」）、编辑工具与 FileDiff 配对「编辑 X +a −r」、思考取推理第一个粗体为标题；进行中展开实时计时，结束自动折叠「已完成 N 步 · 用时」；审批/提问/待确认 diff 内联常驻展开；中间回复不计步。
- ChatItem.Tool/Terminal 加 startedAt/durationMs，TurnMark 加 finishedAt，SessionStore 时钟可注入；TurnPresenter 不再把审批/提问拆出流外。
- 主题：浅色页面白、primary 墨色、fill 实色 #F2F2F7/#2C2C2E、用户气泡浅灰、warning/danger 新值、卡片 24/chip 20、全局去阴影；侧栏「新对话」改浅灰胶囊；空状态去光晕；虚拟屏页主按钮墨色；悬浮卡待决定时「接管」退为次按钮。
- 运动令牌 MotionTokens（120/180/240/320）+ reveal()/disclosure()，步骤流不做高度动画；app/src/main/baseline-prof.txt。
- 删除：ThinkingBlock/ToolCallCard/TerminalCard/DiffCard/ApprovalCard/QuestionCard/StatusChip/ProcessTimeline 过程卡/ProcessSummary、设置「审批后折叠」、开发者提示文案、用量脚注里重复的用时。
- 合并 m2-29-market（插件市场）；内核 txz 换成市场重打版（含 phone_intent、plugin_market*）；prompt-surface budgets 调到实测 ×1.05。
- 新单测 StepModelTest（13）；phone.* + ui.* + market.* + ui.extensions.* 及三个展示集成测试共 415 例全过。
- 详细说明：[m2.29-codex-ui.md](docs/m2.29-codex-ui.md)、[m2.29-plugin-market.md](docs/m2.29-plugin-market.md)
- 下载：[Hoshino-Harness-0.2.1-m2.29-arm64-v8a.apk](https://github.com/sensei916/hoshino-harness-android/releases/download/v0.2.1-m2.29/Hoshino-Harness-0.2.1-m2.29-arm64-v8a.apk) · [Release 页](https://github.com/sensei916/hoshino-harness-android/releases/tag/v0.2.1-m2.29)

## 0.2.1-m2.28（versionCode 237，2026-12-02）

**phone_intent：AI 直接设闹钟、导航、开设置页、分享、写剪贴板等系统动作**

- 新工具 phone_intent：open_url（打开链接）、dial（拨号界面）、sms / email（只开草稿，不发送）、map / navigate（地图与导航）、alarm（静默设闹钟）、timer（计时器）、calendar_event（日历事件）、share（分享）、settings（26 个系统设置页，list_settings 可列出）、app_info（应用详情）、camera、copy（写剪贴板）、intent（任意 action / data / package / type / extras）。
- 安全：拒绝 file: / content: 数据和卸载类 intent；每次调用写入审计记录。
- 价值：AI 不用再点界面去设闹钟、开设置页、发起导航，又快又稳。
- 新单测 IntentSpecTest。
- 详细说明：[m2.28-phone-intent.md](docs/m2.28-phone-intent.md)
- 下载：[Hoshino-Harness-0.2.1-m2.28-arm64-v8a.apk](https://github.com/sensei916/hoshino-harness-android/releases/download/v0.2.1-m2.28/Hoshino-Harness-0.2.1-m2.28-arm64-v8a.apk) · [Release 页](https://github.com/sensei916/hoshino-harness-android/releases/tag/v0.2.1-m2.28)

## 0.2.1-m2.27（versionCode 236，2026-12-01）

**修复添加图片后悬浮球消失；全局崩溃记录；悬浮层状态机**

- 修复「点添加图片后悬浮球消失」：选附件挂起状态机 CapsulePickFlow（Idle/Launching/Open/Returning），挂起与回传宽限期内卡片一律保留；蹦床 AttachPickActivity 窗口不再算 Hoshino 在前台；启动超时只看蹦床有没有起来（不再按选择器包名猜），被系统拦时提示开「后台弹出界面」；结果写 filesDir/capsule/pick-result.json + StateFlow，进程被杀重建后取回；挂起中被收起不再留下隐形不可点的卡片窗口。
- 全局崩溃记录：CrashRecorder（串上 M2SafeMode 与系统 handler）写 filesDir/crash/*.txt（版本、设备、栈、最近悬浮层事件 OverlayLog）；设置 → 关于 → 崩溃记录（查看/复制/分享/清空）；self_inspect 带 recentCrashes。
- 悬浮层唯一状态机 OverlayState，所有转移校验并记录；形变帧耗时 FrameStats 写进 OverlayLog。
- 视觉：主按钮墨色实心、用户气泡浅灰，蓝色只作点缀；「更多」删帧率 ±、零拷贝诊断行、显示模式循环按钮。设计令牌定稿（文档第五节）。
- 新单测 CapsulePickFlowTest / OverlayStateTest / FrameStatsTest / CrashRecorderTest；phone.* + ui.* + CrashRecorderTest 共 358 例全过。详见 docs/m2.27-overlay-rewrite.md。
- 详细说明：[m2.27-overlay-rewrite.md](docs/m2.27-overlay-rewrite.md)
- 下载：[Hoshino-Harness-0.2.1-m2.27-arm64-v8a.apk](https://github.com/sensei916/hoshino-harness-android/releases/download/v0.2.1-m2.27/Hoshino-Harness-0.2.1-m2.27-arm64-v8a.apk) · [Release 页](https://github.com/sensei916/hoshino-harness-android/releases/tag/v0.2.1-m2.27)

## 0.2.1-m2.26（versionCode 235，2026-12-01）

**悬浮卡添加照片 / 文件 / 此刻屏幕，四角自由缩放，灵动岛式形变**

- 悬浮卡输入框旁「添加图片或文件」：照片（系统照片选择器）/ 文件（任意类型）多选 ≤9、此刻屏幕；透明蹦床 AttachPickActivity（独立 taskAffinity，选完回原 App）；附件 chip（缩略图/文件名、可删）、发送键；复用主对话 AppMedia→Attachment→promptContent 链路，任务中插话带附件；主对话页照片/文件改多选。
- 悬浮卡全界面自由缩放：四角拖动（对角固定）+ 双指捏合，宽高上下限、不出屏、按模式（对话/虚拟屏/接管 × 横竖屏）持久化，「更多 → 恢复默认大小」；内容自适应（CardColumn 自动长高、AspectBox 画面等比、「更多」可压矮滚动）。
- 治本「缩放卡」：舞台窗口内只改 translation / 布局 / 轮廓，Android 14+ 铺满 + setTouchableRegion，10–13 手势起止各一次 updateViewLayout；拖动标题栏同样不再逐事件挪窗口。
- 灵动岛式形变：球 ⇄ 卡片同一形状（位置/宽高/圆角/底色/球上字由一个进度驱动），吐出 = 欠阻尼弹簧（0.45s、0.78、初速 4，≈2% 过冲），吸入 = 三次方加速 280ms；收起入口 ✕ / 双击 / 标题栏下甩 / 点卡片外 / 更多→收起 都走吸入；单一 outline 圆角不回退。
- 新单测 CapsuleMorphTest / CapsuleSizeTest / CapsuleAttachmentsTest；phone.* + ui.* 共 338 例全过。详见 docs/m2.26-capsule-attach-resize.md。
- 详细说明：[m2.26-capsule-attach-resize.md](docs/m2.26-capsule-attach-resize.md)
- 下载：[Hoshino-Harness-0.2.1-m2.26-arm64-v8a.apk](https://github.com/sensei916/hoshino-harness-android/releases/download/v0.2.1-m2.26/Hoshino-Harness-0.2.1-m2.26-arm64-v8a.apk) · [Release 页](https://github.com/sensei916/hoshino-harness-android/releases/tag/v0.2.1-m2.26)

## 0.2.1-m2.25（versionCode 234，2026-12-01）

**虚拟屏全前端重做，悬浮球圆角闪烁治本**

- 虚拟屏全前端重做（悬浮球、悬浮迷你卡、对话页状态条与小窗、虚拟屏页）：悬浮球 R 角闪治本（自绘圆 + 窗口留边 + 吸边不逐帧挪窗口），卡片展开收起（只动图层、原点夹在卡片内、240ms 减速 / 180ms 加速 / 0.6 起），按钮统一 44dp 胶囊、每屏一个主操作，接管橙框与缩放把手改为同心圆弧；小窗/状态条点开从原处放大进入虚拟屏页。
- 顺手修 m2.23 遗留：权限胶囊短名 + 行尾渐隐、Markdown 圆点、「过程」工具名带摘要、内核状态如实显示、代理占位。
- 新单测 OverlayMotionTest / ToolLabelTest / KernelStatusLabelTest；详见 docs/m2.25-virtual-screen-ui.md。
- 详细说明：[m2.25-virtual-screen-ui.md](docs/m2.25-virtual-screen-ui.md)
- 下载：[Hoshino-Harness-0.2.1-m2.25-arm64-v8a.apk](https://github.com/sensei916/hoshino-harness-android/releases/download/v0.2.1-m2.25/Hoshino-Harness-0.2.1-m2.25-arm64-v8a.apk) · [Release 页](https://github.com/sensei916/hoshino-harness-android/releases/tag/v0.2.1-m2.25)

## 0.2.1-m2.24（versionCode 233，2026-12-01）

**AI 通知管理：读取 / 清除 / 点开 / 点按钮 / 直接回复**

- 新增通知监听服务（仅内存，不落盘）。
- phone_notifications：列出通知、按 App / 关键词筛选、自动识别验证码、卡号打码。
- phone_notification_act：自动授予通知使用权、查看状态、清除、点开、点通知按钮、直接回复（回复只在用户要求时）；音乐、下载等常驻通知永不清除。
- 内核 txz 重打（android-tweaks / android-policy / hoshino-turn-policy）。
- 详细说明：[m2.24-notifications.md](docs/m2.24-notifications.md)
- 下载：[Hoshino-Harness-0.2.1-m2.24-arm64-v8a.apk](https://github.com/sensei916/hoshino-harness-android/releases/download/v0.2.1-m2.24/Hoshino-Harness-0.2.1-m2.24-arm64-v8a.apk) · [Release 页](https://github.com/sensei916/hoshino-harness-android/releases/tag/v0.2.1-m2.24)

## 0.2.1-m2.23（versionCode 232，2026-11-30）

**设计收敛：分段选择撑满修复、配色克制、新图标、极简悬浮球**

- 修复：所有分段选择在底部面板里撑满整屏（Segmented 滑块改 matchParentSize）；侧栏左滑删除红底常驻；设置主页缺分隔线。
- 配色收敛：去紫粉渐变、彩虹图标块、彩色阴影；强调色 #0071E3/#0A84FF；深色底 #0B0B0C。
- 新图标（brand/gen_icon_m2_22.py 统一生成 launcher/mono/mark/splash）。
- 悬浮球极简（灰胶囊 + H + 5dp 状态点）；迷你卡改浅色；虚拟屏画面 18dp 圆角。
- 动效：页面弹簧 + 视差压暗、换会话容器展开、面板内容淡入、侧栏错峰、悬浮卡从球心展开收回。
- 新增 UI 截图测试（Robolectric + Roborazzi）。
- 详细说明：[m2.23-design-polish.md](docs/m2.23-design-polish.md)
- 下载：[Hoshino-Harness-0.2.1-m2.23-arm64-v8a.apk](https://github.com/sensei916/hoshino-harness-android/releases/download/v0.2.1-m2.23/Hoshino-Harness-0.2.1-m2.23-arm64-v8a.apk) · [Release 页](https://github.com/sensei916/hoshino-harness-android/releases/tag/v0.2.1-m2.23)

## 0.2.1-m2.22（versionCode 231，2026-11-30）

**内核秒连接：proot seccomp 加速 + Node 编译缓存，进程启动即预热**

- 内核秒连接（治本）：查清冷启动链（docs/m2.22-instant-kernel.md「根因」）；proot 去掉 PROOT_NO_SECCOMP（seccomp 加速）+ NODE_COMPILE_CACHE + 预加载脚本定时 flushCompileCache；三档（加速/兼容/旧版）就绪前连续失败 2 次自动降档、120s 未就绪也降档；换版本回加速档。
- 进程一启动（Application.onCreate）就后台拉起内核，与界面首帧并行；onResume 发现内核停了立即重拉；清理旧进程的固定 sleep 改轮询。
- 设置 → 内核 → 启动与常驻：最近一次冷启动分段耗时、启动加速开关/重新尝试、打开应用即预热、后台保活（一直/2 小时/30 分/10 分/退出即停）。
- UI 不等内核：未连接时打开任意会话直接读本地 dsh 日志显示历史；消息照旧排队连上自动发；顶栏状态「内核预热中」。
- AI 可查：self_inspect 结果带 kernelStartup；/root/.hoshino/runtime/startup.json。只改 Kotlin，未重打 txz。单测 KernelStartupTest、KernelKeepAliveTest（app 390 例全过）。
- 详细说明：[m2.22-instant-kernel.md](docs/m2.22-instant-kernel.md)
- 下载：[Hoshino-Harness-0.2.1-m2.22-arm64-v8a.apk](https://github.com/sensei916/hoshino-harness-android/releases/download/v0.2.1-m2.22/Hoshino-Harness-0.2.1-m2.22-arm64-v8a.apk) · [Release 页](https://github.com/sensei916/hoshino-harness-android/releases/tag/v0.2.1-m2.22)

## 0.2.1-m2.21（versionCode 230，2026-11-30）

**虚拟屏操作提速 + 全新设计系统与动效强度**

- 虚拟屏提速：无事件无变化 1.2s 即判（原 2.5s）、输入读回与取焦点去掉固定 sleep、截图长边 ≤1280 + JPEG72（体积约 1/5）、会话首次进入 App 时结果自动附该 App 经验（app_notes，省一次模型往返）、steps 结果带 total_ms。单测 PhoneSpeedTest。
- 前端重做（不做毛玻璃）：新配色/字级/圆角/间距/动效 token；大标题页面（滚动收进顶栏）、彩色图标块、柔和阴影卡片、分段滑块与开关、空状态浮动图标；页面推入视差转场、按压弹簧回弹、新消息淡入上移；对话空状态（渐变问候 + 建议卡）、实色用户气泡、悬浮输入栏；侧栏强调色新对话卡；设置品牌卡。
- 设置 → 外观 → 动效强度（关闭/简洁/标准/丰富），AI 可经界面定制 tokens.motion 调；系统移除动画时自动关闭。
- 新页 App 经验库（查看/逐条删/整 App 清空）；悬浮球迷你对话卡改浅色卡、蓝色气泡、弹出动画（跟随主题与动效强度）。
- 详细说明：[m2.21-speed-and-design.md](docs/m2.21-speed-and-design.md)
- 下载：[Hoshino-Harness-0.2.1-m2.21-arm64-v8a.apk](https://github.com/sensei916/hoshino-harness-android/releases/download/v0.2.1-m2.21/Hoshino-Harness-0.2.1-m2.21-arm64-v8a.apk) · [Release 页](https://github.com/sensei916/hoshino-harness-android/releases/tag/v0.2.1-m2.21)

## 0.2.1-m2.20（versionCode 229，2026-11-30）

**App 知识库：AI 自学习每个 App 的操作经验**

- 新内核工具 phone_app_note_get / phone_app_note_save / phone_app_note_forget：AI 操作 App 前先查该 App 的经验，做完或失败后记一条（howto / pitfall，≤300 字，去重计次，每 App 最多 40 条，常用排前）。
- 经验保存在本机（filesDir/app-knowledge.json），不上传。
- 新单测 AppKnowledgeTest。
- 详细说明：[m2.20-app-knowledge.md](docs/m2.20-app-knowledge.md)
- 下载：[Hoshino-Harness-0.2.1-m2.20-arm64-v8a.apk](https://github.com/sensei916/hoshino-harness-android/releases/download/v0.2.1-m2.20/Hoshino-Harness-0.2.1-m2.20-arm64-v8a.apk) · [Release 页](https://github.com/sensei916/hoshino-harness-android/releases/tag/v0.2.1-m2.20)

## 0.2.1-m2.19（versionCode 228，2026-11-29）

**悬浮球迷你对话卡，有虚拟屏时直接显示画面**

- 点悬浮球展开迷你对话卡：顶部会话状态 / 标题 +「新对话」+「×」，中间最近 8 条对话气泡，底部输入框（左侧「发此刻屏幕」）+「回到 Hoshino」。
- 有虚拟屏在跑时，卡片中间自动换成虚拟屏画面（可接管），底部输入框不变；虚拟屏关掉自动回到对话。
- 「新对话」在当前会话同一工作区、同预设 / 权限下新建会话。
- 新单测 MiniChatLogTest。
- 详细说明：[m2.19-mini-chat-card.md](docs/m2.19-mini-chat-card.md)
- 下载：[Hoshino-Harness-0.2.1-m2.19-arm64-v8a.apk](https://github.com/sensei916/hoshino-harness-android/releases/download/v0.2.1-m2.19/Hoshino-Harness-0.2.1-m2.19-arm64-v8a.apk) · [Release 页](https://github.com/sensei916/hoshino-harness-android/releases/tag/v0.2.1-m2.19)

## 0.2.1-m2.18（versionCode 227，2026-11-29）

**虚拟屏后台隔离：音频焦点隔离、同 App 让行、保活；悬浮面板精简**

- 音频焦点隔离：Agent 在虚拟屏打开的 App 同时禁掉 TAKE_AUDIO_FOCUS（任务结束 / 助手重连后恢复）——它暂停不了你前台的视频，你前台的视频也不会让它暂停或重载。
- 同 App 让行（SharedAppGuard）：你在主屏打开 Agent 正在用的 App 时，Agent 立即让出声音和焦点、原地等待（最多 3 分钟，不乱点）；你切走后把任务搬回虚拟屏、重新静音并继续这一步。
- 保活：虚拟屏上的 App 加 Doze 临时白名单 30 分钟、取消 app standby 闲置，减少被系统当后台清理。
- 悬浮球面板只留「停止 / 接管 / 更多」，帧率、横竖屏、缩放复位、发此刻屏幕、插话、隐藏、显示模式收进「更多」。
- 新单测 SharedAppGuardTest。
- 详细说明：[m2.18-virtual-screen-isolation.md](docs/m2.18-virtual-screen-isolation.md)
- 下载：[Hoshino-Harness-0.2.1-m2.18-arm64-v8a.apk](https://github.com/sensei916/hoshino-harness-android/releases/download/v0.2.1-m2.18/Hoshino-Harness-0.2.1-m2.18-arm64-v8a.apk) · [Release 页](https://github.com/sensei916/hoshino-harness-android/releases/tag/v0.2.1-m2.18)

## 0.2.1-m2.17（versionCode 226，2026-11-29）

**澎湃 OS 免 root 冻结系统应用（PackageInstaller API，保留数据）**

- 根因（有出处）：小米在 canBeDisabled 中拒绝 shell uid 禁用系统应用；HyperOS 4 的 `pm uninstall --user 0` 限制只在命令行里，同样的卸载走 PackageInstaller API 不受限。
- 新增 core-bridge PackageOps：以 shell uid 调 IPackageInstaller.uninstall(DELETE_KEEP_DATA) 隐藏系统应用（保留数据），`cmd package install-existing` 恢复。
- 冻结「自动」：普通应用禁用；系统应用先试禁用 → 安装器接口隐藏 → 挂起兜底；每一步回读包状态，失败给出系统原话。
- 冻结方式可手动选：自动 / 禁用 / 挂起 / 隐藏；关键组件黑名单补上 HyperOS 核心应用；自动冻结不再依赖 `pm list packages -d`。
- 详细说明：[m2.17-hyperos-freeze.md](docs/m2.17-hyperos-freeze.md)
- 下载：[Hoshino-Harness-0.2.1-m2.17-arm64-v8a.apk](https://github.com/sensei916/hoshino-harness-android/releases/download/v0.2.1-m2.17/Hoshino-Harness-0.2.1-m2.17-arm64-v8a.apk) · [Release 页](https://github.com/sensei916/hoshino-harness-android/releases/tag/v0.2.1-m2.17)

## 0.2.1-m2.16（versionCode 225，2026-11-29）

**无线配对重做：不用 mDNS、不扫局域网，本机 127.0.0.1 端口自动探测**

- 根因：Android 16+ 本地网络保护下，用 NsdManager 浏览 mDNS 或连 Wi-Fi 地址会弹「选择要连接的设备」并一直转圈；旧流程要等 mDNS 找到配对端口后才出现输入框。
- 不再使用 NsdManager，端口只扫本机 127.0.0.1，不触发局域网权限框。
- 配对一开始通知栏就出现填码框；填码后先试已知端口，否则从高到低逐个尝试本机端口（单次 8 秒、最多 12 个），配对码错误即停。
- 新增 3 个 BuiltinShellEngineTest 单测。
- 详细说明：[m2.16-pairing.md](docs/m2.16-pairing.md)
- 下载：[Hoshino-Harness-0.2.1-m2.16-arm64-v8a.apk](https://github.com/sensei916/hoshino-harness-android/releases/download/v0.2.1-m2.16/Hoshino-Harness-0.2.1-m2.16-arm64-v8a.apk) · [Release 页](https://github.com/sensei916/hoshino-harness-android/releases/tag/v0.2.1-m2.16)

## 0.2.1-m2.15（versionCode 224，2026-11-29）

**AI 全自动玩机：android-tweaks 内核插件（phone_apps / phone_tweak / phone_setting 等）**

- AI 全自动玩机：新内核插件 android-tweaks（phone_apps / phone_device_status / phone_tweak / phone_tweak_destructive / phone_setting），20+ 系统开关、13 类权限管理、按名字批量操作、执行后回读状态。
- 可选 root 通道。首次重打内核 txz（tools/repack-kernel.py）。
- 详细说明：[m2.15-agent-tweaks.md](docs/m2.15-agent-tweaks.md)
- 下载：[Hoshino-Harness-0.2.1-m2.15-arm64-v8a.apk](https://github.com/sensei916/hoshino-harness-android/releases/download/v0.2.1-m2.15/Hoshino-Harness-0.2.1-m2.15-arm64-v8a.apk) · [Release 页](https://github.com/sensei916/hoshino-harness-android/releases/tag/v0.2.1-m2.15)

## 0.2.1-m2.14（versionCode 223，2026-11-29）

**玩机工具箱：冻结 / 挂起 / 禁后台 / 卸载与恢复系统应用、自动冻结**

- 玩机工具箱：冻结/解冻/挂起/禁后台/强停/清数据/卸载与恢复系统应用、批量、自动冻结（锁屏冻结、一键冻结快捷开关）、DPI/动画/触摸点；关键组件保护 + 审计。
- 详细说明：[m2.14-tweaks.md](docs/m2.14-tweaks.md)
- 下载：[Hoshino-Harness-0.2.1-m2.14-arm64-v8a.apk](https://github.com/sensei916/hoshino-harness-android/releases/download/v0.2.1-m2.14/Hoshino-Harness-0.2.1-m2.14-arm64-v8a.apk) · [Release 页](https://github.com/sensei916/hoshino-harness-android/releases/tag/v0.2.1-m2.14)

## 0.2.1-m2.13（versionCode 222，2026-11-29）

**会话回放离线网页导出；横屏 / 平板 / 折叠屏侧栏常驻**

- 会话回放网页：一键导出离线 HTML，逐条回放/调速/拖进度/搜索，去密钥，不经任何服务器。
- 横屏/平板/折叠屏：屏宽 ≥840dp 侧栏常驻、内容居中。
- 签名固定 SHA-256 6189d0fe…（用户 2026-11-29 决定以后一直用这把）。
- 详细说明：[m2.13-replay-wide.md](docs/m2.13-replay-wide.md)
- 下载：[Hoshino-Harness-0.2.1-m2.13-arm64-v8a.apk](https://github.com/sensei916/hoshino-harness-android/releases/download/v0.2.1-m2.13/Hoshino-Harness-0.2.1-m2.13-arm64-v8a.apk) · [Release 页](https://github.com/sensei916/hoshino-harness-android/releases/tag/v0.2.1-m2.13)

## 0.2.1-m2.12（versionCode 221，2026-11-29）

**悬浮球显示本次任务步数与状态，淡出后吸边半隐藏**

- 悬浮球球心显示本次任务已做步数（1…99+）/ 完成 ✓ / 等你 ! / 等解锁 🔒，读屏描述同步；淡出后吸边半隐藏（只露半个，按下/需要你/面板打开立即弹出），设置里可关。PhoneTaskState 加 stepCount。
- 单测 BallFaceTest；phone 包测试全过。
- 详细说明：[m2.12-ball-face-tuck.md](docs/m2.12-ball-face-tuck.md)
- 下载：[Hoshino-Harness-0.2.1-m2.12-arm64-v8a.apk](https://github.com/sensei916/hoshino-harness-android/releases/download/v0.2.1-m2.12/Hoshino-Harness-0.2.1-m2.12-arm64-v8a.apk) · [Release 页](https://github.com/sensei916/hoshino-harness-android/releases/tag/v0.2.1-m2.12)

## 0.2.1-m2.11（versionCode 220，2026-11-29）

**悬浮球显示方式：智能 / 常驻 / 关闭，完成闪 ✓，下拉快捷开关**

- 悬浮球显示方式：智能（默认）/ 常驻 / 关闭；智能模式只在手机任务时出现，45 秒没碰手机即收起，完成闪 ✓；控制面板「本次任务隐藏」「显示：xx」；设置两处入口 + 下拉快捷开关。
- 签名：Hark 新 keystore（不能覆盖原版安装）。
- 详细说明：[m2.11-ball-mode.md](docs/m2.11-ball-mode.md)
- 下载：[Hoshino-Harness-0.2.1-m2.11-arm64-v8a.apk](https://github.com/sensei916/hoshino-harness-android/releases/download/v0.2.1-m2.11/Hoshino-Harness-0.2.1-m2.11-arm64-v8a.apk) · [Release 页](https://github.com/sensei916/hoshino-harness-android/releases/tag/v0.2.1-m2.11)

## 更早版本（本仓库无 APK 附件）

以下版本发布在早期仓库，源码历史与 tag（`v0.1.0-m1-preview.1` … `v0.2.1-m2.10`）保留在本仓库 `codex/m2` 分支的旧历史中，但不附 APK。它们使用旧签名证书（SHA-256 `e20b0b97…`），与 0.2.1-m2.11 起的新证书不同。当前 `main` 的源码由 0.2.1-m2.10（vc219，rev 18f1eee）APK 内置的源码包还原（提交 `e76a4d7`）。

### 0.2.1-m2.10（vc219，2026-11）
- 关于页与应用内检查更新、技能保存（docs/m2.10-about-update-skillsave.md）；锁屏门（docs/m2.10-lock-gate.md）；插话撤回与重试（docs/m2.10-steer-withdraw-retry.md）；语音输入（docs/m2.10-voice-input.md）；手机操作稳定性修复（docs/m2.10-phone-mika-fixes.md）。

### 0.2.1-m2.9.5（vc218，2026-10-31）
- 局域网 Ollama：拉取模型失败不再闪退；测试连接超时放宽、地址自动补全、回退 /api/tags、中文错误原因；开代理时局域网地址不走代理。

### 0.2.1-m2.9.4（vc217，2026-10-31）
- 只有按「接管」才接管：触摸画面不再自动接管、不再 4 秒自动交还；应用内虚拟屏与悬浮球显示层分开；捏合调整虚拟屏窗口大小（25%–100%）。

### 0.2.1-m2.9.3（vc216，2026-10-31）
- 修复无法打开 App（意图误判）：无审批会话跳过意图门、22 个常用 App 别名、启动被拒时 `--display` 重试；应用内虚拟屏（全屏 / 小窗、1×–8× 捏合、平移、横竖屏、帧率）。

### 0.2.1-m2.9.2 / m2.9.1 / m2.9（2026-10-31）
- m2.9：上下文循环与压缩、评测门、复合读工具、剪贴板打字、首配与无障碍自愈、悬浮球面板与接管、帧率可调、国内不开代理连接修复。
- m2.9.1：会话被占用与内核断线自动恢复。m2.9.2：彻底无审批、虚拟屏预览缩放、横竖屏、自由操作。

### 0.2.1-m2.8 / m2.8.1 / m2.8.2（2026-10-31）
- m2.8：**手机操作**——后台虚拟屏、无障碍读屏、开源 OCR、接管与悬浮胶囊（docs/m2.8-phone-acceptance.md）。
- m2.8.1：悬浮胶囊稳定、系统命令权限与报错。m2.8.2：`phone_*` 工具加载、主屏命令守卫、虚拟屏任务保活。

### 0.2.1-m2.7（2026-10-31）
- 流畅度、无审批档、插话与停止交代、会话管理、ChatGPT 订阅登录、模型自带联网搜索（docs/m2.7-perf-files.md）。

### 0.2.0-m2（2026-10-27）及 M1 / M0
- M2：审批、模式、系统提示词、UI DSL、搜索、插件、配置同步与源码构建（docs/m2-report.md）。
- M1 preview.1–5（2026-10-24）：原生 Compose 宿主 + 原版 DSH 0.2.1-rc.2 / Cordis，双协议流式聊天与思考、工具审批、工作区、终端、Shizuku 系统命令（docs/m1-report.md、docs/delivery-report-2026-10-24.md）。
- M0：Android 验收基线（docs/m0-report.md）。
