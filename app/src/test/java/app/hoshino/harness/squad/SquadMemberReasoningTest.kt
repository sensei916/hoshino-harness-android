package app.hoshino.harness.squad

import app.hoshino.harness.core.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SquadMemberReasoningTest {
    private val generic = ModelInfo("unlisted-local", "自定义", 8192, 4096, false, true, ReasoningEffort.Max)
    private fun provider(protocol:ProviderProtocol,url:String,id:String="custom") =
        Provider(id,"自定义","",protocol,url,"",emptyList(),true,listOf(generic))

    @Test fun declaredKeysHavePriorityAndUnknownsDoNotBecomeGenericMax() {
        val schema = generic.copy(reasoningLevels = listOf(" NONE ","minimal","HIGH","low","xhigh","nonsense","ultra","high"))
        assertEquals(listOf("off","minimal","low","high","xhigh"),SquadReasoning.choices(schema))
        assertEquals(emptyList<String>(),SquadReasoning.choices(schema.copy(reasoning=false)))
        assertEquals(emptyList<String>(),SquadReasoning.choices(generic))
        assertTrue(SquadReasoning.choices(generic.copy(reasoningLevels=listOf("off","none","unknown"))).isEmpty())
        val relay = provider(ProviderProtocol.OpenAICompatible,"https://relay.invalid/v1")
        assertEquals(emptyList<String>(),SquadReasoning.choices(generic.copy(id="o3"),relay))
        assertEquals(emptyList<String>(),SquadReasoning.choices(generic.copy(id="gpt-6.2-astra"),relay))
        assertEquals(listOf("minimal"),SquadReasoning.choices(generic.copy(reasoningLevels=listOf("off","minimal"))))
    }

    @Test fun knownDirectAdaptersMustMatchProtocolHostAndModelAndOverrideAlwaysWins() {
        val google = provider(ProviderProtocol.GeminiNative,"https://generativelanguage.googleapis.com/v1beta","google")
        val gemini = generic.copy(id="gemini-2.5-flash")
        assertEquals(listOf("low","medium","high"),SquadReasoning.choices(gemini,google))
        assertTrue(SquadReasoning.choices(gemini,google.copy(baseUrl="https://generativelanguage.googleapis.com.relay.invalid")).isEmpty())
        assertTrue(SquadReasoning.choices(gemini,google.copy(protocol=ProviderProtocol.OpenAICompatible)).isEmpty())
        assertTrue(SquadReasoning.choices(gemini.copy(reasoning=false),google).isEmpty())
        assertEquals(listOf("low"),SquadReasoning.choices(gemini.copy(reasoningLevels=listOf("low")),google))
        val claude=provider(ProviderProtocol.Anthropic,"https://api.anthropic.com")
        assertEquals(listOf("low"),SquadReasoning.choices(generic.copy(id="claude-sonnet-4-20250514",maxOutput=1500),claude))
        assertTrue(SquadReasoning.choices(generic.copy(id="claude-name-only"),claude).isEmpty())
    }

    @Test fun automaticAdaptsPerTurnWithNoHiddenUpgradeOrPromptStyle() {
        val levels = listOf("minimal","low","medium","high","xhigh","max")
        fun auto(phase:RoundRole, task:String = "你好", files:Int=0) = SquadReasoning.resolve("",levels,phase,task,files).key
        assertEquals("low",auto(RoundRole.Directed))
        assertEquals("medium",auto(RoundRole.Plan))
        assertEquals("high",auto(RoundRole.Critique))
        assertEquals("high",auto(RoundRole.Directed,"比较两个方案"))
        assertEquals("high",auto(RoundRole.Directed,files=2))
        assertEquals("medium",SquadReasoning.resolve("",listOf("low","medium"),RoundRole.Synthesis,"",0).key)
        assertNull(SquadReasoning.resolve("",listOf("max"),RoundRole.Critique,"",0).key)
        assertNull(SquadReasoning.resolve("high",listOf("low","medium"),RoundRole.Plan,"",0).key)
        assertEquals("max",SquadReasoning.resolve("max",levels,RoundRole.Directed,"",0).key)
        assertEquals("minimal",SquadReasoning.resolve("minimal",levels,RoundRole.Plan,"",0).key)
    }

    @Test fun adapterSelectionDistinguishesOmittedOffAndExplicitEvenOnReuse() {
        val selection = JSONObject().put("provider","custom").put("model","unlisted-local")
        SquadEffortDecision("max",false).applyTo(selection)
        assertEquals("max",selection.getString("reasoningEffort"))
        SquadEffortDecision(null,true).applyTo(selection)
        assertFalse(selection.has("reasoningEffort"))
        assertEquals("unlisted-local",selection.getString("model"))
        SquadEffortDecision("off",false).applyTo(selection)
        assertEquals("off",selection.getString("reasoningEffort"))
        assertEquals(ReasoningEffort.Off,SquadEffortDecision(null,true).localLevel)
        assertFalse(SquadReasoning.known("ultra"))
    }

    @Test fun explicitCatalogRefreshReplacesCapabilitiesWithoutChangingUserOverrides() {
        val first = generic.copy(displayName="私有名称",reasoningAuto=true,reasoningLevels=listOf("max"))
        val update = JSONObject().put("reasoningLevels",JSONArray(listOf("low","high")))
        val discovered = refreshedReasoning(first,update)
        val off = first.copy(reasoning=false,reasoningAuto=false,vision=true)
        val list = mergeRefreshedModels(listOf(off),listOf(discovered,generic.copy(id="other")))
        assertEquals(listOf("unlisted-local","other"),list.map { it.id })
        assertEquals(listOf("low","high"),list.first().reasoningLevels)
        assertEquals("私有名称",list.first().displayName)
        assertTrue(list.first().vision)
        assertFalse(list.first().reasoning) // keep the user's explicit switch
        assertEquals(first,refreshedReasoning(first,JSONObject()))
        val explicitEmpty = refreshedReasoning(first,JSONObject().put("reasoningLevels",JSONArray()))
        assertFalse(explicitEmpty.reasoning)
        assertTrue(explicitEmpty.reasoningLevels.isEmpty())
    }
}
