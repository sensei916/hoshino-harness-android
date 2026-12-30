package app.hoshino.harness.phone

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class MacroFormatTest {
    private val sample="""{"format":"hoshino.hmacro/1","name":"日程","lane":2,"blocks":[
        {"id":"open","steps":[{"action":"open_app","app":"示例"}]},
        {"id":"check","assert":{"app":"org.example"}},
        {"id":"choose","when":{"text":"工作"},"then":"tab","else":"@end"},
        {"id":"tab","steps":[{"action":"tap","target":"工作"}]}
    ]}"""
    private val view=ScreenSnapshot("v1","org.example",300,600,listOf(UiElement("a","Button","工作",listOf(1,1,6,6))))
    private val success=JSONObject().put("completed",true).put("results",JSONArray().put(JSONObject()))
    @Test fun forwardBranchesUseRealBytecodeAndStopEarly()=runBlocking {
        val macro=HMacro.parse(sample)
        val restored=HMacro.parse(macro.json().toString())
        assertEquals(macro,restored)
        assertEquals(macro.revision,restored.revision)
        val seen=mutableListOf<StepKind>()
        val result=MacroInterpreter.run(restored,{true},{view}) { program ->
            seen+=MacroVm.decode(program).single().kind
            success
        }
        assertEquals(listOf(StepKind.open_app,StepKind.tap),seen)
        assertTrue(result.getBoolean("completed"))
        assertEquals(0,result.getInt("model_calls_in_vm"))
        for((v,why) in listOf(view.copy(packageName="other") to "assertion_failed",view.copy(secure=true) to "unknown_screen",
            view.copy(elements=emptyList()) to "unknown_screen",view.copy(elements=listOf(view.elements[0].copy(name="空"))) to "done")) {
            val r=MacroInterpreter.run(macro,{true},{v}) { success }
            assertEquals(why,r.optString("reason"))
            assertEquals(1,r.getInt("steps"))
        }
        val stop=MacroInterpreter.run(macro,{false},{error("no read")}) { error("unexpected step") }
        assertEquals("stopped",stop.getString("reason"))
        val pending=MacroInterpreter.run(macro,{true},{view}) { JSONObject().put("pending",true) }
        assertEquals("needs_approval",pending.getString("reason"))
        Unit
    }
    @Test fun neverDeserializeAnExecutableOrTriggerOrPlaintextTyping() {
        val mutations=listOf(sample+" junk",sample.replace("hoshino.hmacro/1","other"),sample.replace("\"lane\":2","\"lane\":0"),
            sample.replace("\"app\":\"示例\"","\"app\":\"示例\",\"no_approval\":true"),
            sample.replace("\"action\":\"open_app\",\"app\":\"示例\"","\"action\":\"type\",\"text\":\"demo\""),
            sample.replace("\"then\":\"tab\"","\"then\":\"open\""),
            sample.replace("\"id\":\"tab\"","\"id\":\"open\""),
            sample.replace("\"name\":","\"trigger\":{},\"name\":"),
            sample.replace("\"target\":\"工作\"","\"x\":-4,\"y\":13"),
            sample.replace("\"text\":\"工作\"","\"script\":\"launch\""))
        for(w in mutations)assertTrue(runCatching{ HMacro.parse(w) }.isFailure)
    }
}
