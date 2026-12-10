# Hoshino 电脑端伙伴：配对画布

手机“桌面 → 已配对画面”显示的只是这个程序自己绘制的测试画布，不是电脑桌面。画布上有一条波形、两个配色按钮和点击计数器。只读时可以看到画面；电脑机主明确开启手动点击后，在手机点 **GOLD** 会选中金色、移动光标并增加计数。电脑上的鼠标不会移动。这里没有接入 AI 工具。

## 在自己的电脑开启

需要 Python 3.10+ 和可从命令行运行的 OpenSSL 3。没有安装脚本、Python 第三方包、后台注册、云中转或账号。下面的命令从仓库根目录运行：

1. **只在电脑本机测试：** `python3 pc-bridge/companion.py --share-demo`。默认监听 `127.0.0.1:8742`，手机上的 `127.0.0.1` **不是**这台电脑。
2. **自己手机与电脑通过现有私网直连：** 把下面的示例 IP 换成电脑在该私网已分配的 IPv4。先确认手机可通过这个地址直达电脑，再在电脑的交互终端启动：
   ```sh
   python3 pc-bridge/companion.py --share-demo --host 192.168.1.23 --allow-manual-tap
   ```
   不想允许点击就删掉 `--allow-manual-tap`；同一轮配对不能从手机提权。不要开放公网端口、设置转发或创建隧道。如果端口已占用，可加 `--port 0` 让程序选择可用端口。
3. 手机进入“桌面 → 已配对画面”，输入电脑终端显示的完整配对串。它只能使用一次，120 秒失效。**不要**把串发到聊天、反馈工单或日志里。本程序不自动复制配对串，也不接受把它输出到普通管道/文件。仅通过自己信任的私密途径转移。
4. 配对成功后，最长 10 分钟自动断开。点手机的断开按钮撤销；电脑端可随时按 **Ctrl+C** 立即关闭监听和所有连接。断开、超时或退出后，要再次使用请重新启动程序并获取新串。不要复用旧串。

## 范围与数据

- 只接受明确指定并能绑定到本机的回环、RFC 1918 私网或已存在的 `100.64.0.0/10` 私网 IPv4 地址；没有设备发现、VPN 创建、代理或自动开机。默认不在局域网监听。私有地址不代表网络可信；配对认证始终必需。
- 每次启动生成临时 TLS 叶证书（IP SAN）与一次性身份。私钥在仅本用户可进入的临时目录生成，装入 TLS 上下文后删除文件。没有可复用的账号配置、长期口令或配对数据库。机主配对串钉住实际叶证书 SHA-256，手机必须同时检查有效期和字面 IP 是否匹配。所有 API 只允许 HTTPS。
- 只在机主开启分享、手机完成配对且请求帧后绘制画面。图像是 768×432 的 RGB PNG（最多 2 MiB），不录屏，不读桌面窗口。内存中仅缓存当前帧；结束租期时释放画布。从不把令牌、帧或请求内容写入应用日志。
- 手动输入只处理画布内归一化的有限坐标；没有键盘、热键、剪贴板、文件、终端、远程脚本、真实桌面控制或通用截屏入口。终端只提示是否完成配对、是否允许点击、是否结束分享。
- 此版本是 Linux 云端回环验证过的端到端功能切片，**不是** Windows/macOS 远程桌面，也不代表 Android 真机、不同路由器或防火墙均已验证。

## 手机与伙伴之间的协议

配对串（只在本地终端显示）：`hoshino-pc://pair?v=1&host=…&port=…&pin=…&code=…`。访问网络时绝不把配对码或令牌放进 URL。服务不会设置 Cookie，拒绝浏览器来源、代理身份和转发头。

| 接口 | 成功响应 |
| --- | --- |
| `POST /v1/pair`，仅 JSON `{"code":"…"}` | `200 {"token":"…","canInput":false}`；确实启用手动点击时为 true |
| `GET /v1/frame`，Bearer | `200 image/png`，`Cache-Control: no-store, max-age=0`，最多每秒 4 帧 |
| `POST /v1/input`，Bearer，仅 JSON `{"op":"tap","x":0.5,"y":0.5}` | `204`，每秒最多 8 次，不自动重试 |
| `POST /v1/revoke`，Bearer，仅 JSON `{}` | `204`，立即撤销会话 |

请求必须直达配对的 IP 与端口。HTTP 401 表示无有效授权（包括配对码过期或重放、令牌过期或撤销）；403 表示机主没有允许点击；429 表示请求太密；413 表示 JSON 超过 256 字节。一次进程只接受一轮配对、一个活动租期。没有续期或后台重连。为避免重复点击，客户端在网络失败后不要重发手动输入。

## 本地验证

```sh
python3 -m unittest discover -s pc-bridge/tests -v
```

测试通过真实回环 TLS 连接配对、读帧、点击和撤销，解码 PNG、逐像素确认按钮颜色、光标及计数变化，并覆盖证书/IP、只读、过期、限速、并发重放、错误格式、超长请求和禁用入口。另通过真实交互终端启动命令行程序，配对并点击后按 Ctrl+C，确认监听已关闭。使用可控时钟推进超时，不等十分钟；不会访问外部设备或屏幕。自动化集成可以在进程内使用 `companion.open_demo(share_demo=True)`，不要把它包装成无人值守服务。

### Adaptive preview (269+)
The same opt-in HTTPS demo can send only a changed rectangle, or an empty
not-modified reply while unchanged. A new or out-of-date viewer gets a full
keyframe; older companions still work with full-frame polling. This applies
only to the synthetic demo canvas. It is not desktop capture, hardware video
encoding, or a public-access tunnel.
