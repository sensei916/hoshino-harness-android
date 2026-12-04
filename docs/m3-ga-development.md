# M3 GA 开发验收

此文档记录 M3 GA 蓝图的实现范围与验收条件。正式版为 `0.3.0`（versionCode 249），在开发验收构建 `0.3.0-m3-ga-dev.1` 的基础上合入了 `phone_media` 媒体工具（见 [m3.2-phone-media.md](m3.2-phone-media.md)）。Android APK 为 `dev.hoshino.app`，运行时沿用未修改的 DSH 0.2.2-alpha.2。应用使用用户自己的服务，功能无需开发者托管。

## 入口与实现范围

| 领域 | 已实现 | 验收条件或剩余工作 |
|---|---|---|
| 虚拟屏接管 | 人工等待有独立状态，保留虚拟屏触摸和输入；主界面和悬浮卡可完成后续跑。操作摘要隐藏原始指令，可在设置里显示调试步骤 | 在真机实际触发登录、黑屏及接管，验证触摸、IME、停止、移到主屏和续跑。英文文案覆盖还需核对 |
| MCP 原生画布 | MCP 工具图片与已注册资源接入 Kotlin 原生视图，可从全屏、聊天小窗或悬浮卡查看。声明 `hoshino_viewport_input` 的服务支持点按、双击、长按右键、滚动、拖拽及文字输入；可由服务返回新帧刷新。支持 `virtual_screen_push_frame` | 在实际云电脑服务上测试输入与坐标误差。任意 MCP 工具签名自动适配及连续视频流接入仍待实现 |
| MCP 生命周期 | 远程 WoL、HTTPS 钩子、健康探测、并发唤醒合并、指数退避、首帧资源和可选休眠；本地 stdio 沿用按需启动。唤醒配置加密存储 | 实际硬件 WoL、SSH/主机专用 API、真实电源状态回读与完整恢复仍待验证。已有唤醒工具会在 MCP 服务器配置后注册 |
| 玩机与安全 | 组件列出、敏感权限声明检查、组件修改快照与回读；场景刷新率和动画配置及还原；ART 编译；本地单 VPN 应用拦截；保留 M3 测试版的 DPI 回滚与安装包检查 | 上游安全护盾源码已定位，但未移植其特权栈与守护实现。性能工具上游源码仍需确认。厂商私有自启、根权限调度、防锁机行为识别和 Root 防火墙仍有缺口。切换网络时的本地 VPN 行为须真机测量 |
| 自定义连接器 | REST 与 JSON 请求、JSON 形式的 GraphQL 和出站 Webhook、OpenAPI 3.x / Swagger 2.0 与单条 cURL 导入、读请求限流重试与输出脱敏。支持 Bearer、Basic、Header、Query、HMAC 与公共客户端 OAuth PKCE。GitHub 模板、手动测试及 Cordis 流程复用 | 尚需测试真实账号授权和写入；双向 Webhook、SSE/WebSocket 连接器及其余蓝图模板仍待实现。不是所有 OAuth 服务都接受动态端口的回环回调 |
| 迁移与体验 | 加密配置胶囊、设备体检、纯黑主题。胶囊包含会话与工作流备份、工作台、MCP、连接器、自动化及玩机还原点。恢复前在本机另存原有备份 | 模型供应商密钥依照原有 Keystore 约束仍需在新设备重新填写。须进行 m2.35、Beta 覆盖安装和跨设备恢复实测。120 Hz P99 < 8.3 ms、冷启动、内存、功耗及折叠屏体验须真机验收 |

## 配置示例

MCP 详情 → 唤醒和休眠可保存以下 JSON。请填写自有设备的地址，避免将真实凭据写入文档或流程。

```json
{
  "wake": [{"kind":"wol","mac":"00:11:22:33:44:55","host":"255.255.255.255"}],
  "health": {"url":"https://example.com/health"},
  "sleep": {"url":"https://example.com/sleep","method":"POST"},
  "idleMs": 300000,
  "deadlineMs": 90000,
  "firstFrame": "screen://desktop"
}
```

`kind: "hook"` 支持 `method`、`headers`、`body`、`status`、`contains` 和 `hmacKey`。授权过的本机 HTTP 使用回环地址；其他钩子使用 HTTPS。工具可用时，先用 `mcp_health` 查看状态，再执行 `mcp_wake` 或 `mcp_sleep`。

防火墙启用后，只把匹配规则的应用纳入本地 VPN 并丢弃相应数据包，不设上游。它使用 Android 的单个 VPN 槽位。系统未提供当前网络类型时，保守执行 Wi-Fi 或蜂窝拦截规则。不要把系统默认 VPN 或常驻要求视为已验证能力。

加密胶囊采用 600,000 轮 PBKDF2-HMAC-SHA256 派生 AES-256-GCM 密钥。按块验证顺序、内容及结束标志。载入过程先验证整个胶囊；通过后才启动恢复。

## 复测

- Node：在 `node-host` 执行 `npm ci`、`npm run build`、`npm test`。不申请真实模型访问时会跳过依赖真实供应商的用例。
- Android：JDK 21、Android SDK 37.0 和 Gradle 9.4.1。准备 ARM64 运行时再执行 `./gradlew :app:assembleArm64Fast :app:testArm64DebugUnitTest :core-bridge:testDebugUnitTest`。双 ABI 验证需同时准备 x86_64 运行时。
- 真机体验可以先跑仓库的 `tools/phone-bench/`，再用实际工作流测 m2.35/Beta 覆盖安装、120 Hz、各厂商系统与远程连接。报告中记录机型、系统版本、APK 签名、构建提交和原始测量结果。
- 游龙安全护盾来源核对：[iill392/youlong-security](https://github.com/iill392/youlong-security)，提交 `36be20e4ecf091cd6abec13d7cbd8e9e0c3d086e`。该项目 README 说明自有代码使用 Apache-2.0，特权框架的部分改动使用 MPL-2.0。当前分支未复制代码或二进制。性能工具可见[产品下载页](https://www.youlongtool.cn/)，须补齐独立开源源码和许可证证据后再评估移植。
