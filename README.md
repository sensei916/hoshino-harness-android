# Hoshino Harness · Android

**开源的手机端 AI Agent：原版 DeepSeek Harness 内核跑在手机里，能在后台虚拟屏上替你操作任何 App，手机的系统能力全部开放给 AI 调用。**

> 📢 **仓库迁移公告**：原 GitHub 账号已被封，源码已从 APK 内置源码包还原，今后源码、版本与应用内更新都在本仓库。旧版本（0.2.1-m2.29 及更早）请手动安装一次 0.2.1-m2.29.1。→ [阅读公告](ANNOUNCEMENT.md)

[![最新版本](https://img.shields.io/github/v/release/sensei916/hoshino-harness-android?label=%E6%9C%80%E6%96%B0%E7%89%88%E6%9C%AC)](https://github.com/sensei916/hoshino-harness-android/releases/latest) ![Android 10+](https://img.shields.io/badge/Android-10%2B-3DDC84?logo=android&logoColor=white) ![arm64-v8a](https://img.shields.io/badge/ABI-arm64--v8a-555) [![MIT](https://img.shields.io/badge/License-MIT-blue)](LICENSE)

**⬇️ [下载最新发布版（arm64-v8a）](https://github.com/sensei916/hoshino-harness-android/releases/latest)** · [全部版本](#下载) · [更新日志](CHANGELOG.md)

---

## 它是什么

Hoshino Harness 是一个原生 Android 应用：

- **界面**：Kotlin + Jetpack Compose 原生界面（包名 `dev.hoshino.app`）。
- **内核**：不 fork、不魔改的原版 [DeepSeek Harness](https://github.com/deepseek-ai/deepseek-harness)（DSH）+ Cordis 插件体系，运行在 App 自带的 proot Alpine Linux 里，免 root、免 Termux。手机能力全部做成 `plugins/` 下的内核插件工具，AI 可以全自动调用。
- **模型**：用你自己的模型服务和 API Key（Anthropic 与 OpenAI 兼容两种协议，可自填 base URL；支持 ChatGPT 订阅登录、局域网 Ollama）。没有自建服务器，没有遥测。
- **许可**：MIT。

## 核心能力

### 后台虚拟屏操作手机
- AI 在一块独立的**虚拟屏**上打开和操作 App，你在主屏照常用手机；无障碍读屏 + 开源 OCR + 截图（长边 ≤1280 降采样）判断下一步。
- **后台隔离**：虚拟屏 App 的音频焦点被隔离，前台刷视频互不暂停；你在主屏打开同一 App 时 AI 自动让行、等你切走再搬回继续；Doze 白名单保活。
- **提速**：无事件 1.2 秒即判无效点击、输入读回与取焦点轮询、首次进 App 自动附带该 App 经验。
- 随时**接管 / 交还**；应用内虚拟屏可全屏或小窗、捏合缩放、横竖屏、帧率可调。

### 悬浮球与迷你对话卡
- 悬浮球显示本次任务步数与状态（✓ / ! / 🔒），智能 / 常驻 / 关闭三种显示方式，闲置吸边半隐藏，下拉快捷开关。
- 点开是 **Mika 式迷你对话卡**：最近对话、输入框、新对话、回到 Hoshino；有虚拟屏在跑时中间直接是画面。
- 卡片里可**添加照片 / 文件 / 此刻屏幕**发给 AI；四角拖动和双指捏合**自由缩放**；球 ⇄ 卡片**灵动岛式形变**。
- 悬浮层由唯一状态机驱动，所有转移有记录；崩溃自动记录。

### Codex 式过程流
- AI 的每一轮是一条**步骤流**：每步一行「图标 + 动词式摘要（运行 ls -la / 读取 Foo.kt / 编辑 Foo.kt +12 −3 / 点击 蓝牙 / 截图）+ 耗时」，进行中实时计时、显示命令输出，结束自动折叠；审批和提问内联在流里。
- 会话可一键导出**离线回放网页**（逐条回放、调速、拖进度、搜索，自动去密钥）。

### 推理等级滑块与 Ultra
- 模型面板里的推理等级是 **Claude Code 式离散滑块**：关 · 低 · 中 · 高 · 超高 · Max · Ultra，拖动或点按、松手吸附、轻触觉，显示当前档与一句说明；接键盘可 ←/→ 调档。
- **Max** = 该模型最高推理档，滑块与档名上一道流光；**Ultra** = Max 推理 + 主代理自动拆分任务、**并行派子代理**（独立上下文，并发上限可设 1–5，子代理推理等级保底「高」可改 Max，超时 / 可随时停止），结果交叉核对后汇总；进入时一次彩色流动 + 脉冲 + 粒子，之后静态。步骤流里每个子代理是一组可折叠的步骤（「子代理 · 名称」+ 它自己的步骤 + 耗时 + token）。
- **每个模型都支持**：原生推理模型映射到各家参数（DeepSeek / OpenAI 兼容 `reasoning_effort`、Responses `reasoning.effort`、Anthropic 自适应思考 effort / 思考预算），不支持推理参数的模型改用分档「深度思考」提示词，Ultra 照样派子代理。AI 也能用 `reasoning_level` 查询 / 设置当前档。

### AI 可调用的手机能力（内核插件工具）
- **手机操作** `phone_*`：打开 App、点击、输入、滑动、读屏、截图、多步操作。
- **系统动作** `phone_intent`：打开链接、拨号界面、短信 / 邮件草稿（只开草稿不发送）、地图导航、静默设闹钟 / 计时器、日历事件、分享、26 个系统设置页、应用详情、相机、写剪贴板、任意 intent。
- **通知管理** `phone_notifications` / `phone_notification_act`：读取与筛选通知、识别验证码、清除、点开、点通知按钮、直接回复。
- **玩机** `phone_apps` / `phone_device_status` / `phone_tweak` / `phone_tweak_destructive` / `phone_setting`：20+ 系统开关、13 类权限管理、按名字批量操作，执行后回读状态；可选 root 通道。
- **App 知识库** `phone_app_note_get / save / forget`：AI 自学习每个 App 的操作经验与坑点，下次直接复用；设置里可查看、删除。
- **自检** `self_inspect`：内核启动分段耗时、最近崩溃等。

### 玩机工具箱（免 root）
- 冻结 / 解冻、挂起、禁后台、强停、清数据、卸载与恢复系统应用，批量操作，锁屏自动冻结，一键冻结快捷开关；关键组件保护与审计。
- **澎湃 OS 免 root 冻结系统应用**：查清小米对 shell 禁用系统应用的限制后，改走 PackageInstaller API 隐藏（保留数据，可恢复），每步回读确认。
- 无线调试配对只走本机 127.0.0.1，不用 mDNS，不弹「选择要连接的设备」；通知栏直接填配对码。

### MCP 服务器（两种协议都支持）

- **精选服务器**：从「MCP 服务器 → 精选服务器」添加工作区文件、AWS 文档或 GitHub 只读连接。目录内置，工具仍按审批设置运行。
- **本地 stdio**：在内置 Alpine Linux 里直接跑 `npx -y @modelcontextprotocol/server-xxx`、`uvx xxx` 或任意命令 + 参数 + 环境变量；npm / PyPI 自动选国内镜像；崩溃自动重启（有上限），空闲自动停进程。
- **远程 HTTP**：Streamable HTTP（会话 ID、SSE 流式响应）与旧版 HTTP+SSE 自动探测回退；自定义请求头（Bearer token）；OAuth 2.1（动态注册 + PKCE，浏览器授权）。
- 工具动态注册给 AI（`mcp__服务器__工具`，服务器工具变化即时刷新），资源与提示词也能读；默认逐次审批，可把服务器设为信任。AI 能用 `mcp_add` 等工具帮你全自动添加；可直接粘贴 Claude Desktop / Cursor 的 `mcpServers` 配置。密钥用 Android Keystore 加密；远程只连 https 公网地址，不碰局域网。

### 插件市场（国内可用）
- 浏览、安装、更新 DSH 插件；下载全部由 App 完成：索引按 jsDelivr 多线路 → unpkg → npmmirror 依次回退，插件包对 npmmirror / npm 官方 / 腾讯云 / 华为云 registry 测速排序并校验完整性（SHA-512 SRI），缺 npm 时 Alpine 镜像自动选阿里云 / 清华 / 中科大。
- 修正 DSH 预发布版本号导致的大量误判「不兼容」；AI 也能调用市场工具帮你装插件。

### 本地工作台与设备自动化

- 「设置 → 工作台」可用饮水、开支、习惯记录器、偏好记忆、演示转技能及用量报表。
- 「定时任务 → 设备事件触发器」可配置通知、Wi-Fi、电量、充电与试跑。触发后在独立会话处理。
- 「设置 → 屏幕助手」可申请系统助手角色，将截图或圈选带入对话。
- 详情见 [m2.34 开发与验收说明](docs/m2.34-local-workbench.md)。

### 离线分享与自有设备协作

- 会话可保存为无水印打印用途的 A4 PDF，分页保留对话正文与可选择的文字。
- 在工具台连接自有电脑的原版 DSH。用 HTTPS 或手动建立的 SSH 隧道访问手机端的回环端口。
- 手机与已配对的电脑可交换加密任务和结果文件，用户确认后再把任务带入对话。
- 虚拟屏可录制带候选参数的操作演示。具体入口见 [m2.35 使用与验收](docs/m2.35-zero-cost.md)。

### 内核秒连接
- proot seccomp 加速 + Node 编译缓存 + 预加载定时落盘，三档启动（加速 / 兼容 / 旧版）失败自动降档；进程一启动就后台预热内核；后台保活时长可设。
- 内核未连上时也能立即打开任意会话看历史，消息排队连上自动发。

### 其它
- 无审批档 / 审批档、插话、停止与撤回、会话管理、模型自带联网搜索、语音输入、横屏 / 平板侧栏常驻、动效强度四档、深浅色主题。
- 应用内检查更新（只查本仓库 Releases，下载后校验大小、SHA-256、包名、版本号与签名）。

各版本的详细设计、根因分析和待真机验证项见 [docs/](docs/) 和 [CHANGELOG.md](CHANGELOG.md)。

## 安装

1. 在 [最新 Release](https://github.com/sensei916/hoshino-harness-android/releases/latest) 下载 **arm64-v8a APK**。
2. 系统要求：**Android 10 及以上**（minSdk 29，targetSdk 37）。开发与真机测试主要在小米澎湃 OS（Android 16）上进行。
3. 允许「安装未知来源应用」后安装。从 0.2.1-m2.11 及之后的版本升级：**直接覆盖安装，不要卸载**（签名证书 SHA-256 `6189d0fefa988eb5153bbd5557e68c4d06754ff2d482bbf2209f285fae3c4502`）。0.2.1-m2.10 及更早使用旧证书，需卸载后重装（会清空本机数据）。
4. 首次启动会解压内置 Linux 环境并启动内核，之后在设置里添加你的模型服务（协议、base URL、模型、API Key），等顶栏显示已连接即可对话。

**会用到的权限**（都在用到时再申请，可随时关闭）：
- 通知（前台服务、配对填码）、麦克风（语音输入）、安装应用（应用内更新）。
- 手机操作需要：**无障碍服务**（读屏与悬浮层）+ **无线调试配对一次**（内置助手，用于虚拟屏与系统命令，也可用 Shizuku）。
- 通知管理需要通知使用权（可经内置助手自动授予）。root 通道可选，不是必须。

## 下载

M3 测试版为 `0.3.0-m3-test.2`（新增 phone_media，见 [m3.2 说明](docs/m3.2-phone-media.md)），使用说明和验收范围见 [M3 测试版说明](docs/m3.md)。

最新已发布安装包以 [Releases](https://github.com/sensei916/hoshino-harness-android/releases/latest) 为准。

| 版本 | versionCode | 日期 | 亮点 | APK |
|---|---|---|---|---|
| [0.3.0-m3-test.2](https://github.com/sensei916/hoshino-harness-android/releases/tag/v0.3.0-m3-test.2) | 248 | 2026-12-04 | M3 测试版 · phone_media：AI 读任意 App 正在播放、播放控制 / 单 App 音量、手电筒、振动、本机朗读 | [APK（76.7 MB）](https://github.com/sensei916/hoshino-harness-android/releases/download/v0.3.0-m3-test.2/Hoshino-Harness-0.3.0-m3-test.2-arm64-v8a.apk) |
| [0.2.1-m2.31](https://github.com/sensei916/hoshino-harness-android/releases/tag/v0.2.1-m2.31) | 241 | 2026-12-03 | MCP 客户端：stdio + Streamable HTTP + 旧版 SSE 自动回退、OAuth 2.1、导入 Claude Desktop / Cursor 配置 | [APK（75.3 MB）](https://github.com/sensei916/hoshino-harness-android/releases/download/v0.2.1-m2.31/Hoshino-Harness-0.2.1-m2.31-arm64-v8a.apk) |
| [0.2.1-m2.30](https://github.com/sensei916/hoshino-harness-android/releases/tag/v0.2.1-m2.30) | 240 | 2026-12-03 | phone_data：AI 直接查联系人、通话记录、短信验证码、日历 | [APK（74.9 MB）](https://github.com/sensei916/hoshino-harness-android/releases/download/v0.2.1-m2.30/Hoshino-Harness-0.2.1-m2.30-arm64-v8a.apk) |
| [0.2.1-m2.29.1](https://github.com/sensei916/hoshino-harness-android/releases/tag/v0.2.1-m2.29.1) | 239 | 2026-12-02 | 应用内更新与全部链接迁移到新仓库 sensei916/hoshino-harness-android | [APK（74.9 MB）](https://github.com/sensei916/hoshino-harness-android/releases/download/v0.2.1-m2.29.1/Hoshino-Harness-0.2.1-m2.29.1-arm64-v8a.apk) |
| [0.2.1-m2.29](https://github.com/sensei916/hoshino-harness-android/releases/tag/v0.2.1-m2.29) | 238 | 2026-12-02 | Codex 式步骤流 + 白底主题 + 插件市场（国内多源下载） | [APK（74.9 MB）](https://github.com/sensei916/hoshino-harness-android/releases/download/v0.2.1-m2.29/Hoshino-Harness-0.2.1-m2.29-arm64-v8a.apk) |
| [0.2.1-m2.28](https://github.com/sensei916/hoshino-harness-android/releases/tag/v0.2.1-m2.28) | 237 | 2026-12-02 | phone_intent：AI 直接设闹钟、导航、开设置页、分享、写剪贴板等系统动作 | [APK（74.4 MB）](https://github.com/sensei916/hoshino-harness-android/releases/download/v0.2.1-m2.28/Hoshino-Harness-0.2.1-m2.28-arm64-v8a.apk) |
| [0.2.1-m2.27](https://github.com/sensei916/hoshino-harness-android/releases/tag/v0.2.1-m2.27) | 236 | 2026-12-01 | 修复添加图片后悬浮球消失；全局崩溃记录；悬浮层状态机 | [APK（74.4 MB）](https://github.com/sensei916/hoshino-harness-android/releases/download/v0.2.1-m2.27/Hoshino-Harness-0.2.1-m2.27-arm64-v8a.apk) |
| [0.2.1-m2.26](https://github.com/sensei916/hoshino-harness-android/releases/tag/v0.2.1-m2.26) | 235 | 2026-12-01 | 悬浮卡添加照片 / 文件 / 此刻屏幕，四角自由缩放，灵动岛式形变 | [APK（74.3 MB）](https://github.com/sensei916/hoshino-harness-android/releases/download/v0.2.1-m2.26/Hoshino-Harness-0.2.1-m2.26-arm64-v8a.apk) |
| [0.2.1-m2.25](https://github.com/sensei916/hoshino-harness-android/releases/tag/v0.2.1-m2.25) | 234 | 2026-12-01 | 虚拟屏全前端重做，悬浮球圆角闪烁治本 | [APK（74.2 MB）](https://github.com/sensei916/hoshino-harness-android/releases/download/v0.2.1-m2.25/Hoshino-Harness-0.2.1-m2.25-arm64-v8a.apk) |
| [0.2.1-m2.24](https://github.com/sensei916/hoshino-harness-android/releases/tag/v0.2.1-m2.24) | 233 | 2026-12-01 | AI 通知管理：读取 / 清除 / 点开 / 点按钮 / 直接回复 | [APK（74.2 MB）](https://github.com/sensei916/hoshino-harness-android/releases/download/v0.2.1-m2.24/Hoshino-Harness-0.2.1-m2.24-arm64-v8a.apk) |
| [0.2.1-m2.23](https://github.com/sensei916/hoshino-harness-android/releases/tag/v0.2.1-m2.23) | 232 | 2026-11-30 | 设计收敛：分段选择撑满修复、配色克制、新图标、极简悬浮球 | [APK（74.1 MB）](https://github.com/sensei916/hoshino-harness-android/releases/download/v0.2.1-m2.23/Hoshino-Harness-0.2.1-m2.23-arm64-v8a.apk) |
| [0.2.1-m2.22](https://github.com/sensei916/hoshino-harness-android/releases/tag/v0.2.1-m2.22) | 231 | 2026-11-30 | 内核秒连接：proot seccomp 加速 + Node 编译缓存，进程启动即预热 | [APK（74.1 MB）](https://github.com/sensei916/hoshino-harness-android/releases/download/v0.2.1-m2.22/Hoshino-Harness-0.2.1-m2.22-arm64-v8a.apk) |
| [0.2.1-m2.21](https://github.com/sensei916/hoshino-harness-android/releases/tag/v0.2.1-m2.21) | 230 | 2026-11-30 | 虚拟屏操作提速 + 全新设计系统与动效强度 | [APK（74.0 MB）](https://github.com/sensei916/hoshino-harness-android/releases/download/v0.2.1-m2.21/Hoshino-Harness-0.2.1-m2.21-arm64-v8a.apk) |
| [0.2.1-m2.20](https://github.com/sensei916/hoshino-harness-android/releases/tag/v0.2.1-m2.20) | 229 | 2026-11-30 | App 知识库：AI 自学习每个 App 的操作经验 | [APK（73.9 MB）](https://github.com/sensei916/hoshino-harness-android/releases/download/v0.2.1-m2.20/Hoshino-Harness-0.2.1-m2.20-arm64-v8a.apk) |
| [0.2.1-m2.19](https://github.com/sensei916/hoshino-harness-android/releases/tag/v0.2.1-m2.19) | 228 | 2026-11-29 | 悬浮球迷你对话卡（Mika 式），有虚拟屏时直接显示画面 | [APK（73.9 MB）](https://github.com/sensei916/hoshino-harness-android/releases/download/v0.2.1-m2.19/Hoshino-Harness-0.2.1-m2.19-arm64-v8a.apk) |
| [0.2.1-m2.18](https://github.com/sensei916/hoshino-harness-android/releases/tag/v0.2.1-m2.18) | 227 | 2026-11-29 | 虚拟屏后台隔离：音频焦点隔离、同 App 让行、保活；悬浮面板精简 | [APK（73.9 MB）](https://github.com/sensei916/hoshino-harness-android/releases/download/v0.2.1-m2.18/Hoshino-Harness-0.2.1-m2.18-arm64-v8a.apk) |
| [0.2.1-m2.17](https://github.com/sensei916/hoshino-harness-android/releases/tag/v0.2.1-m2.17) | 226 | 2026-11-29 | 澎湃 OS 免 root 冻结系统应用（PackageInstaller API，保留数据） | [APK（73.9 MB）](https://github.com/sensei916/hoshino-harness-android/releases/download/v0.2.1-m2.17/Hoshino-Harness-0.2.1-m2.17-arm64-v8a.apk) |
| [0.2.1-m2.16](https://github.com/sensei916/hoshino-harness-android/releases/tag/v0.2.1-m2.16) | 225 | 2026-11-29 | 无线配对重做：不用 mDNS、不扫局域网，本机 127.0.0.1 端口自动探测 | [APK（73.9 MB）](https://github.com/sensei916/hoshino-harness-android/releases/download/v0.2.1-m2.16/Hoshino-Harness-0.2.1-m2.16-arm64-v8a.apk) |
| [0.2.1-m2.15](https://github.com/sensei916/hoshino-harness-android/releases/tag/v0.2.1-m2.15) | 224 | 2026-11-29 | AI 全自动玩机：android-tweaks 内核插件（phone_apps / phone_tweak / phone_setting 等） | [APK（73.9 MB）](https://github.com/sensei916/hoshino-harness-android/releases/download/v0.2.1-m2.15/Hoshino-Harness-0.2.1-m2.15-arm64-v8a.apk) |
| [0.2.1-m2.14](https://github.com/sensei916/hoshino-harness-android/releases/tag/v0.2.1-m2.14) | 223 | 2026-11-29 | 玩机工具箱：冻结 / 挂起 / 禁后台 / 卸载与恢复系统应用、自动冻结 | [APK（74.6 MB）](https://github.com/sensei916/hoshino-harness-android/releases/download/v0.2.1-m2.14/Hoshino-Harness-0.2.1-m2.14-arm64-v8a.apk) |
| [0.2.1-m2.13](https://github.com/sensei916/hoshino-harness-android/releases/tag/v0.2.1-m2.13) | 222 | 2026-11-29 | 会话回放离线网页导出；横屏 / 平板 / 折叠屏侧栏常驻 | [APK（74.5 MB）](https://github.com/sensei916/hoshino-harness-android/releases/download/v0.2.1-m2.13/Hoshino-Harness-0.2.1-m2.13-arm64-v8a.apk) |
| [0.2.1-m2.12](https://github.com/sensei916/hoshino-harness-android/releases/tag/v0.2.1-m2.12) | 221 | 2026-11-29 | 悬浮球显示本次任务步数与状态，淡出后吸边半隐藏 | [APK（74.5 MB）](https://github.com/sensei916/hoshino-harness-android/releases/download/v0.2.1-m2.12/Hoshino-Harness-0.2.1-m2.12-arm64-v8a.apk) |
| [0.2.1-m2.11](https://github.com/sensei916/hoshino-harness-android/releases/tag/v0.2.1-m2.11) | 220 | 2026-11-29 | 悬浮球显示方式：智能 / 常驻 / 关闭，完成闪 ✓，下拉快捷开关 | [APK（74.4 MB）](https://github.com/sensei916/hoshino-harness-android/releases/download/v0.2.1-m2.11/Hoshino-Harness-0.2.1-m2.11-arm64-v8a.apk) |

0.2.1-m2.10 及更早的版本发布在已被封的旧仓库，本仓库没有它们的 APK（tag 与源码历史保留），见 [CHANGELOG.md](CHANGELOG.md#更早版本本仓库无-apk-附件)。

## 与同类项目对比

以下竞品信息来自它们仓库首页 README（[DSH Go](https://github.com/ccch1mneyyy/dsh-go)、[Mika](https://github.com/wangzan101/Mika)，2026-12-02 查阅），README 没写的标「未公开」；各项目更新很快，以对方最新说明为准。

| 维度 | **Hoshino Harness** | **DSH Go** | **Mika** |
|---|---|---|---|
| 开源许可 | MIT | AGPL-3.0（`sdk/`、`examples/` 为 MIT；名称、标识与吉祥物不在授权内） | Apache-2.0 |
| 界面技术 | Kotlin + Jetpack Compose | Flutter + Android Kotlin（iOS 开发中） | 未公开（README 未说明） |
| Agent 内核 | 原版 DeepSeek Harness + Cordis，跑在 App 内 proot Alpine | DeepSeek Harness（DSH 引擎），App 内 Ubuntu + Node.js 运行环境（PRoot） | 自带 Agent；每个对话一个 Linux 沙箱（arm64）跑 Python / Node / shell |
| 远程主机 | 不支持（只在本机运行） | 支持：SSH 或 DSHarness Remote 连电脑 / 服务器上的 DSH | 电脑上的 Claude Code / Codex 可给手机派任务；微信、飞书远程下发 |
| 后台操作 App | ✅ 独立虚拟屏；音频焦点隔离、同 App 让行、保活；随时接管 | ✅ 手机操控（读屏、点按、输入）；「不打扰模式」需 Android 14+ 与 Shizuku 或自连 ADB，实现方式未公开 | ✅ 独立后台屏（操作 App 需 Android 12+，推荐 14+） |
| 悬浮入口 | 悬浮球 + 迷你对话卡（看虚拟屏画面、接管、附件、自由缩放） | 桌宠（Deepy / 鲸娘）可显示到 App 外；悬浮对话未公开 | 悬浮胶囊：「问这个屏幕」、小窗实时画面；长按电源键唤起 |
| 过程可视化 | Codex 式步骤流（动词摘要、实时计时、自动折叠、内联审批）；离线 HTML 回放 | 过程折叠成一行；分享卡；对话回放链接（端到端加密） | 回放每一步点了 / 输入了什么；按天、按服务商的 token 用量 |
| 插件生态 | DSH 插件市场；国内多源下载与完整性校验；AI 可调用市场工具 | 原生插件界面（工具卡、表单、面板），提供 SDK、教程、示例 | MCP 服务器（引导配置）与插件；飞书机器人 |
| 推理等级 | ✅ 7 档滑块（关…Max + Ultra）；Ultra = Max + 并行子代理（并发上限、子代理保底「高」）；不支持推理参数的模型用提示词分档，每个模型都可选；AI 可查询 / 设置 | 未公开（README 未提） | 未公开（README 未提） |
| MCP | ✅ stdio + Streamable HTTP + 旧版 SSE 自动回退；OAuth 2.1；导入 Claude Desktop / Cursor 配置；AI 可自行添加 | 未公开 | MCP 服务器（引导配置） |
| 国内网络 | 插件索引 / 包 / Alpine 镜像均有国内源与自动回退；国内不开代理可连 | 未公开 | 更新检查支持更新镜像（可编辑）；其余未公开 |
| 免 root 系统能力 | 澎湃 OS 免 root 冻结系统应用、挂起、禁后台、权限管理、20+ 系统开关；可选 root 通道 | 免 Root、免 Termux 运行环境；厂商后台放行引导（vivo / 小米 / 华为 / 荣耀 / OPPO） | 免 root，无线调试配对一次 |
| 通知 / 系统动作 | 通知读 / 清 / 点 / 按钮 / 回复；`phone_data`（联系人、通话记录、短信验证码、日历读写）；`phone_intent`（闹钟、导航、设置页、分享、剪贴板、任意 intent） | 未公开 | 读写短信、日历、联系人，勿扰，App 使用统计；AI 代接 / 拨打电话 |
| 自学习 | App 知识库（AI 自动沉淀每个 App 的经验） | 未公开 | 偏好记忆；演示一次变技能；内置几十个 App / 网站知识 |
| 模型支持 | Anthropic 与 OpenAI 兼容协议自填；ChatGPT 订阅登录；局域网 Ollama | 可切换模型（预设列表未公开） | 20+ 服务商预设 + 自定义；ChatGPT、xAI、OpenRouter 账号登录 |
| 界面语言 | 简体中文 | 中文、英文 | 13 种语言 |
| 最低系统 | Android 10（arm64-v8a） | Android 8（arm64 / x86_64） | 聊天 Android 10；操作 App Android 12 |
| 遥测 | 无 | 匿名使用统计默认开启，可关闭 | 无服务器，更新检查只连 GitHub 与更新镜像 |

Hoshino 目前还**没有**的：英文界面、远程主机、通话代接、iOS 版——都在路线图里。

## 从源码构建

- 环境：JDK 21、Android SDK `platforms;android-37.0` + `build-tools;36.0.0`，`local.properties` 写 `sdk.dir`。aarch64 Linux 需换用静态 aarch64 版 aapt2 并设 `android.aapt2FromMavenOverride`。
- 运行时资产（内核 `kernel/arm64-v8a.txz`、`jniLibs`、licenses）被 `.gitignore` 排除，需要从 APK 或接手包里拷到 `app/src/main/assets/` 与 `app/src/main/jniLibs/`；完整从零构建 rootfs 见 `rootfs/prepare.py`。
- 出包（只出 arm64）：

```sh
export HOSHINO_SIGNING_STORE=<你自己的 keystore>
./gradlew --no-daemon -x verifyKernelAssets \
  -x lintVitalAnalyzeArm64Fast -x lintVitalArm64Fast -x lintVitalReportArm64Fast \
  :app:assembleArm64Fast
# 产物：app/build/outputs/apk/arm64/fast/app-arm64-fast.apk
```

- 单测：`./gradlew -x verifyKernelAssets :app:testArm64DebugUnitTest --tests 'app.hoshino.harness.phone.*' --tests 'app.hoshino.harness.ui.*'`
- 改内核插件（TypeScript，`plugins/` 与 `node-host/`）：`tsc -p node-host` 后用 `python3 tools/repack-kernel.py <node-host/dist>` 重打内核包。
- 每次提交后 `python3 tools/package-source.py` 生成 APK 内置的源码包（每个 APK 都带一份对应源码）。
- 用自己的 keystore 签出的包与官方包签名不同，不能覆盖安装官方版本。签名密钥不在仓库里，也请不要提交。

项目约定见 [AGENTS.md](AGENTS.md)（不 fork DSH 内核、能力插件化、默认要审批、无遥测）。

## 致谢与许可

- 本项目以 [MIT](LICENSE) 许可发布。
- [DeepSeek Harness](https://github.com/deepseek-ai/deepseek-harness) 与 Cordis：Hoshino 运行的内核，保持原版。
- [Mika](https://github.com/wangzan101/Mika)（Apache-2.0）：部分界面、悬浮层与更新逻辑参考或派生自 Mika，已在对应源文件头注明（[licenses/mika-LICENSE](licenses/mika-LICENSE)）。
- [OpenAI Codex](https://github.com/openai/codex)（Apache-2.0）：步骤流的命令归类参考 Codex（[licenses/](licenses/)）。
- 其余第三方组件与许可见 [THIRD_PARTY.md](THIRD_PARTY.md)、[THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)、[docs/third-party.md](docs/third-party.md)。

Hoshino Harness 是社区项目，与 DeepSeek、DSH Go、Mika 均无关联。AI 可能出错，操作手机会产生真实影响；重要操作请保留审批。
