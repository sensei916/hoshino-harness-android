package app.hoshino.harness.market

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.File

/** 正在进行的市场任务（界面卡片上的进度、AI 安装时界面也能看到）。 */
data class MarketTask(
    val name: String,
    val phase: Phase,
    val bytes: Long = 0,
    val total: Long = 0,
    val host: String = "",
    val error: String? = null,
) {
    enum class Phase(val label: String) { Resolving("准备"), Downloading("下载"), Verifying("校验"), Installing("安装"), Done("完成"), Failed("失败") }
    val fraction: Float? get() = if (total > 0) (bytes.toFloat() / total).coerceIn(0f, 1f) else null
}

object MarketActivity {
    private val _tasks = MutableStateFlow<Map<String, MarketTask>>(emptyMap())
    val tasks: StateFlow<Map<String, MarketTask>> = _tasks.asStateFlow()
    fun set(task: MarketTask) = _tasks.update { it + (task.name to task) }
    fun clear(name: String) = _tasks.update { it - name }
}

/** 用户的下载偏好（设置 → 插件 → 索引源与下载）。 */
data class MarketNetSettings(val registry: String = "auto", val githubPrefix: String = "", val indexMirrors: Boolean = true) {
    companion object {
        private const val PREFS = "hoshino-market"
        fun load(context: Context): MarketNetSettings {
            val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            return MarketNetSettings(p.getString("registry", "auto") ?: "auto", p.getString("githubPrefix", "") ?: "", p.getBoolean("indexMirrors", true))
        }
        fun save(context: Context, s: MarketNetSettings) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("registry", s.registry).putString("githubPrefix", s.githubPrefix.trim()).putBoolean("indexMirrors", s.indexMirrors).apply()
        }
    }
}

/**
 * 插件市场的 App 侧编排：下载索引、下载插件包（npm / GitHub），都落到内核能读到的 filesDir/hoshino 下，
 * 返回相对路径交给内核（hoshino-m2/market.ts 的 load-file / install-archive）。
 */
class MarketService(private val root: File, private val downloader: MarketDownloader, private val settings: () -> MarketNetSettings) {

    constructor(context: Context) : this(
        File(context.filesDir, "hoshino"),
        MarketDownloader(MarketDownloader.client(dev.hoshino.bridge.KernelNetwork.appProxy(context))),
        { MarketNetSettings.load(context) },
    )

    private var registryRank: Pair<Long, List<MarketUrls.Registry>>? = null
    private var alpineRank: Pair<Long, String?>? = null

    // ------------------------------------------------------------ 索引
    data class IndexFile(val rel: String, val host: String, val stale: Boolean, val fetchedAt: Long)

    /** 下载索引到 market-cache/<sha256(url)>.json。新鲜（<[freshMs]）直接用；全部源失败但有旧缓存 → 用旧的（离线）。 */
    suspend fun fetchIndex(url: String, force: Boolean = false, freshMs: Long = 30 * 60_000L): IndexFile = withContext(Dispatchers.IO) {
        MarketUrls.checkPublicHttps(url, "读取索引")
        val hash = sha256Hex(url)
        val dir = File(root, "market-cache").also { it.mkdirs() }
        val target = File(dir, "$hash.json"); val meta = File(dir, "$hash.meta.json")
        val old = runCatching { JSONObject(meta.readText()) }.getOrNull()
        if (!force && target.isFile && old != null && System.currentTimeMillis() - old.optLong("fetchedAt") < freshMs)
            return@withContext IndexFile("market-cache/$hash.json", old.optString("host"), false, old.optLong("fetchedAt"))
        val candidates = if (settings().indexMirrors) MarketUrls.indexCandidates(url) else listOf(MarketUrls.Direct(url))
        val direct = candidates.filterIsInstance<MarketUrls.Direct>()
        val ranked = if (direct.size > 1) downloader.probe(direct.map { it.url }).map { p -> direct.first { it.url == p.url } } else direct
        val ordered = ranked + candidates.filterIsInstance<MarketUrls.FromNpmPackage>()
        val attempts = mutableListOf<MarketAttempt>()
        val tmp = File(dir, "$hash.download")
        for (c in ordered) {
            try {
                val host = when (c) {
                    is MarketUrls.Direct -> downloader.download("读取索引", listOf(c.url), tmp, null, maxBytes = 128L * 1024 * 1024, retries = 1).host
                    is MarketUrls.FromNpmPackage -> indexFromNpmPackage(c, tmp)
                }
                validateIndex(tmp)
                if (target.exists()) target.delete()
                check(tmp.renameTo(target)) { "无法写入索引缓存" }
                val now = System.currentTimeMillis()
                meta.writeText(JSONObject().put("url", url).put("host", host).put("fetchedAt", now).toString())
                return@withContext IndexFile("market-cache/$hash.json", host, false, now)
            } catch (e: MarketException) {
                attempts += e.attempts.ifEmpty { listOf(MarketAttempt("读取索引", c.host, null, e.message.orEmpty())) }
            } catch (e: Exception) {
                attempts += MarketAttempt("读取索引", c.host, null, marketReason(e))
            } finally { tmp.delete() }
        }
        if (target.isFile && old != null) return@withContext IndexFile("market-cache/$hash.json", old.optString("host"), true, old.optLong("fetchedAt"))
        throw MarketException("读取索引", attempts, "索引读取失败（${java.net.URI(url).host}）")
    }

    private fun validateIndex(file: File) {
        val head = file.inputStream().use { input -> val b = ByteArray(4096); val n = input.read(b); if (n <= 0) "" else String(b, 0, n) }.trimStart()
        if (!head.startsWith("{") || !head.contains("\"format\"") && file.length() < 4096) throw MarketException("解析索引", summary = "返回的不是插件索引（可能被运营商劫持或源已下线）")
    }

    private suspend fun indexFromNpmPackage(c: MarketUrls.FromNpmPackage, out: File): String {
        val pkg = File(out.path + ".tgz")
        try {
            val got = fetchNpm(c.pkg, c.version, pkg, null, "读取索引")
            val bytes = TarGz.extract(pkg, c.path) ?: throw MarketException("读取索引", summary = "npm 包里没有 ${c.path}")
            out.writeBytes(bytes)
            return got.host + "（npm 包）"
        } finally { pkg.delete() }
    }

    // ------------------------------------------------------------ npm 包
    data class NpmFetch(val host: String, val integrity: Integrity?, val registry: MarketUrls.Registry, val dependencies: Int)

    /** registry 测速排序（packument 竞速的副产品，缓存 20 分钟）；用户在设置里固定了源时它排第一。 */
    private fun rankRegistries(winnerOrder: List<MarketUrls.Registry>? = null): List<MarketUrls.Registry> {
        val pinned = settings().registry
        val base = winnerOrder ?: registryRank?.takeIf { System.currentTimeMillis() - it.first < 20 * 60_000L }?.second ?: MarketUrls.REGISTRIES
        val ordered = base + MarketUrls.REGISTRIES.filter { it !in base }
        return ordered.sortedBy { if (it.id == pinned) 0 else 1 }
    }

    /**
     * 解析 name@version 的 packument（多 registry 竞速），再按速度顺序下载 tgz 并做 SRI 校验。
     * 镜像与 npm 官方的 integrity 不一致时拒绝（防镜像投毒）；官方 2.5s 内没回则以镜像为准。
     */
    suspend fun fetchNpm(name: String, version: String?, dest: File, task: String?, step: String = "下载插件包"): NpmFetch = coroutineScope {
        require(MarketUrls.NPM_NAME.matches(name)) { "包名无效：$name" }
        val regs = rankRegistries()
        val urls = regs.map { MarketUrls.packumentUrl(it, name, version) }
        task?.let { MarketActivity.set(MarketTask(it, MarketTask.Phase.Resolving)) }
        val official = async(Dispatchers.IO) { runCatching { downloader.getText(MarketUrls.packumentUrl(MarketUrls.REGISTRIES.first { it.id == "npmjs" }, name, version)) }.getOrNull() }
        val (winUrl, body) = downloader.raceText("解析版本", urls)
        val winner = regs[urls.indexOf(winUrl)]
        registryRank = System.currentTimeMillis() to (listOf(winner) + regs.filter { it != winner })
        val meta = JSONObject(body)
        val resolved = meta.optString("version").ifBlank { version ?: throw MarketException("解析版本", summary = "registry 没有返回版本号") }
        if (version != null && resolved != version) throw MarketException("解析版本", summary = "registry 返回了 $resolved，期望 $version")
        val dist = meta.optJSONObject("dist") ?: JSONObject()
        var expected = Integrity.parse(dist.optString("integrity").takeIf { it.isNotBlank() }, dist.optString("shasum"))
        if (winner.id != "npmjs") {
            val off = withTimeoutOrNull(2500) { official.await() }?.let { runCatching { JSONObject(it).optJSONObject("dist") }.getOrNull() }
            val offIntegrity = off?.let { Integrity.parse(it.optString("integrity").takeIf { s -> s.isNotBlank() }, it.optString("shasum")) }
            if (offIntegrity != null && expected != null && offIntegrity.algorithm == expected.algorithm && offIntegrity != expected)
                throw MarketException("校验", listOf(MarketAttempt("校验", java.net.URI(winUrl).host, null, "镜像的校验值与 npm 官方不一致，已拒绝")))
            if (offIntegrity != null) expected = offIntegrity
        } else official.cancel()
        val deps = meta.optJSONObject("dependencies")?.length() ?: 0
        val candidates = MarketUrls.tarballCandidates(name, resolved, rankRegistries(registryRank?.second), dist.optString("tarball").takeIf { it.isNotBlank() })
        val r = downloader.download(step, candidates, dest, expected, progress = task?.let { t -> MarketDownloader.Progress { b, total, host -> MarketActivity.set(MarketTask(t, MarketTask.Phase.Downloading, b, total, host)) } })
        NpmFetch(r.host, expected, rankRegistries(registryRank?.second).first(), deps)
    }

    /** 内核缺 npm 时装 npm 用的 Alpine 源（测速一次，缓存 30 分钟）。 */
    suspend fun bestAlpineMirror(): String? {
        alpineRank?.takeIf { System.currentTimeMillis() - it.first < 30 * 60_000L }?.let { return it.second }
        val probes = downloader.probe(MarketUrls.ALPINE_MIRRORS.map { "$it/latest-stable/main/aarch64/APKINDEX.tar.gz" })
        val best = probes.firstOrNull { it.millis != null }?.url?.substringBefore("/latest-stable/")
        alpineRank = System.currentTimeMillis() to best
        return best
    }

    // ------------------------------------------------------------ 内核回调 market-fetch / 界面安装
    /**
     * [spec] 来自内核 resolve：{name, version, kind: npm|git, registry?, git:{url,commit,path}}。
     * 下载到 market-downloads/，返回 {file, host, integrity, registry, apkMirror}；失败抛 [MarketException]。
     */
    suspend fun fetchPackage(spec: JSONObject): JSONObject = withContext(Dispatchers.IO) {
        val name = spec.getString("name"); val version = spec.optString("version").ifBlank { null }
        val id = name.removePrefix("@").replace(Regex("[^a-zA-Z0-9-]"), "-").lowercase()
        val dir = File(root, "market-downloads").also { it.mkdirs() }
        val file = File(dir, "$id-${(version ?: "latest").replace(Regex("[^\\w.+-]"), "_")}.tgz")
        try {
            val out = JSONObject().put("file", "market-downloads/${file.name}")
            if (spec.optString("kind") == "git") {
                val git = spec.getJSONObject("git")
                val commit = git.getString("commit")
                val candidates = MarketUrls.githubCandidates(git.getString("url"), commit, settings().githubPrefix)
                if (candidates.isEmpty()) throw MarketException("下载源码包", summary = "只支持 GitHub 上的 git 来源：${git.getString("url")}")
                MarketActivity.set(MarketTask(name, MarketTask.Phase.Downloading))
                val r = downloader.download("下载源码包", candidates, file, null, progress = { b, t, h -> MarketActivity.set(MarketTask(name, MarketTask.Phase.Downloading, b, t, h)) })
                MarketActivity.set(MarketTask(name, MarketTask.Phase.Verifying))
                // git 来源没有 SRI：核对 GitHub 包根目录名带着索引里锁定的提交号（codeload 的根目录是 <repo>-<完整 sha>）。
                val first = TarGz.firstName(file).orEmpty()
                if (!first.substringBefore('/').endsWith(commit) && !first.contains(commit.take(7)))
                    throw MarketException("校验", listOf(MarketAttempt("校验", r.host, null, "源码包与索引锁定的提交 ${commit.take(12)} 不符")))
                out.put("host", r.host).put("integrity", "git:$commit")
            } else {
                val got = fetchNpm(name, version, file, name)
                MarketActivity.set(MarketTask(name, MarketTask.Phase.Verifying, host = got.host))
                out.put("host", got.host).put("integrity", got.integrity?.text ?: JSONObject.NULL).put("registry", got.registry.base + "/")
                if (got.dependencies > 0) bestAlpineMirror()?.let { out.put("apkMirror", it) }
            }
            MarketActivity.set(MarketTask(name, MarketTask.Phase.Installing, host = out.optString("host")))
            out
        } catch (e: Exception) {
            file.delete()
            MarketActivity.set(MarketTask(name, MarketTask.Phase.Failed, error = e.message))
            throw e
        }
    }

    /** README：npm packument 里的 readme（多源竞速，取不到返回 null）。 */
    suspend fun readme(name: String): String? = withContext(Dispatchers.IO) {
        if (!MarketUrls.NPM_NAME.matches(name)) return@withContext null
        val urls = rankRegistries().map { "${it.base}/${name.replace("/", "%2f")}" }
        runCatching { JSONObject(downloader.raceText("读取说明", urls, 12000).second).optString("readme").takeIf { it.isNotBlank() && it != "ERROR: No README data found!" } }.getOrNull()
    }
}
