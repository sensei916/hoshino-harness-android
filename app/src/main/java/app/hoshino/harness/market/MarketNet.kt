package app.hoshino.harness.market

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.URI
import java.net.UnknownHostException
import java.security.MessageDigest
import java.util.Base64
import java.util.zip.GZIPInputStream
import javax.net.ssl.SSLException

// ================================================================ m2.29 插件市场网络层（纯逻辑，可单测）
// 「下载不了」的根因与改法见 docs/m2.29-plugin-market.md。这里只放：地址规则（禁局域网/mDNS）、多源候选、
// SRI 校验、tgz 读取、可读报错。真正发请求的是 MarketDownloader，编排在 MarketService。

/** 一次尝试：哪一步、哪个源、HTTP 码、原因。报错时逐条列出。 */
data class MarketAttempt(val step: String, val host: String, val code: Int?, val message: String) {
    override fun toString() = "$host：" + (code?.let { "HTTP $it" + if (message.isNotBlank() && message != "HTTP $it") "（$message）" else "" } ?: message)
}

/** 市场操作失败：带步骤与逐源记录，界面与 AI 都直接显示 [message]。 */
class MarketException(val step: String, val attempts: List<MarketAttempt> = emptyList(), summary: String? = null) :
    IOException(buildString {
        append(summary ?: "${step}失败")
        if (attempts.isNotEmpty()) attempts.takeLast(8).forEach { append("\n· ").append(it) }
    })

object MarketUrls {
    data class Registry(val id: String, val title: String, val base: String)

    /** 国内优先的 npm 源；全部同一份包与同一个 integrity。真正顺序由测速决定。 */
    val REGISTRIES = listOf(
        Registry("npmmirror", "npmmirror（阿里）", "https://registry.npmmirror.com"),
        Registry("npmjs", "npm 官方", "https://registry.npmjs.org"),
        Registry("tencent", "腾讯云", "https://mirrors.cloud.tencent.com/npm"),
        Registry("huawei", "华为云", "https://repo.huaweicloud.com/repository/npm"),
    )

    /** 内核缺 npm 时装 npm 用的 Alpine 源（App 测速选一个交给内核）。 */
    val ALPINE_MIRRORS = listOf(
        "https://mirrors.aliyun.com/alpine",
        "https://mirrors.tuna.tsinghua.edu.cn/alpine",
        "https://mirrors.ustc.edu.cn/alpine",
        "https://dl-cdn.alpinelinux.org/alpine",
    )

    private val JSDELIVR = listOf("fastly.jsdelivr.net", "gcore.jsdelivr.net", "testingcf.jsdelivr.net", "cdn.jsdelivr.net")
    val NPM_NAME = Regex("^(?:@[a-z0-9][a-z0-9._~-]*/)?[a-z0-9][a-z0-9._~-]*$", RegexOption.IGNORE_CASE)

    /** 局域网 / 回环 / 链路本地 / 组播 / mDNS（.local）等主机，与内核 isPrivateHost 同口径。 */
    fun isPrivateHost(host: String): Boolean {
        val h = host.lowercase().removePrefix("[").removeSuffix("]")
        if (h.isEmpty() || h == "localhost") return true
        if (Regex("\\.(local|lan|home|internal|localdomain|arpa)$").containsMatchIn(h)) return true
        if (!h.contains('.') && !h.contains(':')) return true
        Regex("^(\\d+)\\.(\\d+)\\.(\\d+)\\.(\\d+)$").matchEntire(h)?.let { m ->
            val a = m.groupValues[1].toInt(); val b = m.groupValues[2].toInt()
            return a == 0 || a == 10 || a == 127 || (a == 169 && b == 254) || (a == 172 && b in 16..31) || (a == 192 && b == 168) || (a == 100 && b in 64..127) || a >= 224
        }
        if (h.contains(':')) return h == "::" || h == "::1" || Regex("^(fc|fd|fe8|fe9|fea|feb)").containsMatchIn(h) || h.startsWith("::ffff:")
        return false
    }

    fun isPrivateAddress(address: java.net.InetAddress): Boolean =
        address.isLoopbackAddress || address.isSiteLocalAddress || address.isLinkLocalAddress || address.isAnyLocalAddress || address.isMulticastAddress ||
            (address is java.net.Inet6Address && (address.address[0].toInt() and 0xfe) == 0xfc) ||
            (address is java.net.Inet4Address && address.address[0].toInt() and 0xff == 100 && (address.address[1].toInt() and 0xc0) == 64)

    /** 只接受公网 https 地址（无账号密码、无 #）。 */
    fun checkPublicHttps(raw: String, step: String = "检查地址"): URI {
        val u = runCatching { URI(raw.trim()) }.getOrNull() ?: throw MarketException(step, summary = "地址无效：$raw")
        if (u.scheme != "https") throw MarketException(step, summary = "只支持 https 地址：$raw")
        if (u.host.isNullOrBlank()) throw MarketException(step, summary = "地址缺少主机名：$raw")
        if (u.userInfo != null || u.fragment != null) throw MarketException(step, summary = "地址不能包含账号密码或 # 片段")
        if (isPrivateHost(u.host)) throw MarketException(step, summary = "不能访问局域网或本机地址（${u.host}）")
        return u
    }

    /** 索引下载候选。jsDelivr/unpkg 上的 npm 包文件还可以从 npmmirror 下整个包再取出来（国内最稳）。 */
    sealed interface IndexCandidate { val host: String }
    data class Direct(val url: String) : IndexCandidate { override val host: String get() = URI(url).host }
    data class FromNpmPackage(val pkg: String, val version: String?, val path: String) : IndexCandidate { override val host = "npmmirror 包" }

    fun indexCandidates(url: String): List<IndexCandidate> {
        val u = URI(url)
        val npm = when {
            u.host == "unpkg.com" -> u.rawPath.removePrefix("/")
            u.host.endsWith(".jsdelivr.net") && u.rawPath.startsWith("/npm/") -> u.rawPath.removePrefix("/npm/")
            else -> null
        }
        if (npm == null) return listOf(Direct(url))
        val (spec, path) = splitNpmPath(npm) ?: return listOf(Direct(url))
        val q = u.rawQuery?.let { "?$it" }.orEmpty()
        val list = mutableListOf<IndexCandidate>()
        JSDELIVR.forEach { list += Direct("https://$it/npm/$spec/$path$q") }
        list += Direct("https://unpkg.com/$spec/$path$q")
        val name = spec.substringBeforeLast('@').takeIf { spec.lastIndexOf('@') > 0 } ?: spec
        val version = if (spec.lastIndexOf('@') > 0) spec.substringAfterLast('@') else null
        if (NPM_NAME.matches(name)) list += FromNpmPackage(name, version, path)
        return list.distinctBy { if (it is Direct) it.url else it.toString() }
    }

    /** "pkg/index.json" / "@s/pkg@1.0/dir/x.json" → (spec, path)。 */
    internal fun splitNpmPath(p: String): Pair<String, String>? {
        val parts = p.split('/')
        val specParts = if (parts.firstOrNull()?.startsWith("@") == true) 2 else 1
        if (parts.size <= specParts) return null
        val spec = parts.take(specParts).joinToString("/")
        val path = parts.drop(specParts).joinToString("/")
        if (path.isBlank() || path.split('/').any { it == ".." }) return null
        return spec to path
    }

    fun tarballBase(name: String) = name.substringAfter('/')

    /** 插件包 tgz 的候选地址，按 [ranked]（测速后的 registry 顺序）排；npmmirror 优先走它的静态 CDN。 */
    fun tarballCandidates(name: String, version: String, ranked: List<Registry>, packumentTarball: String? = null): List<String> {
        val file = "${tarballBase(name)}-$version.tgz"
        val out = mutableListOf<String>()
        for (r in ranked) {
            if (r.id == "npmmirror") out += "https://cdn.npmmirror.com/packages/$name/$version/$file"
            out += "${r.base}/$name/-/$file"
        }
        packumentTarball?.let { t -> runCatching { checkPublicHttps(t) }.onSuccess { out += t } }
        return out.distinct()
    }

    /** GitHub 提交的源码包：codeload 直连 + 用户自己设的加速前缀（默认不加第三方前缀）。 */
    fun githubCandidates(repo: String, commit: String, prefix: String?): List<String> {
        val m = Regex("^https://github\\.com/([\\w.-]+)/([\\w.-]+?)(?:\\.git)?/?$").matchEntire(repo) ?: return emptyList()
        require(Regex("^[0-9a-f]{40}$").matches(commit)) { "commit 无效" }
        val direct = "https://codeload.github.com/${m.groupValues[1]}/${m.groupValues[2]}/tar.gz/$commit"
        val archive = "https://github.com/${m.groupValues[1]}/${m.groupValues[2]}/archive/$commit.tar.gz"
        val p = prefix?.trim()?.takeIf { it.startsWith("https://") }?.let { if (it.endsWith("/")) it else "$it/" }
        return listOfNotNull(p?.let { it + archive }, direct, archive)
    }

    fun packumentUrl(r: Registry, name: String, version: String?) = "${r.base}/${name.replace("/", "%2f")}/${version ?: "latest"}"
}

/** Subresource Integrity：sha512-/sha384-/sha256-（base64）或 npm 旧的 shasum（sha1 hex）。 */
data class Integrity(val algorithm: String, val digest: ByteArray) {
    val text: String get() = "${algorithm.lowercase().replace("-", "")}-" + Base64.getEncoder().encodeToString(digest)
    override fun equals(other: Any?) = other is Integrity && other.algorithm == algorithm && other.digest.contentEquals(digest)
    override fun hashCode() = algorithm.hashCode() * 31 + digest.contentHashCode()

    fun verify(file: File): Boolean = file.inputStream().use { verify(it) }
    fun verify(input: InputStream): Boolean {
        val md = MessageDigest.getInstance(algorithm)
        val buf = ByteArray(64 * 1024)
        while (true) { val n = input.read(buf); if (n < 0) break; md.update(buf, 0, n) }
        return MessageDigest.isEqual(md.digest(), digest)
    }

    companion object {
        private val ALGS = linkedMapOf("sha512" to "SHA-512", "sha384" to "SHA-384", "sha256" to "SHA-256")

        /** 多个 SRI 取最强；没有 SRI 时退回 shasum。都没有 → null。 */
        fun parse(sri: String?, shasum: String? = null): Integrity? {
            val parsed = sri.orEmpty().split(Regex("\\s+")).mapNotNull { token ->
                val alg = token.substringBefore('-').lowercase()
                val b64 = token.substringAfter('-', "").substringBefore('?')
                ALGS[alg]?.let { a -> runCatching { Integrity(a, Base64.getDecoder().decode(b64)) }.getOrNull() }
            }
            parsed.minByOrNull { i -> ALGS.values.indexOf(i.algorithm) }?.let { return it }
            val hex = shasum?.trim()?.lowercase()?.takeIf { Regex("^[0-9a-f]{40}$").matches(it) } ?: return null
            return Integrity("SHA-1", hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray())
        }
    }
}

/** 最小 tar.gz 读取（ustar + pax 头跳过），用来从 npm 包里取 index.json、核对 GitHub 包的根目录。 */
object TarGz {
    data class Entry(val name: String, val size: Long, val type: Char)

    fun <T> walk(input: InputStream, visit: (Entry, InputStream) -> T?): T? {
        GZIPInputStream(input.buffered(), 64 * 1024).use { gz ->
            val header = ByteArray(512)
            var longName: String? = null
            while (true) {
                if (!readFully(gz, header)) return null
                if (header.all { it.toInt() == 0 }) return null
                val raw = cstr(header, 0, 100)
                val prefix = cstr(header, 345, 155)
                val size = cstr(header, 124, 12).trim().ifEmpty { "0" }.toLong(8)
                val type = header[156].toInt().toChar()
                val name = longName ?: if (prefix.isNotEmpty()) "$prefix/$raw" else raw
                longName = null
                val padded = (size + 511) / 512 * 512
                when (type) {
                    'L' -> { val b = ByteArray(size.toInt()); readFully(gz, b); skip(gz, padded - size); longName = String(b).trimEnd('\u0000'); continue }
                    'x', 'g' -> { skip(gz, padded); continue }
                }
                val bounded = Bounded(gz, size)
                val result = visit(Entry(name, size, if (type == '\u0000') '0' else type), bounded)
                if (result != null) return result
                skip(gz, bounded.remaining)
                skip(gz, padded - size)
            }
        }
    }

    fun extract(file: File, path: String, maxBytes: Long = 128L * 1024 * 1024): ByteArray? = file.inputStream().use { input ->
        walk(input) { e, body ->
            if ((e.type == '0' || e.type == '7') && e.name.trimStart('.', '/').substringAfter('/') == path) {
                check(e.size <= maxBytes) { "文件超过上限" }
                body.readBytes()
            } else null
        }
    }

    fun firstName(file: File): String? = file.inputStream().use { input -> walk(input) { e, _ -> e.name } }

    private fun cstr(b: ByteArray, off: Int, len: Int): String { var end = off; while (end < off + len && b[end].toInt() != 0) end++; return String(b, off, end - off, Charsets.UTF_8) }
    private fun readFully(input: InputStream, b: ByteArray): Boolean { var read = 0; while (read < b.size) { val n = input.read(b, read, b.size - read); if (n < 0) return false; read += n }; return true }
    private fun skip(input: InputStream, n: Long) { var left = n; val buf = ByteArray(8192); while (left > 0) { val r = input.read(buf, 0, minOf(buf.size.toLong(), left).toInt()); if (r < 0) break; left -= r } }
    private class Bounded(val input: InputStream, var remaining: Long) : InputStream() {
        override fun read(): Int { if (remaining <= 0) return -1; val r = input.read(); if (r >= 0) remaining--; return r }
        override fun read(b: ByteArray, off: Int, len: Int): Int { if (remaining <= 0) return -1; val n = input.read(b, off, minOf(len.toLong(), remaining).toInt()); if (n > 0) remaining -= n; return n }
        override fun close() {}
    }
}

/** 网络异常 → 中文原因（DNS / 超时 / TLS / 拒绝 / 重置）。 */
fun marketReason(e: Throwable): String = when (e) {
    is MarketException -> e.message.orEmpty()
    is UnknownHostException -> "域名解析失败（DNS）"
    is SocketTimeoutException -> "超时"
    is SSLException -> "TLS/证书错误" + (e.message?.let { "：${it.take(80)}" } ?: "")
    is ConnectException -> if (e.message?.contains("ECONNREFUSED") == true || e.message?.contains("refused") == true) "连接被拒绝" else "无法连接" + (e.message?.let { "：${it.take(80)}" } ?: "")
    is NoRouteToHostException -> "网络不可达"
    is IOException -> when {
        e.message?.contains("reset", true) == true -> "连接被重置"
        e.message?.contains("Canceled", true) == true -> "已取消"
        else -> e.message?.take(120) ?: e.javaClass.simpleName
    }
    else -> e.message?.take(120) ?: e.javaClass.simpleName
}

fun sha256Hex(text: String): String = MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
