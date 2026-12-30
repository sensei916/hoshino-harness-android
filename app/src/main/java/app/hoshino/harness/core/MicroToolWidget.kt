package app.hoshino.harness.core

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.widget.RemoteViews
import app.hoshino.harness.MainActivity
import app.hoshino.harness.R
import kotlinx.coroutines.flow.MutableStateFlow
import java.security.MessageDigest

/** Expose only the user-pinned label. A launcher cannot choose a session, edit state or run an action. */
class MicroToolWidget : AppWidgetProvider() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != BIND) { super.onReceive(context,intent);return }
        val app=context.applicationContext
        val id=intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID,-1)
        val manager=AppWidgetManager.getInstance(app)
        if (id !in manager.getAppWidgetIds(ComponentName(app,MicroToolWidget::class.java))) return
        val key=resolve(app,intent.getStringExtra(DIGEST)) ?: return
        store(app).edit().putString(id.toString(),digest(key)).apply()
        manager.updateAppWidget(id,views(app,id,key))
    }

    override fun onUpdate(context:Context,manager:AppWidgetManager,ids:IntArray) {
        ids.forEach { id ->
            val key=resolve(context,store(context).getString(id.toString(),null))
            manager.updateAppWidget(id,views(context,id,key))
        }
    }

    override fun onDeleted(context:Context,ids:IntArray) {
        val editor=store(context).edit()
        ids.forEach { editor.remove(it.toString()) }
        editor.apply()
    }

    companion object {
        private const val BIND="app.hoshino.harness.widget.BIND_MICRO"
        internal const val OPEN="app.hoshino.harness.widget.OPEN_MICRO"
        private const val DIGEST="app.hoshino.harness.widget.digest"
        class OpenRequest(val key:LiveSurfaceKey?)
        val requested=MutableStateFlow<OpenRequest?>(null)
        private fun store(context:Context)=context.getSharedPreferences("micro-pins",Context.MODE_PRIVATE)
        internal fun digest(key:LiveSurfaceKey):String =
            MessageDigest.getInstance("SHA-256").digest((key.sessionId+"\u0000"+key.callId).toByteArray())
                .joinToString("") { "%02x".format(it) }

        internal fun resolve(context:Context,id:String?):LiveSurfaceKey? {
            if (id==null || !id.matches(Regex("[0-9a-f]{64}"))) return null
            val key=LiveSurfaceStore.pins(context).singleOrNull { digest(it)==id } ?: return null
            return key.takeIf { LiveSurfaceStore.read(context,it.sessionId,it.callId)!=null }
        }

        internal fun openIntent(context:Context,key:LiveSurfaceKey?)=
            Intent(context,MainActivity::class.java).setAction(OPEN)
                .putExtra(DIGEST,key?.let { digest(it) })
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)

        fun consume(context:Context,intent:Intent):Boolean {
            if (intent.action!=OPEN) return false
            requested.value=OpenRequest(resolve(context,intent.getStringExtra(DIGEST)))
            intent.removeExtra(DIGEST)
            intent.action=Intent.ACTION_MAIN
            return true
        }

        internal fun views(context:Context,id:Int,key:LiveSurfaceKey?)=
            RemoteViews(context.packageName,R.layout.micro_tool_widget).apply {
                setTextViewText(R.id.micro_title,key?.title?.take(48) ?: "我的微工具")
                setTextViewText(R.id.micro_action,if (key!=null)"继续使用   ›" else "打开工作台   ›")
                val open=PendingIntent.getActivity(context,id,openIntent(context,key),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
                setOnClickPendingIntent(R.id.micro_widget,open)
            }

        fun request(context:Context,key:LiveSurfaceKey):Boolean = runCatching {
            val manager=AppWidgetManager.getInstance(context)
            if (!manager.isRequestPinAppWidgetSupported || resolve(context,digest(key))==null) return false
            val bind=Intent(context,MicroToolWidget::class.java).setAction(BIND).putExtra(DIGEST,digest(key))
            val flags=PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_CANCEL_CURRENT or
                (if(Build.VERSION.SDK_INT>=31)PendingIntent.FLAG_MUTABLE else 0)
            val callback=PendingIntent.getBroadcast(context,digest(key).hashCode(),bind,flags)
            manager.requestPinAppWidget(ComponentName(context,MicroToolWidget::class.java),null,callback)
        }.getOrDefault(false)

        fun refresh(context:Context) {
            val manager=AppWidgetManager.getInstance(context)
            val ids=manager.getAppWidgetIds(ComponentName(context,MicroToolWidget::class.java))
            if(ids.isNotEmpty())MicroToolWidget().onUpdate(context,manager,ids)
        }
    }
}
