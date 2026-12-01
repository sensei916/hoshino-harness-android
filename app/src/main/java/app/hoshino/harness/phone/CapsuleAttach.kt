package app.hoshino.harness.phone

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import app.hoshino.harness.core.AppMedia
import app.hoshino.harness.core.Attachment
import app.hoshino.harness.core.AttachmentKind
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlinx.coroutines.launch

/**
 * m2.26 悬浮卡输入框旁的「添加图片或文件」（用户 2026-12-01 19:04：「输入框旁边的那个是放入图片或文件的不是最小化」）。
 *
 * 待发附件（纯数据，JVM 可测）：最多 [MAX] 个，同一个 id 不重复；发出成功才清空（发失败附件还在）。
 * 与主对话页同一个 [Attachment] / [AppMedia] 链路：文件先复制进 cache/imports，发送时 DshHarnessClient.promptContent
 * 把图片转成 image 块、文件经 uploadFile 上传，插话（steer）同样带附件。
 */
class CapsuleAttachments {
    private val items = ArrayList<Attachment>()
    val list: List<Attachment> get() = items.toList()
    val isEmpty: Boolean get() = items.isEmpty()
    val hasImages: Boolean get() = items.any { it.kind == AttachmentKind.Image || it.kind == AttachmentKind.Camera }

    /** 加进来，返回实际加进的个数（超出上限的丢掉）。 */
    fun add(more: List<Attachment>): Int {
        var n = 0
        for (a in more) { if (items.size >= MAX) break; if (items.none { it.id == a.id }) { items += a; n++ } }
        return n
    }

    fun remove(id: String): Boolean = items.removeAll { it.id == id }
    fun clear() = items.clear()

    /** 发送时附件归属：只在发出成功后清掉当时发出的那些（期间新加的不受影响）。 */
    fun sent(which: List<Attachment>) { items.removeAll { a -> which.any { it.id == a.id } } }

    /** 卡片上的 chip 文本：文件名过长时保留扩展名，中间省略。 */
    companion object {
        const val MAX = 9
        fun chipLabel(name: String, max: Int = 14): String {
            if (name.length <= max) return name
            val dot = name.lastIndexOf('.')
            val ext = if (dot > 0 && name.length - dot <= 6) name.substring(dot) else ""
            val head = name.substring(0, (max - ext.length - 1).coerceAtLeast(1))
            return "$head…$ext"
        }

        /** 只有附件没有字时发出的文字（与主对话页一致：空字也能发；这里补一句让 AI 知道要看附件）。 */
        fun textFor(text: String, attachments: List<Attachment>): String =
            if (text.isNotBlank() || attachments.isEmpty()) text.trim() else if (attachments.size == 1) "（见附件）" else "（见 ${attachments.size} 个附件）"
    }
}

/**
 * 悬浮窗 → 系统选择器 → 回到悬浮卡 的中转。
 * 选择器只能由 Activity 拉起，所以用透明蹦床 [AttachPickActivity]：单独的 taskAffinity、不进最近任务，
 * 选完（或取消）就 finish，用户回到原来的 App，悬浮卡还开着，不会被带回 Hoshino 主界面。
 *
 * m2.27：
 *  - 挂起状态由 [CapsulePickFlow] 管（结果回传 / 蹦床生命周期 / 用户操作 结束，不看前台包名）；
 *  - 结果先写进 filesDir/capsule/pick-result.json 再通知（[pending] 是 StateFlow，不会因为暂时没有订阅者丢掉），
 *    进程在选图期间被系统杀掉、蹦床重建交回结果后，悬浮层重新起来时从文件里取回，回到卡片；
 *  - 蹦床本身的窗口不算「Hoshino 在前台」（[isTrampoline]）。
 */
object CapsuleAttachInbox {
    enum class Source(val key: String) { Photo("photo"), File("file") }
    data class Result(val attachments: List<Attachment>, val error: String? = null, val at: Long = System.currentTimeMillis())

    val flow = CapsulePickFlow()
    /** 挂起状态有变化（开始 / 蹦床起来 / 结束）时 +1，悬浮层据此刷新。 */
    private val _changes = MutableStateFlow(0L)
    val changes: StateFlow<Long> = _changes.asStateFlow()
    private val _pending = MutableStateFlow<Result?>(null)
    /** 等悬浮卡收下的结果（持久化）。 */
    val pending: StateFlow<Result?> = _pending.asStateFlow()

    @Volatile private var loaded = false
    private fun file(ctx: Context) = File(ctx.filesDir, "capsule/pick-result.json")

    /** 兼容 m2.26 调用方。 */
    val picking: Boolean get() = synchronized(flow) { flow.hidesCard }
    val holdsCard: Boolean get() = synchronized(flow) { flow.holdsCard }

    private fun bump(event: String) { _changes.value = _changes.value + 1; OverlayLog.add("pick: $event → ${flow.phase}") }

    /** 进程（重新）起来时读一次持久化的结果。 */
    fun load(ctx: Context) {
        if (loaded) return
        loaded = true
        val f = file(ctx)
        val r = runCatching { decode(f.readText()) }.getOrNull()
        if (r == null || System.currentTimeMillis() - r.at > CapsulePickFlow.PERSIST_TTL_MS) { f.delete(); return }
        if (_pending.value == null) { _pending.value = r; OverlayLog.add("pick: restored ${r.attachments.size} from disk") }
    }

    fun start(ctx: Context, source: Source): Boolean {
        load(ctx)
        synchronized(flow) { if (!flow.start(System.currentTimeMillis())) return false }
        bump("start ${source.key}")
        val i = Intent(ctx, AttachPickActivity::class.java)
            .putExtra(AttachPickActivity.EXTRA_SOURCE, source.key)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
        return runCatching { ctx.startActivity(i) }.onFailure { synchronized(flow) { flow.launchFailed() }; bump("launch failed: ${it.javaClass.simpleName}") }.isSuccess
    }

    fun trampolineCreated() { synchronized(flow) { flow.trampolineCreated(System.currentTimeMillis()) }; bump("trampoline up") }

    fun trampolineDestroyed(ctx: Context) {
        val needEmpty = synchronized(flow) { flow.trampolineDestroyed(System.currentTimeMillis()) }
        if (needEmpty) offer(ctx, Result(emptyList()), viaFlow = false)
        bump("trampoline gone")
    }

    /** 蹦床交回结果：先落盘再通知。 */
    fun deliver(ctx: Context, r: Result) {
        val accept = synchronized(flow) { flow.result(System.currentTimeMillis(), r.attachments.isEmpty() && r.error == null) }
        if (accept) offer(ctx, r, viaFlow = false)
        bump("result ${r.attachments.size}${if (r.error != null) " error" else ""}")
    }

    private fun offer(ctx: Context, r: Result, @Suppress("UNUSED_PARAMETER") viaFlow: Boolean) {
        if (r.attachments.isNotEmpty()) runCatching { file(ctx).apply { parentFile?.mkdirs() }.writeText(encode(r)) }
        // 已有未收下的非空结果时，空结果不覆盖它。
        val cur = _pending.value
        if (cur != null && cur.attachments.isNotEmpty() && r.attachments.isEmpty()) return
        _pending.value = r
    }

    /** 用户点了球 / 主动取消。 */
    fun userCancel() { synchronized(flow) { flow.userCancel(System.currentTimeMillis()) }; bump("user cancel") }

    /** 定时检查（悬浮层按 [nextCheckAt] 调）。超时 → 空结果，卡片回来。 */
    fun tick(ctx: Context) {
        val timedOut = synchronized(flow) { flow.tick(System.currentTimeMillis()) }
        if (timedOut) {
            val why = if (flow.lastEnd == CapsulePickFlow.End.LaunchTimeout) "选择器没有打开。小米/澎湃 OS 请在 应用设置 → 权限 里允许 Hoshino「后台弹出界面」" else null
            offer(ctx, Result(emptyList(), why), viaFlow = false); bump("timeout")
        } else _changes.value = _changes.value + 1
    }
    fun nextCheckAt(): Long? = synchronized(flow) { flow.nextCheckAt() }

    /** 悬浮卡收下结果：清掉内存与磁盘。 */
    fun consume(ctx: Context): Result? {
        val r = _pending.value ?: return null
        _pending.value = null
        runCatching { file(ctx).delete() }
        return r
    }

    fun isTrampoline(className: CharSequence?): Boolean = className?.toString() == AttachPickActivity::class.java.name

    internal fun encode(r: Result): String = JSONObject().put("at", r.at).put("error", r.error ?: JSONObject.NULL)
        .put("items", JSONArray().apply { r.attachments.forEach { a -> put(JSONObject().put("id", a.id).put("name", a.name).put("kind", a.kind.name).put("size", a.sizeLabel)) } })
        .toString()

    internal fun decode(s: String): Result {
        val o = JSONObject(s)
        val items = o.getJSONArray("items")
        val list = (0 until items.length()).map { i -> items.getJSONObject(i).let { Attachment(it.getString("id"), it.getString("name"), runCatching { AttachmentKind.valueOf(it.getString("kind")) }.getOrDefault(AttachmentKind.File), it.optString("size")) } }
        return Result(list, if (o.isNull("error")) null else o.optString("error"), o.optLong("at"))
    }
}

/** 透明蹦床：拉起系统照片选择器（多选 ≤ 9）或文件选择器（任意类型、多选），复制进 cache/imports 后交回悬浮卡。 */
class AttachPickActivity : ComponentActivity() {
    private var delivered = false
    private val photos = registerForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(CapsuleAttachments.MAX)) { done(it, AttachmentKind.Image) }
    private val files = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { done(it, AttachmentKind.File) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        CapsuleAttachInbox.load(applicationContext)
        CapsuleAttachInbox.trampolineCreated()
        delivered = savedInstanceState?.getBoolean(KEY_DELIVERED) == true
        if (savedInstanceState != null) return // 重建（含进程被杀后重建）：选择器结果会回到这一个实例
        val ok = runCatching {
            when (intent.getStringExtra(EXTRA_SOURCE)) {
                CapsuleAttachInbox.Source.File.key -> files.launch(arrayOf("*/*"))
                else -> photos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            }
        }
        if (ok.isFailure) finishWith(CapsuleAttachInbox.Result(emptyList(), "打不开选择器：" + (ok.exceptionOrNull()?.message ?: "")))
    }

    override fun onSaveInstanceState(outState: Bundle) { super.onSaveInstanceState(outState); outState.putBoolean(KEY_DELIVERED, delivered) }

    private fun done(uris: List<Uri>?, kind: AttachmentKind) {
        if (uris.isNullOrEmpty()) return finishWith(CapsuleAttachInbox.Result(emptyList()))
        lifecycleScope.launch {
            val media = AppMedia(applicationContext)
            val out = ArrayList<Attachment>()
            var error: String? = null
            // 在本 Activity 还活着时复制完：系统给的读权限跟着接收方 Activity，finish 后可能失效。
            for (u in uris.take(CapsuleAttachments.MAX)) runCatching { media.import(u, kind).attachment }.onSuccess { out += it }.onFailure { error = it.message ?: "附件导入失败" }
            finishWith(CapsuleAttachInbox.Result(out, error))
        }
    }

    private fun finishWith(r: CapsuleAttachInbox.Result) {
        if (!delivered) { delivered = true; CapsuleAttachInbox.deliver(applicationContext, r) }
        if (!isFinishing) finish()
        @Suppress("DEPRECATION") overridePendingTransition(0, 0)
    }

    override fun onDestroy() {
        // 只在真正结束时算「蹦床走了」；转屏等重建不算（configChanges 已覆盖常见情况）。
        if (isFinishing || !isChangingConfigurations) CapsuleAttachInbox.trampolineDestroyed(applicationContext)
        super.onDestroy()
    }

    companion object { const val EXTRA_SOURCE = "source"; private const val KEY_DELIVERED = "delivered" }
}
