package app.hoshino.harness.workbench

import android.app.Activity
import android.content.ClipboardManager
import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import app.hoshino.harness.core.Hoshino
import app.hoshino.harness.phone.MacroRunner
import app.hoshino.harness.phone.PhoneController
import java.lang.ref.WeakReference
import java.time.ZonedDateTime
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*

/** No clipboard or notification text enters storage, the bridge, or an action.
 * Events select a pre-authored program. Delivery is at most once, including after process death. */
internal class TriggerBus private constructor(private val ctx:Context) {
    private val store=MacroStore.of(ctx)
    private val state=ctx.getSharedPreferences("hmacro-dispatch-v1",Context.MODE_PRIVATE)
    private val main=Handler(Looper.getMainLooper())
    private val pending=Any()
    private val manager get()=WorkManager.getInstance(ctx)
    private var foreground:WeakReference<Activity>?=null
    private var clipManager:ClipboardManager?=null
    private var clipHook:ClipboardManager.OnPrimaryClipChangedListener?=null
    private val running=java.util.concurrent.ConcurrentHashMap<String,String>()

    fun changed(m:StoredMacro?,old:StoredMacro?) {
        if(old!=null) {
            manager.cancelAllWorkByTag(tag(old))
            state.edit().remove("level."+old.id).remove("last."+old.id).remove("time."+old.id).apply()
            if(running[old.id]==old.version)PhoneController.of(ctx).stop(old.owner.ifEmpty { "local-macro-"+old.id },"宏已移除或更新")
        }
        if(m?.rule?.enabled==true) {
            if(m.rule.kind==MacroEvent.Cron) schedule(m)
            if(m.rule.kind==MacroEvent.Wifi || m.rule.kind==MacroEvent.Charging) sample(deviceState(ctx))
        }
        main.post { refreshClip() }
    }
    fun restore() {
        store.all().filter { it.rule.enabled && it.rule.kind==MacroEvent.Cron }.forEach(::schedule)
        sample(deviceState(ctx))
    }
    private fun tag(m:StoredMacro)="hmacro-"+m.id+"-"+m.version
    private fun schedule(m:StoredMacro) {
        val at=MacroCron(m.rule.filter).next(ZonedDateTime.now())?.toInstant()?.toEpochMilli() ?: return
        enqueue(m,at,true)
    }
    private fun enqueue(m:StoredMacro,at:Long,cron:Boolean) {
        val key=tag(m)+"-"+at
        val token=UUID.nameUUIDFromBytes(key.toByteArray()).toString()
        val task=OneTimeWorkRequestBuilder<MacroEventWorker>().addTag(tag(m)).addTag("hmacro-dispatch")
            .setInitialDelay((at-System.currentTimeMillis()).coerceAtLeast(0),TimeUnit.MILLISECONDS)
            .setInputData(workDataOf("macro" to m.id,"version" to m.version,"key" to token,"when" to at,"cron" to cron))
            .build()
        manager.enqueueUniqueWork(key,ExistingWorkPolicy.KEEP,task)
    }
    private fun fire(m:StoredMacro) {
        val now=System.currentTimeMillis()
        synchronized(pending) {
            if(now-state.getLong("last."+m.id,0L) in 0L until 60000L || running.containsKey(m.id)) return
            if(!state.edit().putLong("last."+m.id,now).commit())return
            enqueue(m,now,false)
        }
    }
    @Suppress("DEPRECATION")
    private fun currentSsid():String?=runCatching {
        if(ctx.checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION)!=
            android.content.pm.PackageManager.PERMISSION_GRANTED) return null
        ctx.getSystemService(WifiManager::class.java)?.connectionInfo?.ssid?.removeSurrounding("\"")
            ?.takeIf { it.isNotBlank() && it!="<unknown ssid>" }
    }.getOrNull()
    fun sample(device:DeviceTriggerState) {
        val list=store.all().filter { it.rule.enabled && it.rule.kind in setOf(MacroEvent.Charging,MacroEvent.Wifi) }
        if(list.isEmpty())return
        val ssid=if(device.wifi==true && list.any { it.rule.kind==MacroEvent.Wifi })currentSsid() else null
        for(m in list) {
            val level=when(m.rule.kind){
                MacroEvent.Charging -> device.charging
                MacroEvent.Wifi -> if(device.wifi==false)false else ssid?.let { it==m.rule.filter }
                else -> null
            } ?: continue
            val activated=synchronized(pending) {
                val key="level."+m.id
                val old=if(state.contains(key))state.getBoolean(key,false) else null
                val changed=old!=level && state.edit().putBoolean(key,level).commit()
                changed && shouldFireTrigger(old,level)
            }
            if(activated)fire(m)
        }
    }
    fun text(kind:MacroEvent,pkg:String,body:CharSequence) {
        require(kind==MacroEvent.Notice || kind==MacroEvent.Clipboard)
        if(kind==MacroEvent.Notice && (pkg==ctx.packageName || pkg.isBlank()))return
        store.all().filter { it.rule.accepts(kind,pkg,body) }.forEach(::fire)
    }

    fun resume(activity:Activity) {
        foreground=WeakReference(activity)
        refreshClip()
    }
    fun pause(activity:Activity) {
        if(foreground?.get()!==activity)return
        foreground=null
        refreshClip()
    }
    private fun refreshClip() {
        clipHook?.let { clipManager?.removePrimaryClipChangedListener(it) }
        clipHook=null
        clipManager=null
        val activity=foreground?.get() ?: return
        if(!store.all().any { it.rule.kind==MacroEvent.Clipboard && it.rule.enabled })return
        val mgr=activity.getSystemService(ClipboardManager::class.java) ?: return
        val hook=ClipboardManager.OnPrimaryClipChangedListener {
            if(foreground?.get()!==activity || !activity.hasWindowFocus())return@OnPrimaryClipChangedListener
            runCatching {
                if(mgr.primaryClipDescription?.extras?.getBoolean("android.content.extra.IS_SENSITIVE",false)==true)
                    return@runCatching
                val clip=mgr.primaryClip?.takeIf { it.itemCount==1 }?.getItemAt(0)?.text?.take(320) ?: return@runCatching
                Hoshino.appScope.launch(Dispatchers.Default) { text(MacroEvent.Clipboard,"",clip) }
            }
        }
        mgr.addPrimaryClipChangedListener(hook)
        clipManager=mgr
        clipHook=hook
    }

    internal fun claim(id:String,at:Long):Boolean = synchronized(pending) {
        val key="time."+id
        if(at<=state.getLong(key,0L) || at<=state.getLong("stop",0))false
        else state.edit().putLong(key,at).commit()
    }
    fun emergency() {
        state.edit().putLong("stop",System.currentTimeMillis()).apply()
        for(id in running.keys)store.get(id)?.let { m ->
            PhoneController.of(ctx).stop(m.owner.ifEmpty { "local-macro-"+id },"音量下键急停")
        }
    }
    val busy get()=running.isNotEmpty()
    suspend fun consume(id:String,version:String,key:String,at:Long,cron:Boolean,attempt:Int) {
        val m=store.get(id)?.takeIf { it.version==version && it.rule.enabled } ?: return
        if(cron && m.rule.kind==MacroEvent.Cron)schedule(m)
        if(at<=0L || !claim(id,at))return
        if(attempt>0 || System.currentTimeMillis()-at !in -1500L..900000L) {
            store.status(m,if(attempt>0)"outcome_unknown" else "late_event")
            return
        }
        if(running.putIfAbsent(id,version)!=null) { store.status(m,"busy");return }
        try { MacroRunner.start(ctx,m,false,key) }
        finally { running.remove(id,version) }
    }
    companion object {
        @Volatile private var instance:TriggerBus?=null
        fun of(context:Context):TriggerBus=instance ?: synchronized(this){
            instance ?: TriggerBus(context.applicationContext).also { instance=it }
        }
    }
}

class MacroEventWorker(context:Context,params:WorkerParameters):CoroutineWorker(context,params) {
    override suspend fun doWork():Result {
        val id=inputData.getString("macro") ?: return Result.failure()
        val revision=inputData.getString("version") ?: return Result.failure()
        val key=inputData.getString("key") ?: return Result.failure()
        TriggerBus.of(applicationContext).consume(id,revision,key,inputData.getLong("when",0L),
            inputData.getBoolean("cron",false),runAttemptCount)
        return Result.success()
    }
}
