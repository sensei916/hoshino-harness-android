package dev.hoshino.bridge

import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.archivers.tar.TarConstants
import org.apache.commons.compress.compressors.xz.XZCompressorOutputStream
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.Paths
import java.security.MessageDigest
import java.util.zip.GZIPOutputStream

class M4ArchiveTest {
    @get:Rule val temp = TemporaryFolder()

    private fun digest(b: ByteArray) = MessageDigest.getInstance("SHA-256")
        .digest(b).joinToString("") { "%02x".format(it.toInt() and 255) }

    private fun fixture(link: String = "/usr/bin/node"): ByteArray {
        val raw = ByteArrayOutputStream()
        TarArchiveOutputStream(raw, 10_240).use { tar ->
            val entry = TarArchiveEntry("usr/bin/node")
            entry.size = 7
            tar.putArchiveEntry(entry)
            tar.write("runtime".encodeToByteArray())
            tar.closeArchiveEntry()
            val alias = TarArchiveEntry("usr/bin/alias", TarConstants.LF_SYMLINK)
            alias.linkName = link
            tar.putArchiveEntry(alias)
            tar.closeArchiveEntry()
        }
        return raw.toByteArray()
    }

    private fun pack(raw: ByteArray, format: String) = ByteArrayOutputStream().also { bytes ->
        (if (format == "xz") XZCompressorOutputStream(bytes) else GZIPOutputStream(bytes)).use { it.write(raw) }
    }.toByteArray()

    private fun extract(source: InputStream, folder: File, format: String, fingerprint: String) =
        RuntimeArchive.install(source, format, folder, fingerprint,
            { file, mode -> if (mode and 73 != 0) check(file.setExecutable(true, true)) },
            { target, file -> Files.createSymbolicLink(file.toPath(), Paths.get(target)) })

    @Test fun checksBothManifestGenerationsIncludingTarPadding() {
        val raw = fixture()
        for (format in listOf("xz", "gzip")) {
            val bytes = pack(raw, format)
            for (fingerprint in listOf(digest(raw), digest(bytes))) {
                val root = temp.newFolder()
                assertEquals(digest(raw), extract(bytes.inputStream(), root, format, fingerprint))
                assertEquals("runtime", File(root, "usr/bin/alias").readText())
            }
            val work = temp.newFolder()
            assertThrows(IllegalStateException::class.java) { extract(bytes.inputStream(), work, format, "0".repeat(64)) }
            assertFalse(Files.isSymbolicLink(File(work, "usr/bin/alias").toPath()))
        }
    }

    @Test fun cannotInstallAnEscapingLinkOrOverlayAnExistingDirectory() {
        val raw = fixture("../../../escape")
        val bytes = pack(raw, "gzip")
        val root = temp.newFolder()
        assertThrows(IllegalArgumentException::class.java) { extract(bytes.inputStream(), root, "gzip", digest(raw)) }
        assertThrows(IllegalStateException::class.java) { extract(bytes.inputStream(), root, "gzip", digest(raw)) }
    }
}

// Explicitly selected by the release script to exercise the same JVM extraction code
// as Android against the full ARM64 asset, with JVM file modes instead of android.system.Os.
class M4ReleaseArchiveTest {
    @get:Rule val temp = TemporaryFolder()
    @Test fun launchImage() {
        val override = System.getenv("HOSHINO_VERIFY_ARM64_IMAGE")
        org.junit.Assume.assumeTrue("Only runs during the full ARM64 release check", override == "1")
        val base = File("../app/src/main/assets/kernel")
        val fingerprint = JSONObject(File(base, "manifest.json").readText()).getString("arm64-v8a")
        val root = temp.newFolder("arm64")
        val digest = File(base, "arm64-v8a.txz").inputStream().use { input ->
            RuntimeArchive.install(input, "xz", root, fingerprint,
                { file, mode -> if (mode and 73 != 0) check(file.setExecutable(true, true)) },
                { target, file -> Files.createSymbolicLink(file.toPath(), Paths.get(target)) })
        }
        assertEquals(fingerprint, digest)
        assertTrue(KernelImage.complete(root))
        for (name in listOf("usr/bin/node", "usr/bin/rg", "usr/bin/codex", "usr/bin/ffmpeg",
                "usr/bin/ffprobe", "usr/bin/rtk-pipe", "usr/bin/python3", "usr/bin/sculta")) {
            assertTrue("Expected executable ${name}", File(root, name).canExecute())
        }
        assertEquals(File(root, "usr/bin/rg").canonicalFile, File(root, "opt/codex/codex-path/rg").canonicalFile)
        val proof = JSONObject(File(root, "opt/hoshino/upstream.json").readText())
        assertTrue(proof.getBoolean("verified"))
        println("actual ARM64 extraction SHA-256 ${digest}, upstream files ${proof.getInt("deployedFiles")}")
    }
}
