# 公告：Hoshino Harness 迁移到新仓库

**2026-12-02**

## 发生了什么

Hoshino Harness 原来的 GitHub 账号（`senseixiaomisensei-sudo`）已被封禁，原仓库 `senseixiaomisensei-sudo/hoshino-harness-android` 及其 Releases 无法再访问。从今天起，项目的源码、版本发布和应用内更新都改到本仓库：

**https://github.com/sensei916/hoshino-harness-android**

## 源码从哪里来

账号被封后，源码是从 0.2.1-m2.10 APK 里内置的源码包（`assets/harness-source.zip`，每个 APK 都带一份与之对应的完整源码）还原出来的，之后的 0.2.1-m2.11 → 0.2.1-m2.29.1 全部在还原后的源码上继续开发，完整 git 历史都在本仓库：

- `main`：当前开发主线（从还原提交 `e76a4d7` 起，到 0.2.1-m2.29.1）。
- `codex/m2`（默认分支）：保留了 2026-11-13 推送的旧历史（到 0.2.1-m2.8.1），并以一个合并提交接上 `main` 的全部内容，旧历史没有被覆盖。
- 每个版本都有 tag 和 Release（0.2.1-m2.11 起附 APK）。

## 今后怎么更新

- **0.2.1-m2.29.1 起**，应用内「设置 → 关于 → 检查更新」只查询本仓库的 Releases，下载后按大小、SHA-256、包名、版本号和签名证书校验再安装。
- **0.2.1-m2.29 及更早版本**的应用内更新仍指向旧仓库，查不到更新。请**手动下载安装一次** [0.2.1-m2.29.1](https://github.com/sensei916/hoshino-harness-android/releases/download/v0.2.1-m2.29.1/Hoshino-Harness-0.2.1-m2.29.1-arm64-v8a.apk)，直接覆盖安装，会话与设置都会保留，不要卸载。
- 0.2.1-m2.11 起所有版本使用同一签名证书（SHA-256 `6189d0fefa988eb5153bbd5557e68c4d06754ff2d482bbf2209f285fae3c4502`）。0.2.1-m2.10 及更早用的是旧证书（`e20b0b97…`），无法覆盖安装，只能卸载后重装（会清空本机数据）。

## 0.2.1-m2.29 重点

- Codex 式步骤流（ui/chat/StepModel.kt + StepStream.kt）：命令按 Codex ParsedCommand 归类（读取/列出/搜索/运行，搜索退出码 1 = 无结果不算失败）、工具动词摘要（含 phone_* 点击/输入/截图/读屏、web、插件「调用 名 · 参数」）、编辑工具与 FileDiff 配对「编辑 X +a −r」、思考取推理第一个粗体为标题；进行中展开实时计时，结束自动折叠「已完成 N 步 · 用时」；审批/提问/待确认 diff 内联常驻展开；中间回复不计步。
- ChatItem.Tool/Terminal 加 startedAt/durationMs，TurnMark 加 finishedAt，SessionStore 时钟可注入；TurnPresenter 不再把审批/提问拆出流外。
- 主题：浅色页面白、primary 墨色、fill 实色 #F2F2F7/#2C2C2E、用户气泡浅灰、warning/danger 新值、卡片 24/chip 20、全局去阴影；侧栏「新对话」改浅灰胶囊；空状态去光晕；虚拟屏页主按钮墨色；悬浮卡待决定时「接管」退为次按钮。
- 运动令牌 MotionTokens（120/180/240/320）+ reveal()/disclosure()，步骤流不做高度动画；app/src/main/baseline-prof.txt。
- 删除：ThinkingBlock/ToolCallCard/TerminalCard/DiffCard/ApprovalCard/QuestionCard/StatusChip/ProcessTimeline 过程卡/ProcessSummary、设置「审批后折叠」、开发者提示文案、用量脚注里重复的用时。
- 合并 m2-29-market（插件市场）；内核 txz 换成市场重打版（含 phone_intent、plugin_market*）；prompt-surface budgets 调到实测 ×1.05。
- 新单测 StepModelTest（13）；phone.* + ui.* + market.* + ui.extensions.* 及三个展示集成测试共 415 例全过。

详见 [docs/m2.29-codex-ui.md](docs/m2.29-codex-ui.md) 与 [docs/m2.29-plugin-market.md](docs/m2.29-plugin-market.md)，全部版本见 [CHANGELOG.md](CHANGELOG.md)。

## 反馈

问题与建议请提交到本仓库的 [Issues](https://github.com/sensei916/hoshino-harness-android/issues)。
