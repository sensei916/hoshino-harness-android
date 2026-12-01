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
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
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
 * 悬浮窗 → 系统选择器 → 回到悬浮卡 的中转（进程内单例）。
 * 选择器只能由 Activity 拉起，所以用透明蹦床 [AttachPickActivity]：单独的 taskAffinity、不进最近任务，
 * 选完（或取消）就 finish，用户回到原来的 App，悬浮卡还开着，不会被带回 Hoshino 主界面。
 */
object CapsuleAttachInbox {
    enum class Source(val key: String) { Photo("photo"), File("file") }
    data class Result(val attachments: List<Attachment>, val error: String? = null)

    /** 选择器开着：悬浮卡暂时隐藏，前台变成 Hoshino（蹦床）也不收起。 */
    @Volatile var picking: Boolean = false
        private set
    private val _results = MutableSharedFlow<Result>(extraBufferCapacity = 4)
    val results: SharedFlow<Result> = _results.asSharedFlow()

    fun start(ctx: Context, source: Source): Boolean {
        picking = true
        val i = Intent(ctx, AttachPickActivity::class.java)
            .putExtra(AttachPickActivity.EXTRA_SOURCE, source.key)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
        return runCatching { ctx.startActivity(i) }.onFailure { picking = false }.isSuccess
    }

    fun deliver(r: Result) { picking = false; _results.tryEmit(r) }
}

/** 透明蹦床：拉起系统照片选择器（多选 ≤ 9）或文件选择器（任意类型、多选），复制进 cache/imports 后交回悬浮卡。 */
class AttachPickActivity : ComponentActivity() {
    private var delivered = false
    private val photos = registerForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(CapsuleAttachments.MAX)) { done(it, AttachmentKind.Image) }
    private val files = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { done(it, AttachmentKind.File) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) return // 进程内重建：选择器结果会回到这一个实例
        val ok = runCatching {
            when (intent.getStringExtra(EXTRA_SOURCE)) {
                CapsuleAttachInbox.Source.File.key -> files.launch(arrayOf("*/*"))
                else -> photos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            }
        }
        if (ok.isFailure) finishWith(CapsuleAttachInbox.Result(emptyList(), "打不开选择器：" + (ok.exceptionOrNull()?.message ?: "")))
    }

    private fun done(uris: List<Uri>, kind: AttachmentKind) {
        if (uris.isEmpty()) return finishWith(CapsuleAttachInbox.Result(emptyList()))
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
        if (!delivered) { delivered = true; CapsuleAttachInbox.deliver(r) }
        finish()
        @Suppress("DEPRECATION") overridePendingTransition(0, 0)
    }

    override fun onDestroy() {
        if (isFinishing && !delivered) { delivered = true; CapsuleAttachInbox.deliver(CapsuleAttachInbox.Result(emptyList())) }
        super.onDestroy()
    }

    companion object { const val EXTRA_SOURCE = "source" }
}
