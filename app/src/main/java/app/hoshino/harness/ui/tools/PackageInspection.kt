package app.hoshino.harness.ui.tools

import android.content.Context
import android.content.pm.PackageManager
import android.content.pm.PermissionInfo
import app.hoshino.harness.phone.BundleManifest
import java.io.InputStream
import java.io.OutputStream
import java.util.jar.JarFile
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import app.hoshino.harness.ui.components.GroupCard
import app.hoshino.harness.ui.components.HDialog
import app.hoshino.harness.ui.components.ListRow
import app.hoshino.harness.ui.components.copyToClipboard
import app.hoshino.harness.ui.theme.HIcons
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun PackageInspectionRow() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var reading by remember { mutableStateOf(false) }
    var answer by remember { mutableStateOf<String?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        reading = true
        scope.launch {
            try { answer = inspectPackage(context, uri) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { answer = "读不到此软件包。请选择不超过 512 MiB 的 APK、APKS、XAPK 或 AAB。" }
            finally { reading = false }
        }
    }
    GroupCard {
        ListRow("检查安装包", subtitle = if (reading) "正在本机读取…" else "签名证书、权限与分包清单",
            icon = HIcons.Shield, showChevron = !reading, onClick = { if (!reading) picker.launch(arrayOf("*/*")) })
    }
    answer?.let { content ->
        HDialog("软件包详情", onDismiss = { answer = null }, confirmText = "复制", onConfirm = {
            copyToClipboard(context, content)
            answer = null
        }) { Text(content) }
    }
}

@Suppress("DEPRECATION")
private suspend fun inspectPackage(context: Context, uri: Uri): String = withContext(Dispatchers.IO) {
    val resolver = context.contentResolver
    val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
        if (cursor.moveToFirst()) cursor.getString(0) else null
    }.orEmpty().take(180)
    val file = File.createTempFile("package-inspection-", ".apk", context.cacheDir)
    try {
        fun copy(input: InputStream, output: OutputStream) {
            val buffer = ByteArray(64 * 1024)
            var total = 0L
            while (true) {
                ensureActive()
                val length = input.read(buffer)
                if (length < 0) break
                total += length
                require(total <= 512L * 1024 * 1024) { "Package is too large" }
                output.write(buffer, 0, length)
            }
        }
        requireNotNull(resolver.openInputStream(uri)).use { input -> file.outputStream().use { copy(input, it) } }
        fun hash(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        fun sensitive(name: String): Boolean = runCatching {
            val protection = context.packageManager.getPermissionInfo(name, 0).protection
            protection == PermissionInfo.PROTECTION_DANGEROUS
        }.getOrDefault(false)
        fun StringBuilder.permissions(values: List<String>) {
            appendLine("声明的权限（${values.size}）")
            values.sortedWith(compareByDescending<String>(::sensitive).thenBy { it }).take(60).forEach { permission ->
                val marker = if (sensitive(permission)) "敏感 · " else ""
                appendLine(marker + permission)
            }
            if (values.size > 60) appendLine("还有 ${values.size - 60} 项")
        }
        fun apkDetails(apk: File): String {
            val info = context.packageManager.getPackageArchiveInfo(apk.path, PackageManager.GET_PERMISSIONS or PackageManager.GET_SIGNING_CERTIFICATES)
                ?: error("Invalid APK")
            val signatures = info.signingInfo?.apkContentsSigners.orEmpty()
            return buildString {
                appendLine(info.packageName)
                appendLine("版本 ${info.versionName.orEmpty()}（${info.longVersionCode}）")
                info.applicationInfo?.let { appendLine("Android API ${it.minSdkVersion} 起，目标 API ${it.targetSdkVersion}") }
                appendLine("签名证书 SHA-256")
                if (signatures.isEmpty()) appendLine("系统未返回证书")
                signatures.forEach { appendLine(hash(it.toByteArray())) }
                permissions(info.requestedPermissions.orEmpty().toList())
            }.trimEnd()
        }

        ZipFile(file).use { zip ->
            when {
                zip.getEntry("AndroidManifest.xml") != null -> apkDetails(file)
                else -> {
                    val entries = zip.entries().asSequence().take(10_000).filterNot { it.isDirectory }.map { it.name }.toList()
                    val bundle = zip.getEntry("BundleConfig.pb") != null
                    val packages = entries.filter { it.endsWith(".apk", ignoreCase = true) }
                    val contents = if (bundle) entries.filter { it.endsWith("/manifest/AndroidManifest.xml") }.map { it.substringBefore('/') } else packages
                    require(bundle || packages.isNotEmpty()) { "Unsupported archive" }
                    val label = if (bundle) "AAB 模块" else "分包 APK"
                    val baseDetails = if (bundle) {
                        JarFile(file, true).use { jar ->
                            val entry = jar.getJarEntry("base/manifest/AndroidManifest.xml") ?: error("Missing base manifest")
                            require(entry.size in 1..1_048_576)
                            val bytes = jar.getInputStream(entry).use { manifest ->
                                val buffer = java.io.ByteArrayOutputStream(entry.size.toInt())
                                val chunk = ByteArray(8192)
                                var length = manifest.read(chunk)
                                while (length >= 0) {
                                    require(buffer.size() + length <= 1_048_576)
                                    buffer.write(chunk, 0, length)
                                    length = manifest.read(chunk)
                                }
                                buffer.toByteArray()
                            }
                            val info = BundleManifest.read(bytes)
                            buildString {
                                appendLine(info.packageId)
                                appendLine("版本 ${info.version}（${info.versionCode}）")
                                appendLine("基础模块签名证书 SHA-256")
                                val certificates = entry.certificates.orEmpty()
                                if (certificates.isEmpty()) appendLine("未发现签名证书")
                                certificates.forEach { appendLine(hash(it.encoded)) }
                                permissions(info.permissions)
                            }
                        }
                    } else {
                        val base = packages.firstOrNull { it.substringAfterLast('/') in setOf("base.apk", "base-master.apk", "universal.apk") }
                            ?: packages.singleOrNull()
                            ?: packages.firstOrNull { !it.substringAfterLast('/').startsWith("split_") }
                        base?.let {
                            val item = zip.getEntry(it)
                            val split = File.createTempFile("package-base-", ".apk", context.cacheDir)
                            try {
                                zip.getInputStream(item).use { input -> split.outputStream().use { output -> copy(input, output) } }
                                runCatching { apkDetails(split) }.getOrDefault("无法读取基础 APK 的证书与权限。")
                            } finally { split.delete() }
                        }
                    }
                    buildString {
                        if (name.isNotBlank()) appendLine(name)
                        if (!baseDetails.isNullOrBlank()) appendLine(baseDetails.trimEnd())
                        appendLine("$label（${contents.size}）")
                        contents.take(60).forEach { appendLine(it.take(180).replace('\n', ' ').replace('\r', ' ')) }
                        if (contents.size > 60) appendLine("还有 ${contents.size - 60} 项")
                        if (!bundle) append("分包可单独打开检查。")
                    }
                }
            }
        }
    } finally { file.delete() }
}
