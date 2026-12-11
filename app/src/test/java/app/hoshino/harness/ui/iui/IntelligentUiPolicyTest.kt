package app.hoshino.harness.ui.iui

import app.hoshino.harness.core.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

internal fun makeCard(type:String,fields:String="",widget:String="",actions:String="[]"):JSONObject=
    JSONObject("""{"v":1,"engine":"native","title":"本地工作板","widgets":[{"id":"panel","type":"$type","title":"卡片内容","items":[{"id":"a","label":"第一项"$fields}]$widget}],"actions":$actions}""")
class IntelligentUiPolicyTest {
    @Test fun formulaRejectsInvalidAndHonorsFiniteMathAndLazyBranch(){
        assertEquals(512.0,SafeFormulaEval.eval("2^3^2")!!,0.0)
        assertEquals(-4.0,SafeFormulaEval.eval("-2^2")!!,0.0)
        assertEquals(1.0,SafeFormulaEval.eval("if(a>=2,sin(pi/2),1/0)",mapOf("a" to 2.0))!!,1e-12)
        assertEquals(3.0,SafeFormulaEval.eval("clamp(floor(8.8),1,3)")!!,0.0)
        listOf("1/0","5^88","abs(1,2)","q.z","sqrt(-1)","5 +", "(".repeat(28)+"2"+")".repeat(28)).forEach{assertNull(it,SafeFormulaEval.eval(it))}
    }
    @Test fun allWidgetFamiliesReallyDecodeAndBadInputFallsBack(){
        val widgets=listOf(
            makeCard("comparison_matrix", ""","cells":["4"]""",""","columns":["数量"]"""),
            makeCard("interactive_calculator",""","min":1,"max":3,"value":2""",""","outputs":[{"label":"价","formula":"a*2"}]"""),
            makeCard("hotspot_diagram",""","x":24,"y":63""",""","paths":["M0 0L12 34"]"""),
            makeCard("action_checklist"),makeCard("timeline_planner",""","start":0,"duration":1"""),
            makeCard("data_chart",""","value":5"""),makeCard("structured_form",""","control":"multi","options":["甲","乙"]"""),
            makeCard("tabbed_explorer"),makeCard("diff_review_card",""","before":"旧","after":"新""""),
            makeCard("kpi_strip",""","value":9"""),makeCard("callout_grid",""","value":"进度""""))
        widgets.forEach{assertTrue(it.toString(),IntelligentUiModels.validate(it))}
        assertFalse(IntelligentUiModels.validate(makeCard("unknown")))
        assertFalse(IntelligentUiModels.validate(makeCard("comparison_matrix",""","cells":["1","2"]""",""","columns":["1"]""")))
        assertFalse(IntelligentUiModels.validate(makeCard("action_checklist").put("widgets",JSONArray())))
        assertFalse(IntelligentUiModels.validate(makeCard("interactive_calculator",""","min":0,"max":1""",""","outputs":[{"label":"拒绝","formula":"a.nope"}]""")))
    }
    @Test fun untrustedActionPayloadCannotExpandToolOrSwitchSession(){
        val tool=makeCard("action_checklist",actions="""[{"id":"status","label":"检查","kind":"request_tool_execution","payload":{"tool":"phone_status"}}]""")
        val c=LiveCard("s","c",tool,JSONObject(),false)
        val raw=LiveSurfaceAction("request_tool_execution","s","c",JSONObject().put("tool","other"),"status")
        assertEquals("phone_status",LiveActionPolicy.resolve(c,raw)?.payload?.getString("tool"))
        assertNull(LiveActionPolicy.resolve(c,raw.copy(sessionId="other")))
        assertNull(LiveActionPolicy.resolve(c,raw.copy(actionId="unbound")))
        assertNull(LiveActionPolicy.resolve(c,raw.copy(kind="send_structured_reply")))
        assertFalse(IntelligentUiModels.validate(makeCard("action_checklist",actions="""[{"id":"status","label":"检查","kind":"request_tool_execution","payload":{"tool":"unlisted"}}]""")))
    }
    @Test fun audioPresetCanOnlyBeOneOfThreePredeclaredReversibleChanges(){
        fun preset(payload:String)=makeCard("action_checklist",actions="""[{"id":"preset","label":"调音","kind":"request_tool_execution","payload":$payload}]""")
        val good=preset("""{"tool":"audio_master_switch_profile","profile":"quiet"}""")
        assertTrue(IntelligentUiModels.validate(good))
        val card=LiveCard("s","c",good,JSONObject(),false)
        val altered=LiveSurfaceAction("request_tool_execution","s","c",JSONObject().put("profile","soft"),"preset")
        assertEquals("quiet",LiveActionPolicy.resolve(card,altered)!!.payload.getString("profile"))
        assertFalse(IntelligentUiModels.validate(preset("""{"tool":"audio_master_switch_profile","profile":"arbitrary"}""")))
        assertFalse(IntelligentUiModels.validate(preset("""{"tool":"audio_master_switch_profile","profile":"flat","extra":true}""")))
    }
    @Test fun formSubmissionRejectsUndeclaredDataAndOutOfRangeValues(){
        val c=LiveCard("s","c",makeCard("structured_form",""","control":"slider","min":0,"max":8"""),JSONObject(),false)
        fun form(v:JSONObject)=LiveActionPolicy.resolve(c,LiveSurfaceAction("send_structured_reply","s","c",JSONObject().put("values",v),"form:panel"))
        assertNotNull(form(JSONObject().put("a",7)));assertNull(form(JSONObject().put("a",9)));assertNull(form(JSONObject().put("a",1).put("other","ignored?")))
    }
    @Test fun sandboxDeniesAmbientResourcesAndPermitsBundledNonceOnly(){
        val csp=MiniSandbox.csp("CoreTestNonce12345678900")
        for(key in listOf("connect","img","frame","object","worker","font","media"))assertTrue(csp.contains(key+"-src 'none'"))
        assertTrue(csp.contains("script-src 'nonce-CoreTestNonce12345678900'"));assertFalse(csp.contains("unsafe-eval"))
        assertFalse(IntelligentUiModels.validate(JSONObject("""{"v":1,"engine":"sandbox_html","title":"x","html":""}""")))
    }
}
