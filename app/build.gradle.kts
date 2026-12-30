import javax.inject.Inject
import org.gradle.process.ExecOperations

plugins { id("com.android.application"); id("org.jetbrains.kotlin.android"); id("org.jetbrains.kotlin.plugin.compose") }
android {
    namespace = "app.hoshino.harness"
    compileSdk { version = release(37) { minorApiLevel = 0 } }
    defaultConfig {
        applicationId = "dev.hoshino.app"; minSdk = 29; targetSdk = 37
        versionCode = 299; versionName = "0.4.0-m4.5"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    // 仪器测试默认针对 debug；真机手机基准（tools/phone-bench）要量不可调试的 fast 包：-Phoshino.testBuildType=fast。
    testBuildType = (project.findProperty("hoshino.testBuildType") as String?) ?: "debug"
    buildFeatures { compose = true; buildConfig = true }
    signingConfigs {
        getByName("debug") {
            // A user-declared store must already exist. With no override, leave the
            // Android plugin in control of creating its local debug identity.
            System.getenv("HOSHINO_SIGNING_STORE")?.takeIf { it.isNotBlank() }?.let {
                storeFile = file(it)
            }
        }
    }
    buildTypes {
        // Fast 构建用原发行证书另行签名；关闭 debuggable 以支持正式安装时的编译优化。
        create("preview") {
            // Separate package and providers so a user can keep 296 and its private data.
            initWith(getByName("debug"))
            signingConfig = signingConfigs.getByName("debug")
            applicationIdSuffix = ".m4"
            isDebuggable = false
            isJniDebuggable = false
            matchingFallbacks += listOf("debug")
        }
        create("fast") {
            initWith(getByName("debug"))
            isDebuggable = false
            isJniDebuggable = false
            signingConfig = null // Isolated unsigned handoff, never a production install package by itself.
            matchingFallbacks += listOf("debug")
        }
    }
    flavorDimensions += "abi"
    productFlavors {
        create("arm64") { dimension="abi";ndk { abiFilters += "arm64-v8a" } }
        create("x86") { dimension="abi";ndk { abiFilters += "x86_64" } }
    }
    sourceSets {
        getByName("main").assets.setSrcDirs(emptyList<String>())
        // 单测与仪器测试共用的测试工具（如升级种子用的 LegacyConstructors），JVM 单测里也能直接验证。
        getByName("test").java.srcDir("src/sharedTest/java")
        getByName("androidTest").java.srcDir("src/sharedTest/java")
        getByName("androidTest").assets.srcDir(rootProject.file("eval")) // EV2 评测题集（tasks/…），EvalRunTest 从测试包 assets 读
    }
    androidResources { noCompress += listOf("txz","tgz") }
    packaging { jniLibs { useLegacyPackaging = true }; resources.excludes += "/META-INF/{AL2.0,LGPL2.1}" }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
    // 前端预览截图（Robolectric 原生图形 + Roborazzi，JVM 上渲染真实 Compose 页面，不依赖内核/模拟器）：
    // ./gradlew -Phoshino.compileOnlyWithoutRuntime=true :app:testArm64DebugUnitTest --tests 'app.hoshino.harness.preview.UiPreviewScreenshots' -Phoshino.previewOut=<目录>
    testOptions {
        unitTests.isIncludeAndroidResources = true
        unitTests.all { test ->
            test.maxHeapSize = providers.gradleProperty("hoshino.testHeap").orElse("1536m").get()
            test.maxParallelForks = 1
            test.forkEvery = 18L
            test.jvmArgs("-XX:ActiveProcessorCount=3", "-XX:+UseSerialGC")
            (project.findProperty("hoshino.previewOut") as String?)?.let { path ->
                require(path.isNotBlank()) { "hoshino.previewOut 需要有效的输出目录" }
                // Filtered tests must also work as the first run in a clean source export.
                val output = rootProject.file(path)
                test.systemProperty("hoshino.previewOut", output.absolutePath)
                test.outputs.upToDateWhen { false }
                test.doFirst {
                    check(output.mkdirs() || output.isDirectory) { "无法创建截图目录 $output" }
                }
            }
            (project.findProperty("hoshino.previewStyle") as String?)?.let { test.systemProperty("hoshino.previewStyle", it) }
            // Robolectric 运行时下载 android-all 等大包的 Maven 仓库（Maven Central 对大文件有限流时可换镜像）。
            (project.findProperty("hoshino.robolectricRepo") as String?)?.let { test.systemProperty("robolectric.dependency.repo.url", it) }
        }
    }
}
dependencies {
    implementation(project(":core-bridge"))
    // The manifest names this provider directly; expose it to the app compile/lint
    // classpath, not only to the APK via core-bridge's runtime dependencies.
    implementation("dev.rikka.shizuku:provider:13.1.5")
    implementation(platform("androidx.compose:compose-bom:2025.04.01"))
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.0")
    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.core:core-splashscreen:1.2.0")
    implementation("androidx.work:work-runtime-ktx:2.10.1")
    implementation("androidx.navigation:navigation-compose:2.9.5")
    implementation("androidx.webkit:webkit:1.14.0")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.ui:ui-tooling-preview")
    // m2.8 phone OCR (PL1, open source, MIT): ONNX Runtime runs PaddleOCR PP-OCRv4 (Apache-2.0) models staged from the signed offline install.
    // APK cost: ~6.6 MB compressed / 18.3 MB installed for arm64 (see docs/m2.8-phone-acceptance.md). Never ML Kit / GMS.
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.22.0")
    // m2.29 插件市场 App 侧下载（多源测速、断点续传、校验）；与 core-bridge 同一版本，不增加 APK 体积。
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    testImplementation("junit:junit:4.13.2")
    // 本地单测需要真实的 org.json（android.jar 里是桩）；仅测试依赖，公有领域许可。
    testImplementation("org.json:json:20250517")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    // 预览截图测试（仅测试依赖，Apache-2.0 / MIT）。
    testImplementation(platform("androidx.compose:compose-bom:2025.04.01"))
    testImplementation("androidx.compose.ui:ui-test-junit4")
    testImplementation("org.robolectric:robolectric:4.18.1")
    testImplementation("io.github.takahirom.roborazzi:roborazzi:1.80.0")
    testImplementation("io.github.takahirom.roborazzi:roborazzi-compose:1.80.0")
    androidTestImplementation(platform("androidx.compose:compose-bom:2025.04.01"))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test.uiautomator:uiautomator:2.3.0")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}

abstract class StageKernelAssets @Inject constructor(
    private val execute: ExecOperations,
    private val fs: FileSystemOperations,
) : DefaultTask() {
    @get:Input abstract val abi: Property<String>
    @get:Internal abstract val repoRoot: DirectoryProperty
    @get:InputFiles @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val seedInputs: ConfigurableFileCollection
    @get:OutputDirectory abstract val runtimeOutput: DirectoryProperty
    @get:OutputDirectory abstract val benchmarkOutput: DirectoryProperty

    @TaskAction fun stage() {
        val target = abi.get()
        val root = repoRoot.get()
        val assets = root.dir("app/src/main/assets")
        execute.exec {
            workingDir(root.asFile)
            commandLine("python3", root.file("tools/verify-kernel-assets.py").asFile, "--abi", target)
        }
        fs.sync {
            into(runtimeOutput)
            from(listOf(assets.file("kernel/$target.txz"), assets.file("kernel/manifest.json"))) { into("kernel") }
            from(listOf(assets.dir("licenses/$target"), root.dir("licenses"), root.file("THIRD_PARTY.md"))) { into("licenses") }
            from(assets.dir("ocr")) { into("ocr") }
            from(assets.dir("voice")) { into("voice") }
            from(assets.file("codex-models.json"), assets.file("mcp-directory.json"), assets.file("harness-source.zip"))
        }
        fs.sync {
            into(benchmarkOutput)
            from(root.file(".research/runtime/$target.tgz")) { rename { "baseline.tgz" } }
        }
    }
}

val flavorsToAbi = mapOf("arm64" to "arm64-v8a", "x86" to "x86_64")
val sourceAssets = rootProject.layout.projectDirectory.dir("app/src/main/assets")
val stagedByFlavor = flavorsToAbi.mapValues { (flavor, selectedAbi) ->
    tasks.register<StageKernelAssets>("stage${flavor.replaceFirstChar { it.titlecase() }}RuntimeAssets") {
        group = "build"
        description = "Verify and stage genuine runtime and benchmark assets for $selectedAbi"
        abi.set(selectedAbi)
        repoRoot.set(rootProject.layout.projectDirectory)
        runtimeOutput.set(layout.buildDirectory.dir("generated/runtimeAssets/$selectedAbi"))
        benchmarkOutput.set(layout.buildDirectory.dir("generated/benchmarkAssets/$selectedAbi"))
        seedInputs.from(
            sourceAssets.dir("ocr"), sourceAssets.dir("voice"),
            sourceAssets.file("kernel/$selectedAbi.txz"), sourceAssets.file("kernel/manifest.json"),
            sourceAssets.dir("licenses/$selectedAbi"), sourceAssets.file("harness-source.zip"),
            sourceAssets.file("codex-models.json"), sourceAssets.file("mcp-directory.json"),
            rootProject.file("THIRD_PARTY.md"), rootProject.file("licenses"),
            rootProject.file(".research/runtime/$selectedAbi.tgz"),
            rootProject.file("app/src/main/jniLibs/$selectedAbi"), rootProject.file("tools/verify-kernel-assets.py"),
        )
    }
}

// Compile-only build input, not a packaging override. Exact fully qualified entry points only:
// task aliases, default tasks and mixed compile+assemble requests must fail closed.
val compileOnlyWithoutRuntime = providers.gradleProperty("hoshino.compileOnlyWithoutRuntime").orNull == "true"
if (compileOnlyWithoutRuntime) {
    val compileOnlyEntries = setOf(
        ":app:compileArm64DebugKotlin", ":app:testArm64DebugUnitTest",
        ":app:compileArm64DebugAndroidTestKotlin", ":app:compileArm64DebugUnitTestKotlin", ":core-bridge:testDebugUnitTest",
    )
    val requested = gradle.startParameter.taskNames
    val selectedTests = requested.firstOrNull()==":app:testArm64DebugUnitTest" &&
        requested.drop(1).chunked(2).all { pair ->
            pair.size==2 && pair[0]=="--tests" &&
              pair[1].matches(Regex("""app[.]hoshino[.]harness[.][a-zA-Z0-9_.*]+"""))
        }
    require(requested.isNotEmpty() && (requested.all { it in compileOnlyEntries } || selectedTests)) {
        "hoshino.compileOnlyWithoutRuntime permits only exact Kotlin compile and JVM test tasks; " +
            "APK assembly, staging and installation always require a verified runtime."
    }
}
androidComponents.onVariants { variant ->
    if (!compileOnlyWithoutRuntime) {
        val flavor = variant.productFlavors.single { it.first == "abi" }.second
        val stage = stagedByFlavor.getValue(flavor)
        variant.sources.assets?.addGeneratedSourceDirectory(stage, StageKernelAssets::runtimeOutput)
        variant.androidTest?.sources?.assets?.addGeneratedSourceDirectory(stage, StageKernelAssets::benchmarkOutput)
    }
}

// Explicit cross-ABI validation still stages both. A selected build uses only its generated source provider.
tasks.register("stageRuntimeAssets") { dependsOn(stagedByFlavor.values) }

// List resolved runtime artifacts separately from the DEX scan. The private, absolute file
// list stays in build/. The distributable report contains artifact names and digests only.
val runtimeClasspathForAudit=providers.provider { configurations.getByName("arm64DebugRuntimeClasspath") }
tasks.register("reportArm64SdkInputs") {
    // AGP exposes many local variants. Request the actual bridge AAR explicitly.
    dependsOn(":core-bridge:bundleDebugAar")
    doLast {
        val external=runtimeClasspathForAudit.get().incoming.artifactView {
            componentFilter { it !is org.gradle.api.artifacts.component.ProjectComponentIdentifier }
        }.files.files
        val bridge=project(":core-bridge").layout.buildDirectory.file("outputs/aar/core-bridge-debug.aar").get().asFile
        check(bridge.isFile && external.isNotEmpty())
        val paths=(external+bridge).map { it.absolutePath }.distinct().sorted()
        val out=layout.buildDirectory.file("reports/m4/arm64-runtime-files.json").get().asFile
        out.parentFile.mkdirs()
        out.writeText(groovy.json.JsonOutput.toJson(paths))
    }
}
