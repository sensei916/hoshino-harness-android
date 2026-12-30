package app.hoshino.harness.core

import org.json.JSONArray
import org.json.JSONObject

internal fun JSONArray.objects(): List<JSONObject> = (0 until length()).map { getJSONObject(it) }
internal fun JSONArray.strings(): List<String> = (0 until length()).map { getString(it) }
internal fun JSONObject.objects(key: String): List<JSONObject> = optJSONArray(key)?.objects().orEmpty()
internal fun JSONObject.text(key: String, default: String=""): String = if(isNull(key))default else optString(key,default)

data class LiveSurfaceAction(val kind:String,val sessionId:String,val callId:String,val payload:JSONObject,val actionId:String="")
data class LiveCard(val sessionId:String,val callId:String,val spec:JSONObject,val state:JSONObject,val pinned:Boolean, val pinOffered:Boolean=false)
data class LiveSurfaceKey(val sessionId:String,val callId:String,val title:String)

/** Kotlin boundary independently checks model data before either renderer or broker receives it. */
object IntelligentUiModels {
    val id = Regex("[a-zA-Z][a-zA-Z0-9_-]{0,47}")
    private val refId=Regex("[a-zA-Z0-9_-]{1,96}")
    val types=setOf("comparison_matrix","interactive_calculator","hotspot_diagram","action_checklist","timeline_planner","data_chart","structured_form","tabbed_explorer","diff_review_card","kpi_strip","callout_grid")+MicroAppSchema.types
    val toolNames=setOf("phone_status","audio_master_status")
    fun validToolPayload(p:JSONObject):Boolean = when (p.opt("tool")){
        "audio_master_switch_profile" -> p.length()==2 && p.opt("profile") in setOf("flat","quiet","soft")
        in toolNames -> p.length()==1
        else -> false
    }
    fun validRef(value:String)=value.length in 1..256 && value.none{it.code<32}
    private fun JSONObject.keysOnly(keys:String){require(keys().asSequence().all{it in keys.split(' ')})}
    private fun JSONObject.string(key:String,max:Int,blank:Boolean=false):String=(get(key) as String).also{require(it.length<=max&&(blank||it.isNotBlank()))}
    private fun JSONObject.optText(key:String,max:Int){if(has(key))string(key,max,true)}
    private fun number(x:Any?,min:Double=-1e12,max:Double=1e12):Double=(x as Number).toDouble().also{require(it.isFinite()&&it in min..max)}
    private fun JSONObject.bounds(){val lo=number(get("min"));val hi=number(get("max"));require(lo<hi);if(has("value"))number(get("value"),lo,hi);if(has("step"))number(get("step"),1e-9,hi-lo)}
    private fun checkArray(a:JSONArray,min:Int,max:Int):JSONArray=a.also{require(it.length() in min..max)}
    fun validate(spec:JSONObject):Boolean=runCatching{
        require(spec.toString().toByteArray().size<=49152 && spec.opt("v")==1)
        spec.string("title",120);spec.optText("fallback",3200)
        val actions=spec.optJSONArray("actions")?.let{checkArray(it,0,8).objects()}.orEmpty()
        if(spec.has("actions"))require(spec.opt("actions") is JSONArray)
        require(actions.map{it.string("id",48)}.toSet().size==actions.size)
        actions.forEach{x->
            x.keysOnly("id label kind payload");require(id.matches(x.string("id",48)));x.string("label",96)
            val p=if(x.has("payload"))x.getJSONObject("payload") else JSONObject()
            require(p.length()<=16 && p.toString().toByteArray().size<=4096)
            when(x.string("kind",32)){
                "request_tool_execution"->require(validToolPayload(p))
                "propose_custom_ai_patch"->{p.keysOnly("profileId proposalId");require(refId.matches(p.string("profileId",96))&&refId.matches(p.string("proposalId",96)))}
                "local_compute"->{p.keysOnly("key value");if(p.has("key"))require(id.matches(p.string("key",48)))}
                "send_structured_reply"->Unit
                else->error("不支持的动作")
            }
        }
        when(spec.string("engine",20)){
            "sandbox_html"->{spec.keysOnly("v engine title fallback html actions");spec.string("html",32768)}
            "native"->{
                spec.keysOnly("v engine title fallback layout widgets actions");require(spec.text("layout","stack") in setOf("stack","grid"))
                val widgets=checkArray(spec.getJSONArray("widgets"),1,12).objects()
                require(widgets.map{it.string("id",48)}.toSet().size==widgets.size)
                widgets.forEach{w->
                    require(id.matches(w.string("id",48)));w.string("title",120);val type=w.string("type",32);require(type in types)
                    val items=checkArray(w.getJSONArray("items"),1,32).objects();require(items.map{it.string("id",48)}.toSet().size==items.size)
                    if(type=="single_choice")require(items.count{it.optBoolean("value")}<=1)
                    val extra=when(type){"comparison_matrix"->"columns";"hotspot_diagram"->"paths";"data_chart"->"chart";"interactive_calculator"->"outputs";else->""}
                    w.keysOnly("id title type items "+extra)
                    val cols=if(type=="comparison_matrix")checkArray(w.getJSONArray("columns"),1,12).also{a->a.strings().forEach{require(it.isNotBlank()&&it.length<=80)}}.length() else 0
                    if(type=="data_chart")require(w.text("chart","line") in setOf("line","bar","radar","ring"))
                    if(type=="hotspot_diagram"&&w.has("paths"))checkArray(w.getJSONArray("paths"),0,24).strings().forEach{
                        require(it.length<=1400&&Regex("[Mm][MmZzLlHhVvCcSsQqTtAa0-9.+, eE\\-\\s]*").matches(it))
                    }
                    items.forEach{x->
                        require(id.matches(x.string("id",48)));x.string("label",120);x.optText("detail",1800)
                        var itemExtra=""
                        when(type){
                            in MicroAppSchema.types -> itemExtra=MicroAppSchema.fields(type,x)
                            "comparison_matrix"->{itemExtra="cells";checkArray(x.getJSONArray("cells"),cols,cols).strings().forEach{require(it.length<=400)}}
                            "interactive_calculator"->{itemExtra="control min max step value options";require(x.text("control","slider") in setOf("slider","stepper","select"));x.bounds();if(x.text("control")=="select"){val options=checkArray(x.getJSONArray("options"),1,16);val choices=(0 until options.length()).map{number(options.get(it),x.getDouble("min"),x.getDouble("max"))};if(x.has("value"))require(x.getDouble("value") in choices)}else require(!x.has("options"))}
                            "hotspot_diagram"->{itemExtra="x y";number(x.get("x"),0.0,100.0);number(x.get("y"),0.0,100.0)}
                            "timeline_planner"->{itemExtra="start duration lane";number(x.get("start"),0.0,1e8);number(x.get("duration"),1e-6,1e8);if(x.has("lane"))x.string("lane",60)}
                            "data_chart"->{itemExtra="value unit";number(x.get("value"),if(w.text("chart")=="ring")0.0 else -1e12);x.optText("unit",25)}
                            "structured_form"->{itemExtra="control options min max step value";when(x.string("control",15)){
                                "slider"->x.bounds();"text"->x.optText("value",1000);"toggle"->if(x.has("value"))require(x.get("value") is Boolean)
                                "single","multi"->{val choices=checkArray(x.getJSONArray("options"),1,16).strings();require(choices.all{it.isNotBlank()&&it.length<=100}&&choices.distinct().size==choices.size)
                                    if(x.has("value")){if(x.text("control")=="single")require(x.string("value",100) in choices)else checkArray(x.getJSONArray("value"),0,16).strings().forEach{require(it in choices)}}}
                                else->error("字段类型")
                            }}
                            "diff_review_card"->{itemExtra="before after";x.string("before",1600,true);x.string("after",1600,true)}
                            "kpi_strip","callout_grid"->{itemExtra="value unit";if(x.has("value")){if(x.opt("value") is Number)number(x.get("value"))else x.string("value",300,true)};x.optText("unit",25)}
                        }
                        x.keysOnly("id label detail "+itemExtra)
                    }
                    if(type=="interactive_calculator"){
                        val vars=items.associate{it.getString("id") to it.optDouble("value",it.getDouble("min"))}
                        checkArray(w.getJSONArray("outputs"),1,8).objects().forEach{o->o.keysOnly("label formula unit");o.string("label",80);o.optText("unit",25);require(SafeFormulaEval.eval(o.string("formula",256),vars)!=null)}
                    }
                }
            }
            else->error("引擎")
        }
        true
    }.getOrDefault(false)
}
