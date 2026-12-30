# 第三方组件与来源

主项目使用 MIT。第三方代码与模型保留各自许可。用户提供的 UI ZIP 来源及摘要见 `docs/m1-ui-origin.json`。

| 组件 | 本工程版本 / 来源 | 许可与使用方式 |
|---|---|---|
| DeepSeek Harness | [官方 npm 原包](https://www.npmjs.com/package/@deepseek-ai/dsh/v/0.4.0-rc.1) 0.4.0-rc.1 | MIT，按 npm SHA-512 与部署文件 SHA-256 双重核对，报告位于内核 /opt/hoshino/upstream.json |
| Cordis | @deepseek-ai/cordis 4.3.0 | MIT，按本次上游实际声明的依赖解析 |
| pi-ai | @earendil-works/pi-ai 1.11.0 | MIT，供应商适配器 |
| OpenAI Codex | [官方 0.180.0](https://github.com/openai/codex/releases/tag/rust-v0.180.0) 的 @openai/codex 0.180.0-linux-arm64 | Apache-2.0，独立进程，见 licenses/OpenAI-Codex-* 与 rootfs/workstation.py |
| FFmpeg / FFprobe | [7.1.3](https://ffmpeg.org/releases/ffmpeg-7.1.3.tar.xz) 仅设备内 ARM64 命令行进程 | LGPL-2.1-or-later，不启用 GPL 或 nonfree。编译和重新链接步骤见 rootfs/build-ffmpeg.sh。宣传片在工作站用独立的系统 FFmpeg 生成 |
| OpenH264 / zlib | [Cisco 2.6.0](https://github.com/cisco/openh264/tree/v2.6.0) / [1.3.1](https://zlib.net/fossils/zlib-1.3.1.tar.gz) | BSD-2-Clause / Zlib，随 ARM64 FFmpeg 从源码编译 |
| PaddleOCR PP-OCRv4 / RapidOCR | [检测与识别 ONNX](https://huggingface.co/SWHL/RapidOCR/tree/1cfba2e90fc938db55889873735088de210cc173/PP-OCRv4) | Apache-2.0。只在应用本地使用，两个文件的 SHA-256 见 tools/verify-kernel-assets.py |
| ONNX Runtime Android | 1.22.0 | MIT，设备侧 OCR 运算 |
| Noto Sans CJK | fonts-noto-cjk Regular TTC | SIL OFL 1.1，原始字库许可另附 |
| Python / NumPy / SciPy / Pillow | Alpine 3.23，完整闭包、版本和许可见 rootfs/workstation-apk-lock.json | PSF / BSD / HPND 等，附各自第三方声明 |
| Trimesh / Sculta | trimesh 5.2.6 / sculta-3d 0.6.0 | MIT，Python 与 WebAssembly 网格运算 |
| web-tree-sitter / tree-sitter-wasms | 0.24.7 / 0.1.13 | MIT / Unlicense，语法包保留原始条款，GLSL 见 licenses/tree-sitter-glsl-LICENSE |
| noise-handshake / sodium-native | 4.2.1 / 5.3.0 | Apache-2.0 / MIT，设备与工作站之间的点对点传输 |
| Ajv / fflate / js-tiktoken | 8.21.0 / 0.8.4 / 1.0.21 | MIT，校验、压缩和计数 |
| Kotlin / kotlinx.coroutines | 2.2.20 / 1.10.2 | Apache-2.0 |
| AndroidX Compose / Material 3 | BOM 2025.04.01 | Apache-2.0 |
| AndroidX Activity / Lifecycle / Core | 1.10.1 / 2.9.0 / 1.16.0 | Apache-2.0 |
| AndroidX Navigation Compose / SplashScreen | 2.9.5 / 1.2.0 | Apache-2.0，[Navigation](https://developer.android.com/jetpack/androidx/releases/navigation)、[Core](https://developer.android.com/jetpack/androidx/releases/core) |
| OkHttp / Commons Compress | 4.12.0 / 1.27.1 | Apache-2.0 |
| XZ for Java | 1.10 | 0BSD，纯 Java 解压 |
| Shizuku API / Provider | 13.1.5 | MIT，[官方源码和接入文档](https://github.com/RikkaApps/Shizuku-API)，安装、Binder 状态、授权检测及经审批的独立 UserService 系统命令 |
| Node | Alpine nodejs 24.24.0-r0 | MIT 等独立通知，编译输入和 ARM64 包指纹见 rootfs/node-apk-lock.json 及 rootfs/workstation-apk-lock.json |
| node-pty | 1.2.0-beta.15 | MIT，为目标 Linux musl ABI 从源码编译，未使用桌面预编译 PTY |
| Sharp | 0.35.5 | Apache-2.0，原版 dsh 图片附件使用 |
| @img/sharp-libvips-linuxmusl-* | 1.3.4 | LGPL-3.0-or-later，独立 Node 进程内动态库，保留包内许可 |
| proot | termux/proot ee6543334a67261d19e7023ae5eb30af5a7ad4f3 | GPL-2.0，独立可执行程序，不链接主程序，[完整来源](https://github.com/termux/proot/tree/ee6543334a67261d19e7023ae5eb30af5a7ad4f3)和校验见 rootfs/proot-source-lock.json |
| talloc | 2.5.0 | LGPL-3.0-or-later，独立 proot 的动态依赖，[源码](https://www.samba.org/ftp/talloc/talloc-2.5.0.tar.gz) |
| libandroid-shmem | 0.7 | BSD-2-Clause，[源码](https://github.com/termux/libandroid-shmem/tree/v0.7) |
| Alpine / musl / BusyBox / bash / coreutils / git / curl / ripgrep | Alpine 3.23 固定基础镜像与官方包 | 各包独立 MIT、BSD、GPL、LGPL、curl、Unlicense 等许可，以基础镜像、增量 `/opt/hoshino/workstation-packages.json`、包内通知及 [Alpine 包来源](https://pkgs.alpinelinux.org/packages?branch=v3.23) 为准 |

完整 npm 解析树在 `node-host/package-lock.json`。启动所选的 npm 包和原始许可随内核安装。历史材料见 `docs/m1-report.md`，本次测试结果见交付目录的 `VERIFICATION.json`。SDK 包与其他库内部的类名引用分开报告。

## 构建与媒体工具

- M4 使用用户交付的 Build 296 原始 APK 中的两个 ARM64 依赖库（talloc、android-shmem）、PTY 原生模块和基础系统。导入时校验整个 APK 以及解码的根文件系统。对应来源与重建过程见 `rootfs/build-proot.py`、`rootfs/termux-lock.json`、`rootfs/Dockerfile`。
- `rootfs/build-ffmpeg.sh` 包含源代码链接、精确摘要与构建命令。配套重建材料保留 FFmpeg、OpenH264 与 zlib 原始源包。允许依相应授权替换、调试或重新链接这些组件。
- 宣传片使用本项目原创的模型、页面、动效、脚本、音乐及声音设计。解说在本地使用 [MeloTTS Chinese](https://huggingface.co/myshell-ai/MeloTTS-Chinese)（MIT）和 [sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx)（Apache-2.0）合成。Blender、Chromium、字幕与音频合成环境均为工作站工具。
- 各发行物自带的版权通知和许可文本优先。项目 MIT 声明不会替代第三方的许可证。

### Android 平台服务变体

本版以 Apache-2.0 分发两个开源依赖的修改版，坐标分别是 `dev.hoshino.platform:activity:1.10.1-hoshino.1` 和 `dev.hoshino.platform:okhttp:4.12.0-hoshino.1`。上游为 [AndroidX Activity](https://developer.android.com/jetpack/androidx/releases/activity) 和 [Square OkHttp](https://github.com/square/okhttp/tree/parent-4.12.0)。原始版权归 Android Open Source Project 和 Square 等原作者。许可证见 `licenses/m4/androidx-activity-LICENSE.txt` 及 `licenses/m4/okhttp-LICENSE.txt`。

变更只来自 `vendor/platform/*.patch` 所示 Kotlin 源码。Activity 的系统选择器与标准文件选择器保留，移除旧的两条未用 Play 常量。OkHttp 的 Android TLS、主机名与证书验证逻辑保留，取消对 Play 专属 Conscrypt 的可选自动探测。使用 Android 系统信任库。没有修改 DSH 或在 DEX 中替换字符串。详见 `vendor/platform/README.md`。

### PRoot 的版本核对和再分发

Build 296 实测 PRoot 自报 `18f1eee8`。M4 根据仓库锁重新编译了 `ee6543334a67261d19e7023ae5eb30af5a7ad4f3`，采用 Android 16 KiB 页兼容的链接参数。复现说明见 `vendor/proot/README.md`，完整对应源码随 `Hoshino-Harness-M4-PRoot-Sources.zip` 提供。原 APK 的 talloc 与 android-shmem 动态库未改。

### M4 运行时清单

`licenses/m4/runtime-index.json` 逐项列出部署的 npm 包名称、版本、声明许可证和 npm 完整性记录，以及本次叠加的 Alpine 运行包和源地址。`tools/delivery/runtime-inventory.py` 可以直接从最终 txz 重新计算和比对。清单只覆盖注明的范围。自有代码使用 MIT，独立程序及依赖保留各自的许可条款。

### M4.5 离线语音与调试依赖

- 虚拟屏中文语音使用 k2-fsa 的 [Zipformer CTC Small 中文 INT8 导出模型](https://huggingface.co/csukuangfj/sherpa-onnx-zipformer-ctc-small-zh-int8-2025-07-16/tree/220fccc064f49a904d0db9500e4d7e50a9da2490)，按仓库 Apache-2.0 条款分发原始权重和词表。许可全文见 licenses/m4/Zipformer-APACHE-2.0.txt。版本号、文件长度和 SHA-256 锁定在 rootfs/voice_assets.py。特征提取、CTC 词典解码、手势映射由本项目实现，推理沿用 ONNX Runtime。桌面测试合成录音不随 APK 发布。
- [Postgres.js](https://github.com/porsager/postgres) 4.4.0 使用 Unlicense，许可见 licenses/m4/postgres-LICENSE.txt。[ws](https://github.com/websockets/ws) 8.23.4 使用 MIT，许可见 licenses/m4/ws-LICENSE.txt。PostgreSQL 和 Redis 服务只用于隔离的回环测试，不随 APK 发布。
- [Mermaid](https://www.npmjs.com/package/mermaid/v/13.0.0) 13.0.0 使用 MIT。许可证和构建内的第三方声明见 licenses/mermaid-13.0.0.txt。在浏览器内解压并运行 npm 包中未改动的 dist/mermaid.min.js，原文件 SHA-256 为 bf855332d909c8a5ec994c173e012110dea009ff1fc5d562cd736a76d4971bc5，本地 gzip 的 SHA-256 为 065b952e9ff43e42070d89660adcb0a45b6c9e733d43b8cd5b674a405fb81cb2。无需远程图表服务。
- [Marked](https://www.npmjs.com/package/marked/v/18.4.5) 18.4.5 使用 MIT，许可证见 licenses/marked-18.4.5.txt。版本和下载完整性记录在 node-host/package-lock.json。
