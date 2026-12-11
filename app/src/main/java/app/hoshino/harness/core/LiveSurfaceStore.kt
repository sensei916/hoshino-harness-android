package app.hoshino.harness.core

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

/** App-private sidecars, separate from the engine's event log. Only opaque digest filenames. */
object LiveSurfaceStore {
    private const val INDEX="iui-index-v1"
    private const val LIMIT=500
    private val rev=MutableStateFlow(0L)
    val revision=rev.asStateFlow()
    private fun bump(){rev.value=rev.value+1}
    private fun token(s:String)=MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
    private fun key(s:String,c:String)=token(s+"\u0000"+c)
    private fun prefs(ctx:Context,s:String,c:String)=ctx.getSharedPreferences("iui-"+key(s,c),Context.MODE_PRIVATE)
    private fun index(ctx:Context)=ctx.getSharedPreferences(INDEX,Context.MODE_PRIVATE)
    private fun sameId(s:String,c:String){require(IntelligentUiModels.validRef(s)&&IntelligentUiModels.validRef(c))}
    /** Called exclusively by authenticated loopback bridge after owner resolved the live engine session/tool call. */
    @Synchronized fun handle(ctx:Context,request:JSONObject):JSONObject{
        val s=request.getString("sessionId");val c=request.getString("callId");sameId(s,c)
        val turn=request.getLong("turn");val seq=request.getLong("seq");require(turn>=0&&seq>=0)
        return when(request.getString("op")){
            "render"->{
                val spec=request.getJSONObject("spec")
                require(IntelligentUiModels.validate(spec)){"交互卡片格式不受支持"}
                val p=prefs(ctx,s,c);val raw=spec.toString();val existing=p.getString("spec",null)
                if(p.getBoolean("ambiguous",false)||existing!=null && (p.getLong("turn",-1)!=turn||p.getLong("seq",-1)!=seq||JSONObject(existing).toString()!=raw)){
                    p.edit().putBoolean("ambiguous",true).remove("pinned").apply();bump();error("重复的工具标识无法用于交互")
                }
                val k=key(s,c);val catalog=index(ctx)
                require(catalog.contains(k)||catalog.all.size<LIMIT){"本机卡片已满，请先清理旧会话"}
                val summary=JSONObject().put("s",s).put("c",c).put("title",spec.getString("title"))
                if(existing==null)check(p.edit().putString("spec",raw).putLong("turn",turn).putLong("seq",seq).commit())
                if(!catalog.contains(k))check(catalog.edit().putString(k,summary.toString()).commit())
                bump();JSONObject().put("rendered",true).put("callId",c)
            }
            "offerPin"->{val source=request.getString("sourceCallId");sameId(s,source);require(index(ctx).contains(key(s,source)))
                // Only marks an offer. The model cannot pin, execute, submit or overwrite data.
                prefs(ctx,s,source).edit().putBoolean("offered",true).apply();bump();JSONObject().put("offered",true).put("pinned",false)}
            else->error("未知的交互请求")
        }
    }
    @Synchronized fun read(ctx:Context,s:String,c:String):LiveCard?=runCatching{
        sameId(s,c);if(!index(ctx).contains(key(s,c)))return null
        val p=prefs(ctx,s,c);if(p.getBoolean("ambiguous",false))return null;val spec=JSONObject(p.getString("spec",null)?:return null)
        if(!IntelligentUiModels.validate(spec))return null
        LiveCard(s,c,spec,JSONObject(p.getString("state","{}")?:"{}"),p.getBoolean("pinned",false),p.getBoolean("offered",false))
    }.getOrNull()
    @Synchronized fun saveState(ctx:Context,s:String,c:String,state:JSONObject):Boolean{
        if(!index(ctx).contains(key(s,c)))return false
        val raw=state.toString();if(raw.toByteArray().size>32768||state.length()>160)return false
        // apply updates the in-memory view immediately; Android coalesces pending writes asynchronously.
        val p=prefs(ctx,s,c);if(p.getBoolean("ambiguous",false))return false;p.edit().putString("state",raw).apply();return true
    }
    @Synchronized fun pin(ctx:Context,s:String,c:String,pinned:Boolean):Boolean{
        if(!index(ctx).contains(key(s,c)))return false
        val p=prefs(ctx,s,c);if(p.getBoolean("ambiguous",false))return false;p.edit().putBoolean("pinned",pinned).remove("offered").apply();bump();return true
    }
    @Synchronized fun pins(ctx:Context):List<LiveSurfaceKey> = index(ctx).all.values.mapNotNull{
        runCatching{val v=JSONObject(it as String);val s=v.getString("s");val c=v.getString("c")
            if(prefs(ctx,s,c).getBoolean("pinned",false))LiveSurfaceKey(s,c,v.getString("title"))else null}.getOrNull()
    }.sortedBy{it.title}
    @Synchronized fun clearSession(ctx:Context,sessionId:String){
        val i=index(ctx);val edit=i.edit();var changed=false
        i.all.forEach{(key,v)->runCatching{val o=JSONObject(v as String);if(o.getString("s")==sessionId){edit.remove(key);ctx.deleteSharedPreferences("iui-"+key);changed=true}}}
        if(changed){edit.apply();bump()}
    }
    /** Resolve at the point of use, not from caller-supplied tool or destination data. */
    @Synchronized fun resolve(ctx:Context,a:LiveSurfaceAction):LiveSurfaceAction? {
        val card=read(ctx,a.sessionId,a.callId)?:return null
        return LiveActionPolicy.resolve(card,a)
    }
}

object LiveActionPolicy {
    fun resolve(card:LiveCard,a:LiveSurfaceAction):LiveSurfaceAction? = runCatching{
        require(a.sessionId==card.sessionId&&a.callId==card.callId)
        require(a.payload.toString().toByteArray().size<=8192)
        if(a.actionId.startsWith("form:")){
            require(a.kind=="send_structured_reply")
            val wid=a.actionId.removePrefix("form:")
            val w=card.spec.objects("widgets").single{it.text("id")==wid && it.text("type")=="structured_form"}
            val values=a.payload.getJSONObject("values")
            val fields=w.objects("items");require(values.keys().asSequence().toSet()==fields.map{it.getString("id")}.toSet())
            fields.forEach{f->val v=values.get(f.getString("id"));when(f.text("control")){
                "text"->require(v is String&&v.length<=1000)
                "toggle"->require(v is Boolean)
                "single"->require(v is String&&v in f.getJSONArray("options").strings())
                "multi"->require(v is JSONArray&&v.length()<=16&&v.strings().all{it in f.getJSONArray("options").strings()})
                "slider"->require(v is Number&&v.toDouble().isFinite()&&v.toDouble() in f.getDouble("min")..f.getDouble("max"))
                else->error("未知字段")
            }}
            return@runCatching a.copy(payload=JSONObject().put("form",wid).put("values",JSONObject(values.toString())))
        }
        val declared=card.spec.objects("actions").single{it.getString("id")==a.actionId && it.getString("kind")==a.kind}
        val fixed=JSONObject((declared.optJSONObject("payload")?:JSONObject()).toString())
        when(a.kind){
            "request_tool_execution"->{require(IntelligentUiModels.validToolPayload(fixed));a.copy(payload=fixed)}
            "propose_custom_ai_patch"->{require(fixed.length()==2&&fixed.has("profileId")&&fixed.has("proposalId"));a.copy(payload=fixed)}
            "send_structured_reply"->{if(a.payload.has("input")){val v=a.payload.get("input");require(v.toString().toByteArray().size<=4096);fixed.put("input",v)};a.copy(payload=fixed)}
            "local_compute"->a.copy(payload=fixed)
            else->error("未知动作")
        }
    }.getOrNull()
}
