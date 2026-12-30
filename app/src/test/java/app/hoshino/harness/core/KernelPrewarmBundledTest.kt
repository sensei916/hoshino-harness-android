package app.hoshino.harness.core

import android.app.Application
import app.hoshino.harness.BuildConfig
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import dev.hoshino.bridge.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/** Host-side smoke test. Use Node 24 and the dist tree extracted from the shipped runtime.
 * No account, provider, device or remote service. proot itself requires a real Android device. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
class KernelPrewarmBundledTest {
    @Test fun authenticatesBundledDshAndListsSessions() {
        val entry = System.getenv("HOSHINO_TEST_NODE_ENTRY")
        assumeTrue("Set HOSHINO_TEST_NODE_ENTRY to the extracted node-host main.js", !entry.isNullOrBlank())
        require(File(entry!!).isFile)
        val context = ApplicationProvider.getApplicationContext<Context>()
        val launches = AtomicInteger()
        val launcher = ExtractedKernelLauncher(entry, launches)
        val app = DshHarnessClient(context, launcher)
        val kernel = app.runtime
        runBlocking {
            try {
                repeat(3) { app.startKernel() }
                val state = withTimeout(45_000) { kernel.state.first { it.phase == "已连接" || it.phase == "崩溃" } }
                assertEquals(state.logs.joinToString("; "), "已连接", state.phase)
                val rows = kernel.client().rpc("session/list", JSONObject(), 5).getJSONArray("items")
                assertEquals(0, rows.length())
                assertEquals(1, launches.get())
                assertTrue(File(context.filesDir, "m2-runtime-health.json").isFile)
                assertEquals("ready", kernel.startupReport()?.getJSONObject("last")?.getString("outcome"))
                withTimeout(10_000) { app.connection.first { it == ConnectionState.Connected } }
                withTimeout(10_000) { kernel.state.first { it.startupSummary.contains("会话列表同步") } }
                assertTrue(app.sessions.value.isEmpty())
            } finally {
                app.disposeAfterRestore()
                kernel.stopAndWait()
            }
        }
    }
}

internal class ExtractedKernelLauncher(
    private val entry: String,
    val launches: AtomicInteger = AtomicInteger()
) : KernelLauncher {
    @Volatile var child: Process? = null
    override suspend fun launch(context: Context, bootstrap: JSONObject, onExit: (Int) -> Unit,
                                onDiagnostic: (String) -> Unit, level: KernelStartLevel, timeline: StartupTimeline?): Process {
        launches.incrementAndGet()
        val home = File(context.filesDir, "prewarm-test").apply { mkdirs() }
        File(home,"workspace").mkdirs()
        val builder = ProcessBuilder("node", entry).directory(home).redirectErrorStream(true)
        builder.environment().apply {
            val path = get("PATH").orEmpty()
            clear()
            put("PATH", path)
            put("HOME", home.path)
            put("DSH_TELEMETRY_DISABLED", "1")
        }
        val worker = builder.start()
        child = worker
        System.getenv("HOSHINO_TEST_KERNEL_SHA")?.takeIf { it.matches(Regex("[a-f0-9]{64}")) }?.let {
            bootstrap.put("nativeRelease", JSONObject().put("build", BuildConfig.VERSION_CODE)
                .put("version", BuildConfig.VERSION_NAME).put("packageId", BuildConfig.APPLICATION_ID)
                .put("kernelSha256", it))
        }
        worker.outputStream.bufferedWriter().use { pipe ->
            pipe.write(bootstrap.put("workspace", File(home, "workspace").path)
                .put("home", File(home, "dsh-home").path).put("selfHome", File(home, "hoshino").path)
                .put("timeZone", "UTC").toString())
            pipe.newLine()
        }
        Thread {
            try { worker.inputStream.bufferedReader().useLines { ls -> ls.forEach { onDiagnostic(classifyDiagnostic(it)) } } }
            catch (_: java.io.IOException) { /* stopped */ }
            finally { onExit(worker.waitFor()) }
        }.apply { isDaemon = true; start() }
        return worker
    }
    override fun stop() { child?.destroy() }
}
