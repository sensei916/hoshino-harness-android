package app.hoshino.harness.core
import android.content.Context
import android.content.Intent
import android.os.Build
import kotlinx.coroutines.flow.MutableStateFlow
import java.util.UUID
data class SharedTask(val id:String=UUID.randomUUID().toString(),val text:String="",val attachment:Attachment?=null,val newTask:Boolean=false)
object M2Intents {
    val pending=MutableStateFlow<SharedTask?>(null)
    suspend fun receive(context:Context,intent:Intent){
        val text=intent.getStringExtra(Intent.EXTRA_TEXT)?:intent.getStringExtra("hoshino.prompt").orEmpty()
        @Suppress("DEPRECATION") val uri=intent.getParcelableExtra<android.net.Uri>(Intent.EXTRA_STREAM)
        val attachment=uri?.let{AppMedia(context).import(it,if(context.contentResolver.getType(it)?.startsWith("image/")==true)AttachmentKind.Image else AttachmentKind.File).attachment}
        if(text.isNotBlank()||attachment!=null||intent.getBooleanExtra("hoshino.new",false))pending.value=SharedTask(text=text,attachment=attachment,newTask=intent.action==Intent.ACTION_SEND||intent.getBooleanExtra("hoshino.new",false))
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
