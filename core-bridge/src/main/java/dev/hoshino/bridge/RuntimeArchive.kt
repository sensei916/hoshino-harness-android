package dev.hoshino.bridge

import android.system.Os
import android.system.OsConstants
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import org.apache.commons.compress.compressors.xz.XZCompressorInputStream
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.Paths
import java.security.DigestInputStream
import java.security.MessageDigest

/** The launcher and compression benchmark use the identical filesystem extraction path. */
object RuntimeArchive {
    // TarArchiveInputStream skips record padding. DigestInputStream.skip normally leaves
    // these bytes out of the hash, even though the manifest covers the complete tar.
    private class Exact(input: InputStream) : DigestInputStream(input, MessageDigest.getInstance("SHA-256")) {
        private val scratch = ByteArray(32 * 1024)
        // Gzip may rewind its input to find the next member. Buffer above the
        // digest stream so rereading a compressed header cannot count it twice.
        override fun markSupported() = false
        override fun mark(readlimit: Int) = Unit
        override fun reset(): Unit = throw java.io.IOException("Not rewindable")
        override fun skip(n: Long): Long {
            var left = n.coerceAtLeast(0L)
            while (left > 0) {
                val count = read(scratch, 0, minOf(left, scratch.size.toLong()).toInt())
                if (count <= 0) break
                left -= count
            }
            return n.coerceAtLeast(0L) - left
        }
        fun finish(): String {
            while (read(scratch) > 0) Unit
            return messageDigest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
        }
    }

    fun extract(input: InputStream, format: String, directory: File): String =
        install(input, format, directory, null)

    internal fun install(
        input: InputStream, format: String, directory: File, fingerprint: String?,
        chmod: (File, Int) -> Unit = { dest, mode -> Os.chmod(dest.path, mode) },
        symlink: (String, File) -> Unit = { target, dest -> Os.symlink(target, dest.path) },
    ): String {
        require(!Files.isSymbolicLink(directory.toPath()))
        check(directory.mkdirs() || directory.list()?.isEmpty() == true) { "内核暂存目录必须为空" }
        val base = directory.canonicalFile.toPath()
        val packed = Exact(input.buffered(128 * 1024))
        val decoded = Exact(when (format) {
            "xz" -> XZCompressorInputStream(packed)
            "gzip" -> GzipCompressorInputStream(packed)
            else -> error("不支持的内核格式")
        })
        TarArchiveInputStream(decoded).use { tar ->
            val links = mutableListOf<Pair<File, String>>()
            val scratch = ByteArray(64 * 1024)
            var expanded = 0L
            var entries = 0
            while (true) {
                val entry = tar.nextEntry ?: break
                val path = Paths.get(entry.name)
                require(!path.isAbsolute && path.none { it.toString() == ".." }) { "内核路径越界" }
                val dest = base.resolve(path).normalize().toFile()
                require(dest.toPath().startsWith(base))
                require(++entries <= 300_000 && entry.size in 0..(3L shl 30))
                expanded += entry.size
                require(expanded <= (3L shl 30)) { "内核超过解压限制" }
                when {
                    entry.isLink -> error("根文件系统不能含硬链接")
                    entry.isDirectory -> check(dest.mkdirs() || dest.isDirectory)
                    entry.isSymbolicLink -> {
                        val parent = dest.toPath().parent
                        // Absolute links refer to the guest filesystem, never the Android host.
                        val raw = Paths.get(entry.linkName)
                        val target = (if (raw.isAbsolute) base.resolve(entry.linkName.trimStart('/')) else parent.resolve(raw)).normalize()
                        require(parent.startsWith(base) && target.startsWith(base)) { "内核链接越界" }
                        links += dest to parent.relativize(target).toString().ifEmpty { "." }
                    }
                    entry.isFile -> {
                        dest.parentFile?.mkdirs()
                        check(dest.createNewFile()) { "内核含重复文件" }
                        dest.outputStream().use { output ->
                            var total = 0L
                            while (true) {
                                val count = tar.read(scratch)
                                if (count < 0) break
                                output.write(scratch, 0, count)
                                total += count
                            }
                            check(total == entry.size)
                        }
                        chmod(dest, entry.mode.toInt() and 511)
                    }
                    else -> error("不支持的内核条目")
                }
            }
            val rawDigest = decoded.finish()
            val packedDigest = packed.finish()
            // Previous builds could store the compressed SHA-256. M4 writes the tar SHA-256.
            check(fingerprint == null || fingerprint == rawDigest || fingerprint == packedDigest) { "内核 SHA-256 不匹配 ($format, tar=$rawDigest, archive=$packedDigest)" }
            for ((dest, target) in links) {
                val parent = checkNotNull(dest.parentFile)
                check(parent.canonicalFile == parent && (parent.mkdirs() || parent.isDirectory))
                symlink(target, dest)
            }
            return rawDigest
        }
    }

    /** Only generated immediate children of the explicitly supplied private parent are removed. */
    fun removeGenerated(directory: File, parent: File) {
        require(directory.parentFile!!.canonicalFile == parent.canonicalFile)
        fun remove(entry: File) {
            val mode = try { Os.lstat(entry.path).st_mode } catch (e: android.system.ErrnoException) {
                if (e.errno == OsConstants.ENOENT) return else throw e
            }
            if (OsConstants.S_ISDIR(mode)) {
                Os.chmod(entry.path, (mode and 511) or 0x1c0)
                (entry.listFiles() ?: error("Cannot enumerate generated runtime")).forEach(::remove)
            }
            check(entry.delete()) { "Cannot remove generated runtime" }
        }
        remove(directory)
    }
}
