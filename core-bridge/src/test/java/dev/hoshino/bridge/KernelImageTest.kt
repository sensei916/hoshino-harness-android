package dev.hoshino.bridge

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class KernelImageTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun healthyVersionMarkerCannotHideMissingOrEmptyBootFiles() {
        val root = temp.newFolder("alpine-arm64-v8a")
        fun write(name: String, value: String = "runtime") = root.resolve(name).apply {
            parentFile.mkdirs()
            writeText(value)
        }
        write(".hoshino-runtime", "a".repeat(64))
        val digest = "a".repeat(64)
        assertFalse(KernelImage.matches(root, digest))
        write("usr/bin/node")
        write("usr/bin/env")
        write("opt/hoshino/libandroid-compat.so")
        write("opt/hoshino/node-host/node_modules/@deepseek-ai/dsh-app-boot/package.json")
        val entry = write("opt/hoshino/node-host/dist/node-host/src/main.js")
        assertTrue(KernelImage.matches(root, digest))
        assertFalse(KernelImage.matches(root, "b".repeat(64)))
        entry.writeText("")
        assertFalse(KernelImage.matches(root, digest))
        entry.delete()
        assertFalse(KernelImage.matches(root, digest))
    }
}
