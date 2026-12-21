# 286 虚拟屏自由控制与无审批回归说明

版本：`0.3.2-m3.6-visible.3`（`versionCode 286`），包名 `dev.hoshino.app`，目标架构 `arm64-v8a`，minSdk 29 / targetSdk 37。

## 本版定位（对齐并超越 283 自由度 + 保留 284/285 视觉与速度增强）

284/285 引入的可见虚拟屏强制单应用、逐次确认与严格计划门控导致无法跨 App 跳转和连续自由操作。286 彻底解除这些限制，恢复并默认开启无审批模式：

1. **无审批模式（`none`）全面回归并默认生效**
   - `plugins/hoshino-m2/config.ts` / `approval.ts` / `index.ts` 与 `ApprovalMode.kt` 恢复 `none`（无审批）档位，并将默认审批模式设为 `none`（`highRiskAsk: false`），不再被 `safeApprovalConfig` 降级回 `manual`。
   - 支持子 Agent 继承父会话无审批策略；Android 侧 `DshHarnessClient.requestApproval` 保留 `ApprovalModeRules.autoAnswer` 兜底，无审批下不弹确认卡、不发审批通知。
   - 用户仍可在输入框审批胶囊或「M2 · 自由配置 → 审批」随时切回 `manual` / `rules` / `model` / `auto`。
2. **跨 App 跳转与后台虚拟屏操作默认放行**
   - 移除 `PhoneController` 中的 `ControlArbiter` / `PlanGuard` / `visibleControl` 强制门控与前台预览可见性门槛，支持后台创建虚拟屏、自动启动和跨 App 切换。
   - 恢复 `phone_launch_app`、`phone_back`、`phone_swipe`、`phone_long_press`、`phone_press_key`、`phone_wait`、`phone_find`、`phone_collect`、`display` 等全部工具与自由输入回退路径（不再仅限单节点 `dispatchNode`）。
   - 关闭单屏所有者 `busy` 拦截（改由互斥锁串行协调）、关闭同 App 主屏让行拦截（`PhoneShellService` 不再返回 `START_IN_USE_ON_MAIN`，`AndroidPhoneScreen.yieldOnSharedApp` 默认 `false`）、关闭 `StepRunner` 默认的不可逆检测 / 密码 / `handsOnly` / `chooser` / `needs_user` 停批门控（保留 `NoApprovalBypass` 脱敏审计）。
   - 移除 `GuideOverlay` 内的 3 秒审查弹窗，移除触屏 / 按住语音 / 切换会话 / 锁屏 / 隐藏预览触发的 `interruptPreview()` 强制中断。
   - 恢复 `PhoneTakeover` / `VirtualScreenPage` / `PhoneCapsule` 中的「移到手机主屏」接管入口。
3. **唯一保留的中断边界：用户随时 Stop / 手动接管**
   - 对话页、聊天小窗（`PhonePip`）、全屏虚拟屏（`VirtualScreenPage`）、悬浮球（`PhoneCapsule`）与通知入口的「停止」按钮均立刻触发 `PhoneController.stop` 与会话取消。
   - 手动接管（`ManualTakeover` / `InAppTakeover` / `PhoneTakeover`）正常暂停 AI 并于交还后告知模型最新画面。
4. **保留 284/285 的正面增强与速度优化**
   - 保留虚拟屏小鼠标光标与 120ms 点击扩散环（`GuideScene` / `CursorTrack` / `GuideOverlay` / 悬浮球 `drawGuide`），绘制在预览层、零注入等待、不污染截图。
   - 保留教学高亮标注工具 `phone_annotate`（放宽支持 `ref`、`target` 或 `0..999` 坐标，`observation_id` 可选）。
   - 保留单次内存 JPEG 72 编码（`AppMedia.jpegBlock`）与 32×18 变化区域局部裁剪（`VisualDelta`）、`AgentDisplay.FrameStamp` 帧序号与 `ocrCache` 双键缓存、多步本地批处理（`StepRunner` + `expect` 提前返回）以及 `PhoneTrace` 本机纳秒计时（`hoshino-phone-realtime/1`、`tools/phone-bench/realtime.py`、`MovingTargetActivity`）。
   - 速度硬目标维持科研报告标准（平均反应 ≤276 / 178 ms，连续命中 ≥210 / 322 次/分钟），且不再以速度或安全为由叠加操作限制。

## 本地验证

- Node / TypeScript 插件与内核测试：在 `node-host/` 下执行 `npm run typecheck`、`npm run build` 与 `npm test`（含 `approval-sessions`、`phone`、`m29-vd-guard`、`m281`、`m292-no-approval`、`m29-phone-tools`、`prompt-surface` 等）。
- Android 单元测试：需 JDK 21 + Android SDK（`android-37.0`），执行：
  `bash ./gradlew --no-daemon -Phoshino.compileOnlyWithoutRuntime=true :app:testArm64DebugUnitTest :core-bridge:testDebugUnitTest`
