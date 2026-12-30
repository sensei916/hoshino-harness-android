package app.hoshino.harness.phone

import android.content.Context
import android.os.SystemClock
import app.hoshino.harness.core.ConnectionState
import app.hoshino.harness.core.DshHarnessClient
import app.hoshino.harness.core.Hoshino
import app.hoshino.harness.core.KernelKeepAlive
import app.hoshino.harness.core.PermissionTier
import app.hoshino.harness.workbench.MacroStore
import app.hoshino.harness.workbench.StoredMacro
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.util.UUID

internal object MacroRunner {
    private val jobs=java.util.concurrent.ConcurrentHashMap.newKeySet<Job>()
    val busy get()=jobs.isNotEmpty()
    fun stopAll() { jobs.forEach { it.cancel(CancellationException("已停止虚拟屏宏")) } }
    /** App-originated run, including scheduled invocations. Re-evaluate the owning session before each run. */
    suspend fun start(context:Context,m:StoredMacro,manual:Boolean,dispatch:String=UUID.randomUUID().toString()):JSONObject =
        withContext(Dispatchers.IO) {
            val store=MacroStore.of(context)
            fun valid()=store.get(m.id)?.let { it.version==m.version && (manual||it.rule.enabled) }==true
            fun refused(code:String):JSONObject {
                store.status(m,code)
                return JSONObject().put("ok",false).put("reason",code)
            }
            if(!valid()) return@withContext refused("stale_revision")
            if(KernelKeepAlive.userStopped(context))return@withContext refused("kernel_stopped")
            val client=Hoshino.client as? DshHarnessClient ?: return@withContext refused("kernel_unavailable")
            val work=currentCoroutineContext().job
            jobs.add(work)
            try {
                client.startKernel()
                withTimeout(45000){ client.connection.first { it==ConnectionState.Connected } }
                val owner=m.owner.ifBlank { null }
                if(owner!=null) {
                    val session=client.sessions.value.find { it.id==owner && !it.archived }
                    if(session==null || session.tier==PermissionTier.ReadOnly || session.presetId=="chat")
                        return@withContext refused("owner_unavailable")
                }
                // A manual user gesture uses the normal step gate. Background execution inherits none only.
                val free=client.approvalState(owner).noApproval
                if(!manual && !free)return@withContext refused("requires_manual_start")
                if(!valid())return@withContext refused("stale_revision")
                val request=JSONObject().put("action","macro_run").put("id",m.id).put("lane",m.definition.lane)
                    .put("revision",m.version).put("sessionId",owner ?: "local-macro-"+m.id)
                    .put("dispatch_id",dispatch).put("no_approval",free)
                val job=currentCoroutineContext().job
                val controller=PhoneController.of(context)
                withTimeout(120000){controller.handle(request,active={job.isActive && valid()})}
                    .also { store.status(m,it.optString("reason","unavailable")) }
            } catch(_:TimeoutCancellationException) { refused("timeout") }
            catch(c:CancellationException) { store.status(m,"cancelled");throw c }
            catch(_:Exception) { refused("unavailable") }
            finally { jobs.remove(work) }
        }
}

internal suspend fun PhoneLane.runLocalMacro(sid:String,body:JSONObject,ticket:PhoneDispatches.Ticket,
                      active:()->Boolean):JSONObject {
    val id=body.getString("id")
    val store=MacroStore.of(context)
    val macro=store.get(id) ?: error("宏已不存在")
    val program=macro.definition
    require(macro.owner==sid || (macro.owner.isEmpty() && sid=="local-macro-"+id))
    require(program.lane==laneId && macro.version==body.getString("revision"))
    val start=SystemClock.elapsedRealtime()
    val job=currentCoroutineContext().job
    val epoch=stopTicks.value
    ticket.valid={ job.isActive && active() && store.get(id)?.version==macro.version }
    fun running()=job.isActive && active() && ticket.stopped(manual)==null && epoch==stopTicks.value &&
        store.get(id)?.version==macro.version
    if(!running())return JSONObject().put("ok",false).put("reason","stopped")
    requireReady()
    awaitUnlock(sid,start,ticket)?.let { return it }
    return lock.withLock {
        val port=screenFor(requireReady())
        claim(sid)
        touchIdle()
        try {
            MacroInterpreter.run(program,::running,{
                currentCoroutineContext().ensureActive()
                port.read().also { shown[sid]=it }
            }) { encoded ->
                val request=JSONObject().put("program",encoded).put("enforce_gates",true)
                    .put("no_approval",body.optBoolean("no_approval",false))
                runSteps(sid,request,MacroVm.decode(encoded),start,ticket)
            }.also {
                consent.audit("macro lane=$laneId steps="+it.optInt("steps")+" result="+it.optString("reason"))
                it.put("elapsed_ms",SystemClock.elapsedRealtime()-start)
            }
        } finally {
            _state.update {
                if (it.sessionId==sid && it.status!=PhoneTaskState.Status.TakenOver)
                    it.copy(status=PhoneTaskState.Status.Idle,reason=null) else it
            }
        }
    }
}
