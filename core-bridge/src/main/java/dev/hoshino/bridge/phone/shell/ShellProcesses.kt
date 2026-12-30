// Portions derived from Mika (https://github.com/wangzan101/mika), Copyright 2026 wangzan101, Apache-2.0. Modified by Hoshino Harness contributors.
package dev.hoshino.bridge.phone.shell

import android.os.Bundle
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit

internal object ShellProcesses {
    private const val CMD_TIMEOUT_S = 15L
    private const val OUTPUT_MAX = 64 * 1024

    /** Setup commands only (grant, settings, appops, deviceidle); output is capped and never logged. */
    fun runCommand(command: String): Bundle {
        fun result(code: Int, output: String) = Bundle().apply { putInt("exitCode", code); putString("output", output) }
        if (command.isBlank() || command.length > 4_000) return result(-1, "Invalid command length.")
        val process = try {
            ProcessBuilder("/system/bin/sh", "-c", command).redirectErrorStream(true).start()
        } catch (t: Throwable) {
            return result(-1, "Command could not start.")
        }
        val bytes = ByteArrayOutputStream()
        val reader = Thread {
            runCatching {
                process.inputStream.use { input ->
                    val buffer = ByteArray(4096)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        if (bytes.size() < OUTPUT_MAX) bytes.write(buffer, 0, minOf(count, OUTPUT_MAX - bytes.size()))
                    }
                }
            }
        }.apply { isDaemon = true; start() }
        val finished = process.waitFor(CMD_TIMEOUT_S, TimeUnit.SECONDS)
        if (!finished) process.destroyForcibly()
        reader.join(1_000)
        return result(if (finished) process.exitValue() else -1, bytes.toString("UTF-8"))
    }

    fun sh(vararg cmd: String): Pair<Int, String> {
        val p = try { ProcessBuilder(*cmd).redirectErrorStream(true).start() } catch (t: Throwable) { return -1 to "" }
        var out = ""
        val reader = Thread { out = runCatching { p.inputStream.bufferedReader().readText() }.getOrDefault("") }.apply { isDaemon = true; start() }
        if (!p.waitFor(CMD_TIMEOUT_S, TimeUnit.SECONDS)) { p.destroyForcibly(); return -1 to "" }
        reader.join(1_000)
        return p.exitValue() to out
    }

}
