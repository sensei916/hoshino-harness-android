# Hoshino Harness

让 AI 在安卓手机上帮你操作应用、整理文件、写代码。支持独立虚拟屏、离线中文语音和多任务进度查看。免 Root，无需电脑，支持 Android 10 及以上的 ARM64 设备。

**[下载 M4.5 正式版 APK（360.3 MB）](https://github.com/sensei916/hoshino-harness-android/releases/download/v0.4.0-m4.5/Hoshino-Harness-0.4.0-m4.5-arm64-v8a.apk)** · [全部发行版](https://github.com/sensei916/hoshino-harness-android/releases/latest) · [图文安装指南](docs/m4.5.md) · [更新日志](CHANGELOG.md)

第一次安装，或从 GitHub 旧版升级，请点上面的原版链接。只有已安装独立共存版（包名以 `.m4` 结尾）的用户才需要[共存版更新](https://github.com/sensei916/hoshino-harness-android/releases/download/v0.4.0-m4.5/Hoshino-Harness-0.4.0-m4.5-arm64-v8a-coexist.apk)。升级前请先备份，保留旧应用，打开 APK 点「更新」。

## 装好以后，可以这样用

| 想做什么 | 第一步 |
| --- | --- |
| 让 AI 整理资料 | 配置模型，选好工作区，试着说“把这个文件夹里的文档按主题列成一张表，先别移动文件”。 |
| 让 AI 在后台操作应用 | 按手机操作向导启用虚拟屏。主屏仍可自用，想接手时打开预览。 |
| 开口控制屏幕 | 在虚拟屏全屏预览点「语音」，说“向上滑动”。普通话指令在本机识别。[更多指令](docs/m45-phone.md) |
| 看任务进行到哪一步 | 点聊天顶部的「双核自动」→「交付控制台」→「晨报」。[任务与恢复](docs/m45-missions.md) |
| 边聊边改作品 | 打开「多窗工作台」，对照源码看 SVG 预览、三维线框或视频波形。[作品检查](docs/m45-craft.md) |

<p align="center">
  <img width="29%" alt="聊天顶部的双核菜单" src="docs/images/m45/02-menu.png">
  <img width="29%" alt="工作台查看 SVG 和源码" src="docs/images/m45/07-svg.png">
  <img width="29%" alt="运行环境显示 M4.5 Build 299" src="docs/images/m45/runtime.png">
</p>

以上为 Build 299 界面测试截图。应用内置 Codex 和 DSH，保留「双核自动」即可开始。聊天需要你自己的模型服务或本地模型，在线服务可能收费。建议按需授权，重要操作保留人工确认。

## 更多功能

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

## 安装与构建

- [安装、升级与常见问题](docs/m4.5.md) · [项目记忆](docs/m45-context.md) · [连接自己的电脑](worker-cli/README.md)
- 开发者可下载[开发资料包](https://github.com/sensei916/hoshino-harness-android/releases/download/v0.4.0-m4.5/Hoshino-Harness-M4.5-handoff.zip)和同版原版 APK，先核对[文件摘要](https://github.com/sensei916/hoshino-harness-android/releases/download/v0.4.0-m4.5/SHA256SUMS.txt)。在资料包解压目录中，按 `开始接手.md` 使用 `restore-build-inputs.py` 恢复构建资源。
- 源码归档与 APK 内置副本一致。仓库在此基础上补充公开发行说明、上手指南和截图。自行构建的未签名安装包无法直接覆盖正式版。

## 许可与致谢

Hoshino Harness 以 [MIT](LICENSE) 许可发布。内核使用原版 [DeepSeek Harness](https://github.com/deepseek-ai/deepseek-harness) 与 Cordis。部分界面与命令归类代码参考了 Apache-2.0 许可的开源项目，已在源文件头注明，许可文本见 [licenses/](licenses/)；其余第三方组件见 [THIRD_PARTY.md](THIRD_PARTY.md)。

Hoshino Harness 是独立的社区项目，与 DeepSeek 无关联。AI 可能出错，操作手机会产生真实影响，重要操作请保留审批。
