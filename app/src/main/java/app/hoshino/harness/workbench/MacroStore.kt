package app.hoshino.harness.workbench

import android.content.Context
import app.hoshino.harness.phone.HMacro
import app.hoshino.harness.phone.HybridLocator
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

internal data class StoredMacro(val id:String,val owner:String,val definition:HMacro,val rule:MacroRule,
        val modified:Long,val last:String="",val lastAt:Long=0L) {
    val version:String get()=HybridLocator.hash(listOf(id,modified,definition.revision,rule.json()).joinToString("|")).take(24)
    fun summary()=JSONObject().put("id",id).put("name",definition.name).put("lane",definition.lane)
        .put("blocks",definition.blocks.size).put("revision",version).put("kind",rule.kind.name).put("enabled",rule.enabled)
        .put("last",last).put("last_at",lastAt)
    fun json()=JSONObject().put("id",id).put("owner",owner).put("definition",definition.json()).put("rule",rule.json())
        .put("modified",modified).put("last",last).put("lastAt",lastAt)
    companion object {
        fun parse(o:JSONObject)=StoredMacro(o.getString("id"),o.getString("owner"),
            HMacro.parse(o.getJSONObject("definition").toString()),MacroRule.parse(o.getJSONObject("rule")),
            o.getLong("modified"),o.optString("last"),o.optLong("lastAt"))
    }
}

internal class MacroStore private constructor(private val context:Context,private val scheduler:Boolean) {
    private val prefs=context.getSharedPreferences("hmacro-private-v1",Context.MODE_PRIVATE)
    private val signal=MutableStateFlow(0L)
    val revision=signal.asStateFlow()
    private var cached:List<StoredMacro>?=null
    @Synchronized fun all():List<StoredMacro> {
        cached?.let { return it }
        val records=runCatching { JSONArray(prefs.getString("entries","[]")) }.getOrElse { JSONArray() }
        return List(minOf(records.length(),48)) { i -> runCatching { StoredMacro.parse(records.getJSONObject(i)) }.getOrNull() }
            .filterNotNull().also { cached=it }
    }
    fun get(id:String,owner:String?=null):StoredMacro?=all().singleOrNull { it.id==id && (owner==null || it.owner==owner) }

    private fun commit(records:List<StoredMacro>) {
        require(records.size<=48)
        val value=JSONArray(records.map { it.json() }).toString()
        require(value.toByteArray().size<=1024*1024)
        check(prefs.edit().putString("entries",value).commit())
        cached=records
        signal.update { it+1L }
    }
    @Synchronized fun save(definition:HMacro,owner:String,id:String?=null,rule:MacroRule=MacroRule(),revision:String?=null):StoredMacro {
        val before=id?.let { requireNotNull(get(it,owner)) { "该宏已删除或属于其他会话" } }
        require(before==null || before.version==revision) { "版本变化，请重新打开" }
        val next=StoredMacro(before?.id ?: UUID.randomUUID().toString(),owner,definition,rule.validate(),
            maxOf(System.currentTimeMillis(),(before?.modified ?: 0L)+1))
        commit(all().filterNot { it.id==id }+next)
        if(scheduler)TriggerBus.of(context).changed(next,before)
        return next
    }
    @Synchronized fun delete(m:StoredMacro) {
        require(get(m.id)?.version==m.version)
        commit(all().filterNot { it.id==m.id })
        if(scheduler)TriggerBus.of(context).changed(null,m)
    }
    @Synchronized fun status(m:StoredMacro,reason:String) {
        val current=get(m.id)?.takeIf { it.version==m.version } ?: return
        val updated=current.copy(last=reason.take(44),lastAt=System.currentTimeMillis())
        commit(all().map { if(it.id==updated.id)updated else it })
    }
    fun command(sid:String,req:JSONObject):JSONObject {
        require(sid.isNotBlank())
        val op=req.getString("operation")
        val result=JSONObject().put("ok",true)
        if(op=="list")return result.put("macros",JSONArray(all().filter { it.owner==sid }.map { it.summary() }))
        if(op=="import") {
            val macro=HMacro.parse(req.getString("content"))
            return result.put("saved",save(macro,sid).summary())
        }
        val m=get(req.getString("id"),sid) ?: error("当前会话没有这个宏")
        return when(op) {
            "export" -> result.put("content",m.definition.json().toString()).put("macro",m.summary())
            "trigger" -> {
                val rule=MacroRule.parse(req.getJSONObject("rule"))
                // OS-level access is never acquired here. A notification/clipboard rule is enabled in the user's editor.
                val protected=rule.kind==MacroEvent.Clipboard || rule.kind==MacroEvent.Notice
                val applied=if (protected && rule.enabled && m.rule!=rule) rule.copy(enabled=false) else rule
                val saved=save(m.definition,m.owner,m.id,applied,req.getString("revision"))
                result.put("saved",saved.summary()).put("requires_local_enable",applied.enabled!=rule.enabled)
            }
            "delete" -> { require(req.getString("revision")==m.version); delete(m); result }
            else -> error("不支持的宏操作")
        }
    }
    companion object {
        @Volatile private var instance:MacroStore?=null
        fun of(ctx:Context):MacroStore=instance ?: synchronized(this) {
            instance ?: MacroStore(ctx.applicationContext,true).also { instance=it }
        }
        fun isolated(ctx:Context)=MacroStore(ctx,false)
    }
}
