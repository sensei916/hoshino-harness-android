package app.hoshino.harness.phone

import android.content.Context
import android.view.KeyEvent
import app.hoshino.harness.core.Hoshino
import app.hoshino.harness.core.DshHarnessClient
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicLong

object HardwareKillSwitch {
    private val last = AtomicLong(-1L)
    fun handle(context:Context,event:KeyEvent):Boolean {
        if(event.keyCode!=KeyEvent.KEYCODE_VOLUME_DOWN || event.action!=KeyEvent.ACTION_DOWN || event.repeatCount!=0) return false
        return request(context,event.eventTime)
    }
    fun abort(context:Context):Boolean=request(context,null)
    private fun request(context:Context,time:Long?):Boolean {
        val client = runCatching { Hoshino.client }.getOrNull() ?: return false
        val sessions=client.sessions.value.filter { it.running }.map { it.id }
        val controller=PhoneController.of(context)
        if(time!=null && !MacroRunner.busy && sessions.isEmpty() && controller.pool.displays.value.values.none {
               it.liveStream.active || it.state.value.status!=PhoneTaskState.Status.Idle }) return false
        if(time!=null && last.getAndSet(time)==time)return true
        controller.stop(null,if(time==null) "工作台急停" else "音量下键急停")
        MacroRunner.stopAll()
        app.hoshino.harness.workbench.TriggerBus.of(context).emergency()
        controller.pool.displays.value.values.forEach { it.liveStream.clear() }
        Hoshino.appScope.launch {
            runCatching { (client as? DshHarnessClient)?.control("m4",JSONObject().put("op","stop")) }
        }
        sessions.forEach { sid -> Hoshino.appScope.launch { runCatching { client.stop(sid) } } }
        return true
    }
}
