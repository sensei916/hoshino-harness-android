# Android 平台服务依赖

APK 采用此目录中的两个 Apache-2.0 本地 Maven 组件。只替换项目依赖，库源和缓存保持原样。`*.patch` 标出修改行。两个变体都没有引入独立的 Google Play 运行时。

| 组件 | 上游 | 修改范围 |
| --- | --- | --- |
| Activity | AndroidX 1.10.1 | ActivityResultContracts.kt 去掉两个未被调用的旧常量，保留系统和文档选择器 |
| OkHttp | Square 4.12.0 | AndroidPlatform.kt、Android10Platform.kt、AndroidSocketAdapter.kt 去掉可选的 Play 专用适配器分支 |

可在干净工作区使用 JDK 21、Gradle 9.4.1 自带的 Kotlin 2.3.0、SDK 平台 android-37.0 和 Python 3.12 重建。使用常规 Gradle 编译 APK 时无须运行此命令。

```sh
export HOSHINO_GRADLE=/path/to/gradle-9.4.1
export ANDROID_HOME=/path/to/android-sdk
python3 tools/platform-deps.py
git diff --stat vendor/platform
```

重建脚本校验原始 AAR、JAR、POM、Gradle 元数据、源码与编译依赖的 SHA-256。原 SDK 元数据中的依赖项随本地组件保留。脚本重编受影响的 Kotlin 源文件，检查同名类、公开与受保护方法签名，复制其余未改类及资源。差异中删除的内部常量与工厂不属于本项目调用的接口。脚本会给本地组件生成全新版本号和文件哈希。

`./gradlew :app:reportArm64SdkInputs` 后运行 `python3 tools/sdk-origins.py app/build/reports/m4/arm64-runtime-files.json` 检查依赖，另用 `python3 tools/verify-no-proprietary-sdk.py app.apk` 检查最终安装包。包名扫描有明确边界，无法代替全面许可证审计或真实设备流量观测。
