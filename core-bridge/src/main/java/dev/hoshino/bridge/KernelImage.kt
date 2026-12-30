package dev.hoshino.bridge

import java.io.File

/** Validate only the handful of boot-critical runtime files, not the full archive on each launch.
 * A killed extraction, cleanup app or failed restore may leave the marker but not the executable. */
internal object KernelImage {
    private val bootFiles = listOf(
        "usr/bin/env",
        "usr/bin/node",
        "opt/hoshino/libandroid-compat.so",
        "opt/hoshino/node-host/dist/node-host/src/main.js",
        "opt/hoshino/node-host/node_modules/@deepseek-ai/dsh-app-boot/package.json",
    )

    private val workstationFiles = listOf(
        "opt/codex/bin/codex", "usr/bin/rg", "usr/bin/ffmpeg", "usr/bin/ffprobe", "usr/bin/python3.12",
        "opt/hoshino/node-host/dist/codex-native-mcp.js", "opt/hoshino/node-host/dist/node-host/src/codex-native-mcp.js",
        "opt/hoshino/node-host/dist/plugins/hoshino-codex-native/index.js",
    )

    fun complete(root: File): Boolean {
        fun populated(name: String) = File(root, name).let { it.isFile && it.length() > 0L }
        val workstation = File(root, "opt/hoshino/workstation-packages.json").exists() ||
            File(root, "opt/codex").isDirectory
        return bootFiles.all(::populated) && (!workstation || workstationFiles.all(::populated))
    }

    fun matches(root: File, fingerprint: String): Boolean {
        val marker = File(root, ".hoshino-runtime")
        return marker.isFile && marker.length() == fingerprint.length.toLong() &&
            runCatching { marker.readText() == fingerprint && complete(root) }.getOrDefault(false)
    }
}
