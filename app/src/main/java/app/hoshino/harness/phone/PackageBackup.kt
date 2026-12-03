package app.hoshino.harness.phone

import android.content.Context
import android.content.pm.PackageManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

internal object PackageBackup {
    fun files(context: Context, pkg: String): List<File> {
        require(AppTweaks.validPackage(pkg))
        val info = context.packageManager.getApplicationInfo(pkg, PackageManager.MATCH_DISABLED_COMPONENTS)
        val base = info.publicSourceDir ?: info.sourceDir
        val splits = info.splitPublicSourceDirs ?: info.splitSourceDirs.orEmpty()
        return (listOf(base) + splits).map(::File).also { files ->
            check(files.all { it.isFile && it.canRead() }) { "无法读取应用安装包" }
        }
    }

    fun name(pkg: String, split: Boolean) = "$pkg." + if (split) "apks" else "apk"

    suspend fun write(files: List<File>, output: OutputStream) = withContext(Dispatchers.IO) {
        require(files.isNotEmpty() && files.size <= 128)
        val buffer = ByteArray(64 * 1024)
        fun copy(input: InputStream, dst: OutputStream) {
            while (true) {
                ensureActive()
                val count = input.read(buffer)
                if (count < 0) return
                dst.write(buffer, 0, count)
            }
        }
        if (files.size == 1) files.single().inputStream().use { copy(it, output) }
        else ZipOutputStream(output).use { zip ->
            files.forEachIndexed { index, file ->
                val base = if (index == 0) "base.apk" else file.name.takeIf { it.matches(Regex("split_[A-Za-z0-9_.-]+\\.apk")) }
                    ?: "split_${index}.apk"
                zip.putNextEntry(ZipEntry(base))
                file.inputStream().use { copy(it, zip) }
                zip.closeEntry()
            }
        }
    }
}
