package dev.hoshino.bridge

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Job
import kotlinx.coroutines.CancellationException
import org.json.JSONObject
import java.io.File

interface KernelLauncher {
    /** [level] 选择 m2.22 加速档位（默认旧版参数，保持老调用方行为）；[timeline] 记录各阶段时刻。 */
    suspend fun launch(context: Context, bootstrap: JSONObject, onExit: (Int) -> Unit, onDiagnostic: (String) -> Unit,
                       level: KernelStartLevel = KernelStartLevel.Legacy, timeline: StartupTimeline? = null): Process
    fun stop()
}

/** GPL proot is an independent executable in nativeLibraryDir; it is never linked. */
class ProotKernelLauncher : KernelLauncher {
    private var process: Process? = null
    private var unwatchDns: (() -> Unit)? = null
    override suspend fun launch(context: Context, bootstrap: JSONObject, onExit: (Int) -> Unit, onDiagnostic: (String) -> Unit,
                                level: KernelStartLevel, timeline: StartupTimeline?): Process {
        val owner=currentCoroutineContext()[Job]
        return withContext(Dispatchers.IO) {
        val abi = android.os.Build.SUPPORTED_ABIS.first { it == "arm64-v8a" || it == "x86_64" }
        val root = File(context.filesDir, "alpine-$abi")
        val fingerprint = context.assets.open("kernel/manifest.json").bufferedReader().use { JSONObject(it.readText()).getString(abi) }
        val runtimeDir = File(context.filesDir, "hoshino/runtime")
        // 正常启动只核对版本戳和启动文件；残缺的运行环境按原流程重建，不动工作区、配置和会话。
        if (!KernelImage.matches(root, fingerprint)) {
            timeline?.extracted = true
            runCatching { File(context.filesDir, "hoshino/cache/node-compile").deleteRecursively() }
            onDiagnostic("host: extracting rootfs")
            val staging = File(context.filesDir, "alpine-$abi.installing")
            if (!KernelImage.matches(staging, fingerprint)) {
                RuntimeArchive.removeGenerated(staging, context.filesDir)
                context.assets.open("kernel/$abi.txz").use { RuntimeArchive.install(it, "xz", staging, fingerprint) }
                check(KernelImage.complete(staging)) { "解压后的内核缺少启动文件" }
                File(staging, ".hoshino-runtime").writeText(fingerprint)
            }
            RuntimeArchive.removeGenerated(root,context.filesDir)
            java.nio.file.Files.move(staging.toPath(), root.toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE)
            onDiagnostic("host: rootfs extracted")
        }
        timeline?.mark("rootfs", System.currentTimeMillis())
        val lib = context.applicationInfo.nativeLibraryDir
        val workspace = File(context.filesDir, "workspace").apply { mkdirs() }
        val home = File(context.filesDir, "dsh-home").apply { mkdirs() }
        val hoshino = File(context.filesDir,"hoshino").apply { mkdirs() }
        runCatching{val record=File(hoshino,"runtime-process.json");if(record.isFile){val saved=JSONObject(record.readText());val pid=saved.getInt("pid");require(pid>1);val proc=File("/proc/$pid");if(proc.isDirectory){val command=File(proc,"cmdline").readText();val stat=File(proc,"stat").readText();val ticks=stat.substring(stat.lastIndexOf(')')+2).split(' ')[19];if(ticks==saved.getString("startTicks")&&command.contains("/opt/hoshino/node-host/dist/node-host/src/main.js")){android.os.Process.killProcess(pid);waitForPidExit(pid,1000)}}}}
        // An orphaned node from a killed launch keeps the flock on session.lock ("is already owned by an active write handle").
        runCatching{val n=KernelRecovery.reapOrphanKernels();if(n>0){onDiagnostic("host: reaped $n orphan kernel(s)");Thread.sleep(150)}}
        timeline?.mark("cleanup", System.currentTimeMillis())
        val source=File(hoshino,"source").apply{mkdirs()}
        if(source.listFiles().isNullOrEmpty())runCatching{
            java.util.zip.ZipInputStream(context.assets.open("harness-source.zip")).use{zip->
                var entry=zip.nextEntry;var total=0L
                while(entry!=null){val dest=File(source,entry.name).canonicalFile;require(dest.path.startsWith(source.canonicalPath+File.separator));if(entry.isDirectory)dest.mkdirs()else{dest.parentFile?.mkdirs();dest.outputStream().use{out->val b=ByteArray(65536);while(true){val n=zip.read(b);if(n<0)break;total+=n;require(total<=50L*1024*1024);out.write(b,0,n)}}};zip.closeEntry();entry=zip.nextEntry}
            }
        }.onFailure{onDiagnostic("host: source bundle unavailable")}
        File(root,"root/workspace").mkdirs();File(root,"root/.hoshino").mkdirs()
        val tmp = File(context.cacheDir, "proot").apply { mkdirs() }
        // musl inside proot does not use Android's resolver: write system DNS + domestic fallbacks and keep it current.
        val resolv = File(context.filesDir, "resolv.conf")
        KernelNetwork.writeResolvConf(resolv, KernelNetwork.systemDns(context))
        unwatchDns?.invoke(); unwatchDns = KernelNetwork.watchDns(context.applicationContext, resolv)
        val proxyEnv = KernelNetwork.kernelProxyEnvironment(context)
        // m2.22 预加载：每次启动重写（内容不变就不写），写不成就不加 --import，绝不因此起不来。
        File(runtimeDir, "node-boot.json").delete()
        val appVersion = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode }.getOrDefault(0L)
        val cacheKey = KernelLaunchPlan.compileCacheKey(appVersion, abi, fingerprint)
        val preloadReady = level != KernelStartLevel.Legacy && runCatching {
            runtimeDir.mkdirs(); val preload = File(runtimeDir, "hoshino-preload.mjs")
            if (!preload.isFile || preload.readText() != KernelLaunchPlan.PRELOAD_SOURCE) preload.writeText(KernelLaunchPlan.PRELOAD_SOURCE)
            val caches = File(context.filesDir, "hoshino/cache/node-compile")
            File(caches, cacheKey).mkdirs()
            // Old keys (another app version, ABI or kernel) and the pre-M3.5 flat layout are dropped.
            caches.listFiles()?.filter { it.name != cacheKey }?.forEach { it.deleteRecursively() }
            true
        }.getOrDefault(false)
        val args = listOf("$lib/libproot.so", "-0", "--link2symlink", "-r", root.path,
            "-b", "/dev", "-b", "/proc", "-b", "/sys", "-b", "${workspace.path}:/workspace", "-b", "${workspace.path}:/root/workspace", "-b", "${home.path}:/home/hoshino", "-b", "${hoshino.path}:/root/.hoshino",
            "-b", "${resolv.path}:/etc/resolv.conf",
            "-w", "/root/workspace", "/usr/bin/env", "HOME=/root", "PATH=/usr/bin:/opt/codex/bin:/usr/local/sbin:/usr/local/bin:/usr/sbin:/sbin:/bin:/root/.hoshino/tools/python/bin", "OPENBLAS_NUM_THREADS=1", "PYTHONDONTWRITEBYTECODE=1", "DSH_TELEMETRY_DISABLED=1",
            "LD_PRELOAD=/opt/hoshino/libandroid-compat.so") + proxyEnv.map { (k, v) -> "$k=$v" } + KernelLaunchPlan.guestEnvironment(level, if (preloadReady) cacheKey else null) +
            listOf("/usr/bin/node", "--max-old-space-size=" + KernelRecovery.nodeHeapMiB(totalRam(context))) + KernelNetwork.NODE_NETWORK_FLAGS +
            KernelLaunchPlan.nodeArguments(level, preloadReady) + listOf("/opt/hoshino/node-host/dist/node-host/src/main.js")
        val builder = ProcessBuilder(args).directory(context.filesDir).redirectErrorStream(true)
        builder.environment().apply {
            put("PROOT_TMP_DIR", tmp.path); put("PROOT_LOADER", "$lib/libproot-loader.so")
            put("LD_LIBRARY_PATH", lib)
            // m2.21 及以前固定 PROOT_NO_SECCOMP=1：每个系统调用都被 ptrace 拦两次。加速档去掉它（失败自动降档）。
            remove("PROOT_NO_SECCOMP"); putAll(KernelLaunchPlan.prootEnvironment(level))
        }
        onDiagnostic("host: start level ${level.key}")
        currentCoroutineContext().ensureActive()
        val child = builder.start(); process = child
        timeline?.mark("spawned", System.currentTimeMillis())
        owner?.invokeOnCompletion { cause -> if(cause is CancellationException)child.destroy() }
        val releaseInfo = context.packageManager.getPackageInfo(context.packageName, 0)
        bootstrap.put("nativeRelease", JSONObject().put("build", releaseInfo.longVersionCode)
            .put("version", releaseInfo.versionName).put("packageId", context.packageName)
            .put("kernelSha256", fingerprint))
        child.outputStream.bufferedWriter().use { it.write(bootstrap.put("workspace", "/root/workspace").put("home", "/home/hoshino").put("selfHome","/root/.hoshino").put("safeMode",context.getSharedPreferences("hoshino-startup",Context.MODE_PRIVATE).getBoolean("safe",false)).put("timeZone",java.util.TimeZone.getDefault().id).toString()); it.newLine() }
        Thread {
            // Arbitrary child output may contain tool data or credentials. Keep only classified diagnostics.
            try {
                child.inputStream.bufferedReader().useLines { lines -> lines.forEach { onDiagnostic(classifyDiagnostic(it)) } }
            } catch (_: java.io.IOException) {
                // Process.destroy closes this pipe during an ordinary stop/restart.
                onDiagnostic("host: diagnostic stream closed")
            } finally {
                try { onExit(child.waitFor()) } catch (_: InterruptedException) { Thread.currentThread().interrupt() }
            }
        }.apply { isDaemon = true; start() }
        child
        }
    }
    override fun stop() { process?.destroy(); process = null; unwatchDns?.invoke(); unwatchDns = null }
}

fun classifyDiagnostic(line: String): String {
    Regex("^hoshino: boot ([A-Za-z]+) (ready|pending)$").matchEntire(line)?.let { match ->
        if(match.groupValues[1] in setOf("agents","fs","attachments","sessionController","connection","webServer","subprocess","shell","skills","terminals","terminalController"))return "dsh: ${match.groupValues[1]} ${match.groupValues[2]}"
    }
    val knownPlugins = setOf("workspace", "session-controller", "android-api", "android-policy", "android-credentials", "android-device-info", "sessions", "session-checkpoint-policy", "storage-domain", "storage-json", "webserver", "connection", "typert-gateway", "agent-loop", "llm")
    Regex("^([a-z][a-z0-9-]{0,63}) \\(").find(line)?.groupValues?.get(1)?.takeIf { it in knownPlugins }?.let { id ->
        val code = Regex("Android callback failed \\(([0-9]{3})\\)").find(line)?.groupValues?.get(1)
        return "dsh plugin $id: " + if(code != null) "callback HTTP $code" else "activation failed"
    }
    return when {
    line.contains("ptrace",ignoreCase=true) && line.contains("Operation not permitted",ignoreCase=true) -> "proot: ptrace EPERM"
    line.contains("ptrace",ignoreCase=true) && line.contains("Permission denied",ignoreCase=true) -> "proot: ptrace EACCES"
    line.contains("ptrace",ignoreCase=true) && (line.contains("failed",ignoreCase=true) || line.contains("error",ignoreCase=true)) -> "proot: ptrace failed"
    line.contains("proot warning: signal 11 received") -> "proot: tracer SIGSEGV"
    line.contains("proot warning: signal 31 received") -> "proot: tracer SIGSYS"
    line.contains("heap out of memory") || line.contains("Allocation failed") -> "kernel: FATAL ERROR JavaScript heap out of memory"
    line.contains("did not activate") -> "dsh: plugin activation failed"
    line.contains("Kernel required service") -> "dsh: required service unavailable"
    line.contains("proot error:") -> "proot: runtime error"
    line.contains("Error") || line.contains("error") -> "kernel: error (payload suppressed)"
    else -> "kernel: diagnostic (payload suppressed)"
    }
}

private fun totalRam(context: Context): Long = runCatching{val info=android.app.ActivityManager.MemoryInfo();(context.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager).getMemoryInfo(info);info.totalMem}.getOrDefault(4L shl 30)
