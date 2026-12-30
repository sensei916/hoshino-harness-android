package app.hoshino.harness.phone

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.security.MessageDigest
import java.util.Base64
import org.json.JSONArray
import org.json.JSONObject

/** Portable local programs. No URLs, user text, code, trigger authorization or approval settings. */
internal data class HMacro(val name:String,val lane:Int,val blocks:List<MacroBlock>) {
    val revision:String get()=HybridLocator.hash(json().toString()).take(24)
    fun json()=JSONObject().put("format",FORMAT).put("name",name).put("lane",lane)
        .put("blocks",JSONArray(blocks.map { it.json() }))
    companion object {
        const val FORMAT="hoshino.hmacro/1"
        const val END="@end"
        const val FAIL="@fail"
        const val MAX_BYTES=65536
        private val namePattern=Regex("[A-Za-z][A-Za-z0-9_-]{0,23}")
        private val portable=setOf("tap","long_press","scroll","swipe","back","open_app","wait")
        private val fields=mapOf("tap" to setOf("resource_id","target","x","y"),
            "long_press" to setOf("resource_id","target","x","y","duration_ms"),
            "scroll" to setOf("direction"),"swipe" to setOf("x","y","x2","y2","duration_ms"),
            "back" to emptySet(),"open_app" to setOf("app"),"wait" to emptySet())
        private val conditionKeys=setOf("text","gone","app","resource_id")
        fun parse(raw:String):HMacro {
            require(raw.toByteArray().size in 1..MAX_BYTES) { "宏文件须在 64 KiB 内" }
            val parser=org.json.JSONTokener(raw)
            val o=parser.nextValue() as? JSONObject ?: error("无效的宏")
            require(parser.nextClean() == '\u0000')
            o.only("format","name","lane","blocks")
            require(o.getString("format")==FORMAT)
            val name=o.word("name",64)
            val lane=o.number("lane",1,3)
            val list=o.getJSONArray("blocks")
            require(list.length() in 1..24)
            val ids=List(list.length()) { list.getJSONObject(it).word("id",24) }
            require(ids.toSet().size==ids.size && ids.all { it.matches(namePattern) })
            var steps=0
            val blocks=ids.mapIndexed { i,id ->
                val block=list.getJSONObject(i)
                fun jump(key:String,default:String?=null):String {
                    val s=if(block.has(key))block.word(key,24) else requireNotNull(default)
                    require(s==END || s==FAIL || ids.indexOf(s)>i) { "分支只能跳往后面的步骤或结束" }
                    return s
                }
                val next=ids.getOrNull(i+1) ?: END
                when {
                    block.has("steps") -> {
                        block.only("id","steps","next")
                        val array=block.getJSONArray("steps")
                        require(array.length() in 1..20)
                        steps+=array.length()
                        require(steps<=60)
                        val actions=List(array.length()) { j -> validateStep(array.getJSONObject(j)) }
                        MacroBlock(id,actions,null,jump("next",next),FAIL,false)
                    }
                    block.has("assert") -> {
                        block.only("id","assert","next")
                        MacroBlock(id,emptyList(),condition(block.getJSONObject("assert")),jump("next",next),FAIL,false)
                    }
                    else -> {
                        block.only("id","when","then","else")
                        MacroBlock(id,emptyList(),condition(block.getJSONObject("when")),jump("then"),jump("else"),true)
                    }
                }
            }
            val reached=mutableSetOf(ids.first())
            for (block in blocks) {
                require(block.id in reached) { "存在不可达的步骤" }
                reached.add(block.yes);reached.add(block.no)
            }
            return HMacro(name,lane,blocks)
        }

        private fun condition(o:JSONObject):MacroCondition {
            val key=o.keys().asSequence().toList().single()
            require(key in conditionKeys)
            return MacroCondition(key,o.word(key,200))
        }
        private fun validateStep(o:JSONObject):String {
            val action=o.word("action",16)
            require(action in portable) { "可移植宏只保存导航、定位和等待，不保存键入内容" }
            val keys=fields.getValue(action)+setOf("action","expect")
            require(o.keys().asSequence().all { it in keys })
            for(k in listOf("x","y","x2","y2")) if(o.has(k)) o.number(k,0,999)
            for(k in listOf("target","app","direction","resource_id")) if(o.has(k)) o.word(k,200)
            if(o.has("duration_ms")) o.number("duration_ms",50,5000)
            if(action=="tap" || action=="long_press") {
                require(o.has("x")==o.has("y"))
                require(listOf("target","resource_id","x").count { o.has(it) }==1)
            }
            if(o.has("expect")) {
                val e=o.getJSONObject("expect")
                e.only("text","gone","app","quiet","timeout_ms")
                listOf("text","gone","app").filter { e.has(it) }.forEach { e.word(it,200) }
                if(e.has("quiet")) require(e.get("quiet") is Boolean)
                if(e.has("timeout_ms"))e.number("timeout_ms",500,15000)
                require(Expectation.parse(e)!=null)
            }
            PhoneStep.parse(o)
            return o.toString()
        }
        private fun JSONObject.only(vararg names:String)=require(keys().asSequence().all { it in names })
        private fun JSONObject.word(key:String,n:Int):String {
            val value=get(key) as? String ?: error("必须是文本")
            require(value.isNotBlank() && value.length<=n && value.none { it.isISOControl() })
            return value
        }
        private fun JSONObject.number(key:String,lo:Int,hi:Int):Int {
            val n=(get(key) as? Number)?.toDouble() ?: error("需要数字")
            require(n%1.0==0.0 && n>=lo && n<=hi)
            return n.toInt()
        }
    }
}

internal data class MacroCondition(val key:String,val value:String) {
    fun json()=JSONObject().put(key,value)
    fun test(s:ScreenSnapshot):Boolean? {
        if (s.secure || s.packageName.isNullOrBlank()) return null
        if (key=="app") return value==s.packageName
        if (s.elements.isEmpty() || s.elements.all { it.password || it.hint }) return null
        val labels=s.elements.filterNot { it.password || it.hint }
        return when (key) {
            "text" -> labels.any { it.name.trim()==value }
            "gone" -> labels.none { it.name.trim()==value }
            "resource_id" -> labels.any { it.resourceId==value || it.exactResourceId==value }
            else -> null
        }
    }
}

internal data class MacroBlock(val id:String,val steps:List<String>,val condition:MacroCondition?,val yes:String,val no:String,val branch:Boolean) {
    fun json():JSONObject {
        val o=JSONObject().put("id",id)
        if (condition==null) return o.put("steps",JSONArray(steps.map { JSONObject(it) })).put("next",yes)
        return if(branch) o.put("when",condition.json()).put("then",yes).put("else",no)
            else o.put("assert",condition.json()).put("next",yes)
    }

    /** Wire-compatible with the Node H4M1 compiler. Decode again at the Android execution boundary. */
    fun program():String {
        require(steps.size in 1..20)
        val out=ByteArrayOutputStream()
        DataOutputStream(out).use { stream ->
            stream.writeInt(0x48344d01);stream.writeByte(steps.size)
            for (line in steps) {
                val json=JSONObject(line)
                val op=MacroVm.opcode(json.remove("action").toString())
                val bytes=json.toString().toByteArray()
                require(bytes.size in 2..8192)
                stream.writeByte(op);stream.writeShort(bytes.size);stream.write(bytes)
            }
        }
        val bytes=out.toByteArray()
        return Base64.getEncoder().encodeToString(bytes+MessageDigest.getInstance("SHA-256").digest(bytes))
    }
}

internal object MacroInterpreter {
    suspend fun run(macro:HMacro, active:()->Boolean, read:suspend ()->ScreenSnapshot,
                    perform:suspend (String)->JSONObject):JSONObject {
        var pc=macro.blocks.first().id
        val trace=JSONArray()
        var count=0
        fun done(ok:Boolean,code:String)=JSONObject().put("ok",ok).put("completed",ok).put("reason",code)
            .put("lane",macro.lane).put("steps",count).put("visited",trace).put("model_calls_in_vm",0)
        repeat(macro.blocks.size) {
            if(!active()) return done(false,"stopped")
            if(pc==HMacro.END) return done(true,"done")
            if(pc==HMacro.FAIL) return done(false,"assertion_failed")
            val node=macro.blocks.firstOrNull { it.id==pc } ?: return done(false,"invalid_block")
            trace.put(pc)
            pc=if(node.condition==null) {
                val result=perform(node.program())
                count+=result.optJSONArray("results")?.length() ?: 0
                if(!result.optBoolean("completed")) return done(false,when {
                    result.has("pending") -> "needs_approval"
                    result.optString("reason")=="stopped" -> "stopped"
                    else -> "step_failed"
                })
                node.yes
            } else {
                val matched=node.condition.test(read()) ?: return done(false,"unknown_screen")
                if(!active())return done(false,"stopped")
                if(matched)node.yes else node.no
            }
        }
        return done(pc==HMacro.END,if(pc==HMacro.END)"done" else "assertion_failed")
    }
}
