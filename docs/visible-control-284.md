# 284 可见虚拟屏测试版

0.3.2-m3.6-visible.1，dev.hoshino.app，ARM64，安装最低 Android 10。手机操作要求 Android 13 以上。测试签名与发布证书不相同时不能覆盖旧版，请使用没有旧版的独立测试设备，保留原安装和数据。

## 使用

1. 在「设置手机操作」分别核对外部 Shizuku、系统无障碍服务。点「允许可见虚拟屏请求」。开关默认关闭，随时可撤销，不会开启系统权限。
2. 启动虚拟屏，从右上角菜单手动打开目标应用。交还后在聊天页保持虚拟屏小窗可见，再发起单应用任务。模型需要先观察。核对弹窗内的包名和当前会话轮次。文字读取只对本轮和该窗口有效，最多 60 秒。截图每次单独确认，可能发给当前选择的模型。
3. 确认计划前核对每个目标。写入审批出现至少 3 秒后才可点「允许一次」。发送、删除等高风险动作只允许单步，保留既有单次审批。支付、登录、密码和验证交给用户。每个输入之前重新读取控件，若遇到同名冲突、遮挡、切换应用、过期或失去权限，终止这批操作。遇到异常请查看实际结果，重新发起任务。
4. 触碰预览、按下说话、离开预览、锁屏或点停止会撤销控制。已经交给 Android 的输入无法撤回。通知、对话、小窗和全屏的停止会先关闭本机输入。手动接管始终留在虚拟屏。

## 覆盖范围

- 以公开 Studio 开发提交 7c114dabb097cbc71f0d3e174a074e56134918bf 为基础，保留 283 随包源码的会话、群聊与预热恢复。没有变更上游 DSH 0.2.2-alpha.2。
- DSH 的 phone_observe 返回 observation_id。phone_do_steps 默认建议 2–4 个已知点击，最多 20 个。批量点击要求逐步提供唯一的精确目标名，非末步的 expect.text 必须等于下一目标，且动作前该目标尚未出现。已有事件订阅抢先回读，末步缺少期望时仍走稳定等待。单步也支持按引用滚动列表、在已聚焦的非密码框填草稿。模糊匹配、自动换应用、裸坐标、按键和跨页自动采集暂停开放。旧工具兼容注册不代表允许执行。
- phone_annotate 只高亮同一次观察的引用。光标与圈注沿用预览坐标变换，渲染不进入截图。预览首帧就绪才显示审批。界面按刷新节奏移动指针，系统接收节点请求后直接定位并绘制 120 毫秒扩散环。环只表示派发，无法证明应用执行成功。关闭系统动画后直接定位。首张图全屏，后续同窗口的标记截图用 32×18 分块选择变化区域。只在有唯一可解释目标、外扩后面积不超过 35% 时裁剪，随完整独立图片给出原始像素矩形和尺寸。采样不作为点击证据。全图和局部图均单次 JPEG 编码，无额外录屏或常驻上传。
- 仅前台应用内预览可授权。悬浮卡可以停止和手动接管。没有启用自主重复点击、后台盲操、实时语音传输或本地视觉大模型。

## 本地验证

使用 JDK 21、SDK 37.0、Build Tools 36.0.0 和锁定的 Node 24 依赖。请按项目说明备齐经验证的原生运行时。更新插件后用 tools/repack-kernel.py --replace-dist 重建，并从同一份解压 TAR 生成对应的 .research/runtime/arm64-v8a.tgz。打包前执行 tools/package-source.py 和 tools/verify-kernel-assets.py --abi arm64-v8a。Fast APK 需另行签名。

在 node-host 执行 npm run typecheck、npm run build 和 node --test test/{phone,m29-vd-guard,m29-phone-tools,m34-stability,prompt-surface}.test.mjs。Android 用 :app:testArm64DebugUnitTest、:core-bridge:testDebugUnitTest，重点检查 VisibleControlTest、VisibleSetupTest、StepRunnerTest、StepWaitTest、KernelPrewarm 和 PreviewM292Test。仅 Kotlin 编译和单测可按项目约定使用 -Phoshino.compileOnlyWithoutRuntime=true。

手机上从虚拟屏菜单「复制本机计时」取出最多 256 条本地记录。每条为批次序号、阶段、elapsedRealtimeNanos。用 python3 tools/phone-bench/realtime.py trace.json 汇总调用耗时。节点返回与实际呈现分别计量。安装独立测试包后可从测试应用列表选择「Hoshino 移动目标测试」，在受控环境采集 60 秒窗口，文件在夹具应用私有 files 目录。其起点为渲染提交回调，只能用于代理测量。漏点、提前点和未完成项另列。该夹具不提供绕过授权的操作接口。

真机验收仍需同设备、应用、模型和网络交错对比 283 与 284。移动目标每档预热 2 轮、正式 10 轮。长任务按共同成功样本和全样本分开，包含人工确认时间，不把 JVM 耗时、模拟数据或渲染回调当成端到端达标证据。
