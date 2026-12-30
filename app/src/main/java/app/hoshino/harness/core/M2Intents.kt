package app.hoshino.harness.core
import android.content.Context
import android.content.Intent
import android.os.Build
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import java.util.UUID

data class SharedTask(
    val id: String = UUID.randomUUID().toString(),
    val text: String = "",
    val attachment: Attachment? = null,
    val newTask: Boolean = false,
    val groupDraft: Boolean = false,
    val suggestedModel: ModelRef? = null,
    val notice: String? = null,
)

object M2Intents {
    val pending = MutableStateFlow<SharedTask?>(null)

    suspend fun receive(context: Context, intent: Intent) {
        if (intent.action==MicroToolWidget.OPEN) {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { MicroToolWidget.consume(context,intent) }
            return
        }
        val text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString() ?: intent.getStringExtra("hoshino.prompt").orEmpty()
        val share = intent.action == Intent.ACTION_SEND
        @Suppress("DEPRECATION")
        val uri = if (share) intent.getParcelableExtra<android.net.Uri>(Intent.EXTRA_STREAM) else null
        var notice: String? = null
        val attachment = uri?.let { selected ->
            try {
                require(selected.scheme == android.content.ContentResolver.SCHEME_CONTENT)
                val image = intent.type?.startsWith("image/") == true &&
                    context.contentResolver.getType(selected)?.startsWith("image/") == true
                if (image) AppMedia(context).import(selected,AttachmentKind.Image).attachment
                else LocalDocumentRefs(context).pick(selected).toChatAttachment()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Many share sheets grant temporary access only. Do not quietly copy or upload
                // the document, and don't discard any shared text merely because it lost a grant.
                notice = "无法保留这个共享文件的读取权限，请在输入框的「引用原文件」里重新选择"
                null
            }
        }
        val newRequested = intent.getBooleanExtra("hoshino.new",false)
        if (text.isNotBlank() || attachment != null || newRequested || notice != null) {
            pending.value = SharedTask(text=text,attachment=attachment,
                newTask=newRequested || share && (text.isNotBlank() || attachment!=null),notice=notice)
        }
    }
}
class M2TileService : android.service.quicksettings.TileService() {
    override fun onClick() {
        super.onClick()
        val intent = Intent(this, app.hoshino.harness.MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra("hoshino.new", true)
        if (Build.VERSION.SDK_INT >= 34) {
            startActivityAndCollapse(android.app.PendingIntent.getActivity(
                this, 84, intent,
                android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT,
            ))
        } else {
            collapseOnFrameworkBefore34(intent)
        }
    }

    // PendingIntent overload does not exist on 29–33. This method also guards
    // itself so an accidental future caller cannot hit the removed newer path.
    @android.annotation.SuppressLint("StartActivityAndCollapseDeprecated")
    @Suppress("DEPRECATION")
    private fun collapseOnFrameworkBefore34(intent: Intent) {
        if (Build.VERSION.SDK_INT < 34) startActivityAndCollapse(intent)
    }
}
