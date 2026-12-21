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

    fun complete(root: File): Boolean = bootFiles.all { name ->
        val file = File(root, name)
        file.isFile && file.length() > 0L
    }

    fun matches(root: File, fingerprint: String): Boolean {
        val marker = File(root, ".hoshino-runtime")
        return marker.isFile && marker.length() == fingerprint.length.toLong() &&
            runCatching { marker.readText() == fingerprint && complete(root) }.getOrDefault(false)
    }
}
