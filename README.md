# Hoshino Harness

> **288 测试分支（`0.3.2-m3.6-visible.5`，versionCode 288）** 在完全保留 286/287 无审批（`none`）默认与跨 App 后台虚拟屏自由操作的基础上，将快速层升级为**去名字依赖的全模型协议级适配**：按 Responses / Chat / Anthropic / Gemini 协议与响应观测 + 路由级 400 学习降级触发，自定义中转站任意 `base_url` 与任意模型别名全链路走通；补齐 Anthropic `cache_control` ≤4 断点与机械步 thinking 分档、Gemini `thinkingBudget`/`thinkingLevel` 分档与隐式缓存前缀对齐、OpenAI 兼容国产模型（DeepSeek/Qwen/GLM）探测式推理降档，以及全模型缓存对齐淘汰与 Android 富树 768px 辅助图分级。详见[288 全模型适配说明](docs/all-model-adapt-288.md)、[287 GPT 提速说明](docs/gpt-speed-287.md)与[286 自由控制说明](docs/free-control-286.md)。

**一部手机就是一台 AI 工作站。** Hoshino 在手机里自带完整的 Linux 与 Agent 内核，AI 能在后台的独立屏幕上替你操作 App，也能直接调用通知、联系人、日历、媒体、系统设置等手机能力。免 root，免电脑，模型和数据都由你自己掌握。

[![最新版本](https://img.shields.io/github/v/release/sensei916/hoshino-harness-android?label=%E6%9C%80%E6%96%B0%E7%89%88%E6%9C%AC)](https://github.com/sensei916/hoshino-harness-android/releases) ![Android 10+](https://img.shields.io/badge/Android-10%2B-3DDC84?logo=android&logoColor=white) ![arm64-v8a](https://img.shields.io/badge/ABI-arm64--v8a-555) [![MIT](https://img.shields.io/badge/License-MIT-blue)](LICENSE)

**[下载 0.3.2-m3.4 安装包](https://github.com/sensei916/hoshino-harness-android/releases/latest)** · [使用说明](docs/m3.md) · [稳定性说明](docs/m3.4-stability.md) · [更新日志](CHANGELOG.md)

---

## 为什么是 Hoshino

- **真正跑在手机上。** 内核、工具和 MCP 服务器都在 App 自带的 Linux 环境里运行，不需要电脑常开，也不依赖任何中转服务器。
- **不打扰你用手机。** AI 在一块独立的后台屏幕上工作，声音、焦点互不干扰；你随时可以看画面、接管、再交还。
- **手机能力全部开放。** 每一项系统能力都是一个 AI 可直接调用的工具，配合审批规则，想放多宽由你决定。
- **开放与可控。** MIT 开源，自带模型与 API Key，没有遥测；每个安装包都内置对应源码。

## 能做什么

### 后台屏幕操作
- 在独立虚拟屏上打开、点击、输入、滑动，结合读屏、本机 OCR 与截图判断下一步；支持多步批处理与增量观察。
- 你在主屏打开同一个 App 时，AI 自动让行，等你离开再继续。
- 可全屏或小窗查看，随时接管、交还；帧率、方向、分辨率可调。
- 遇到登录、验证码或黑屏时，任务进入「等待你处理」：在虚拟屏或悬浮卡里直接点按、输入，处理完一键交还 AI 续跑；操作摘要默认隐藏原始指令。

### 随叫随到的悬浮入口
- 悬浮球显示任务进度与状态，点开即是迷你对话卡：继续对话、看实时画面、发图片 / 文件 / 当前屏幕。
- 卡片可自由缩放，球与卡片之间平滑形变。

### 看得见的执行过程
- 每一轮回答展开成清晰的步骤列表：做了什么、用了多久、输出了什么，结束后自动收起；审批与提问就在步骤里处理。
- 会话可导出离线回放网页或 A4 PDF，自动去除密钥。

### 推理等级与 Ultra
- 七档推理滑块：关、低、中、高、超高、Max、Ultra，每个模型都能用。
- **Ultra** 在最高推理的基础上自动拆分任务、并行派出子代理，汇总交叉核对后再回答。

### 手机能力工具
| 能力 | 工具 |
|---|---|
| 操作 App、读屏、截图 | `phone_*`、`phone_do_steps` |
| 系统动作：闹钟、导航、设置页、分享、剪贴板、任意 intent | `phone_intent` |
| 通知：读取、筛选验证码、点开、按钮、直接回复 | `phone_notifications`、`phone_notification_act` |
| 联系人、通话记录、短信验证码、日历 | `phone_data` |
| 正在播放、播放控制、单 App 音量、手电筒、振动、朗读 | `phone_media` |
| 应用管理、系统开关、权限、DPI 与分辨率（可回滚） | `phone_apps`、`phone_tweak`、`phone_setting` |
| 每个 App 的操作经验，越用越熟 | `phone_app_note_*` |

### 免 root 玩机
- 冻结 / 解冻、挂起、限制后台、批量操作并可一键恢复；在澎湃 OS 上也能免 root 冻结系统应用。
- 应用组件查看与开关（改前自动快照、改后回读）、按场景调刷新率与动画并可还原、ART 预编译。
- 端侧联网拦截：用本机 VPN 槽位按应用、按 Wi-Fi / 蜂窝丢弃数据包，不经任何上游服务器。
- 无线调试只连本机，配对一次即可。

### MCP 与插件
- MCP 客户端：本地 stdio 与远程 Streamable HTTP（含旧版 SSE），OAuth 2.1，可直接导入常见的 `mcpServers` 配置；AI 能自行添加服务器。
- MCP 原生画布：工具截图与资源用原生视图显示，可全屏、小窗或在悬浮卡里看；声明操控协议的服务支持点按、拖拽、滚动与文字输入。
- MCP 设备唤醒与休眠：Wake-on-LAN、HTTPS 钩子、健康探测、并发唤醒合并与退避，空闲自动休眠；配置加密保存。
- 自定义连接器：把任意 REST / GraphQL / Webhook 接成 AI 工具，可导入 OpenAPI、Swagger 或一条 cURL；支持 Bearer、Basic、HMAC 与 OAuth PKCE，输出自动脱敏。
- DSH 插件市场：国内多源下载、完整性校验。

### 工作流与自动化
- 联动流程：把多个工具串成固定流程，可从 JSON / YAML 导入，运行成功后一键存为技能。
- 设备触发器：定时、指定通知、Wi-Fi、电量、充电，自动运行流程。
- 演示转技能：在虚拟屏上做一遍，保存为可回放的流程。
- 本地记忆与工作台记录，由 Android Keystore 加密保存在本机。

### 迁移与体检
- 加密配置胶囊：会话与工作流备份、工作台、MCP、连接器、自动化和玩机还原点打成一个加密文件（PBKDF2 60 万轮 + AES-256-GCM），换机一次导入；恢复前自动另存本机原有备份。
- 设备体检页：一屏查看内核与插件、系统通道、后台电池限制、已配置连接器和近期崩溃，可一键重启内核或跳到对应设置。
- 纯黑主题，适合 OLED 屏。

### 与自己的电脑协作
- 连接你自己电脑上的 DSH，浏览与管理会话。
- 手机与电脑通过加密任务文件互派任务，无需第三方托管。

## 下载

当前版本：**0.3.2-m3.4**（versionCode 251，稳定性修订版，以改善非上游原因的报错为主），见 [Releases](https://github.com/sensei916/hoshino-harness-android/releases/latest)。更新内容见 [更新日志](CHANGELOG.md)，稳定性机制见 [docs/m3.4-stability.md](docs/m3.4-stability.md)。

## 安装

1. 在 [Releases](https://github.com/sensei916/hoshino-harness-android/releases) 下载 `arm64-v8a` 安装包，需要 Android 10 及以上。
2. 首次启动会解压内置环境并启动内核，然后在设置里填入你的模型服务（协议、地址、模型、API Key）。
3. 升级请直接覆盖安装。官方签名证书 SHA-256：`6189d0fefa988eb5153bbd5557e68c4d06754ff2d482bbf2209f285fae3c4502`。

权限都在用到时才申请：无障碍（读屏与悬浮层）、一次无线调试配对（虚拟屏与系统命令，也可用 Shizuku）、通知使用权（通知与媒体）。root 可选。

## 从源码构建

- JDK 21，Android SDK `platforms;android-37.0`、`build-tools;36.0.0`。
- 内核包、`jniLibs` 与许可文件不在仓库中，可从安装包取出放入 `app/src/main/assets/` 与 `app/src/main/jniLibs/`；从零构建见 `rootfs/prepare.py`。
- 出包：

```sh
export HOSHINO_SIGNING_STORE=<你自己的 keystore>
./gradlew --no-daemon -x verifyKernelAssets \
  -x lintVitalAnalyzeArm64Fast -x lintVitalArm64Fast -x lintVitalReportArm64Fast \
  :app:assembleArm64Fast
```

- 内核插件位于 `plugins/` 与 `node-host/`（TypeScript），修改后用 `tools/repack-kernel.py` 重新打包。
- 开发约定见 [AGENTS.md](AGENTS.md)。

## 许可与致谢

Hoshino Harness 以 [MIT](LICENSE) 许可发布。内核使用原版 [DeepSeek Harness](https://github.com/deepseek-ai/deepseek-harness) 与 Cordis。部分界面与命令归类代码参考了 Apache-2.0 许可的开源项目，已在源文件头注明，许可文本见 [licenses/](licenses/)；其余第三方组件见 [THIRD_PARTY.md](THIRD_PARTY.md)。

Hoshino Harness 是独立的社区项目，与 DeepSeek 无关联。AI 可能出错，操作手机会产生真实影响，重要操作请保留审批。
