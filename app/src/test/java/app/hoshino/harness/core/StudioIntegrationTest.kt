package app.hoshino.harness.core

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class StudioIntegrationTest {
    val a=StudioChoice("0a","小满",null,"high")
    val b=StudioChoice("0b","小满同学",null,"off")
    @Test fun ownerMentionNotEmailFilenameLongerAliasOrAmbiguousName(){
        assertEquals(a,studioMention("@小满 帮我归纳",listOf(a,b)))
        assertEquals(b,studioMention("交给 @小满同学，写一段。",listOf(a,b)))
        assertNull(studioMention("test@小满 或 /@小满.txt",listOf(a,b)))
        assertNull(studioMention("@小满同学",listOf(a)))
        assertNull(studioMention("@小满",listOf(a,a.copy(id="other"))))
        assertEquals(a,studioMention("@小满",listOf(a,a.copy(id="other")),selected=a))
    }
    @Test fun proposalLinksAreProviderOpaqueAndNeverTakenFromMarkdown(){
        val id="beta";val key="2cf2bcdf-3484-4c65-81ce-5c273d2ec3fb"
        val entry=JSONObject().put("kind","custom_ai_patch").put("id",id).put("key",key).put("base",3).put("changes",org.json.JSONArray().put(JSONObject().put("field","name")))
        assertEquals("$id:$key",studioProposalReference(entry.toString()))
        assertNull(studioProposalReference("I suggest: "+entry))
        assertNull(studioProposalReference(entry.put("id","a/b").toString()))
    }
    @Test fun attemptCannotInventWireLevelsOrTurnOnUltraOrchestrationInAnIsolatedTrial(){
        val key=ModelRef("local","sample")
        val model=ModelInfo(key.modelId,"本机",8192,4096,false,true,ReasoningEffort.High,reasoningLevels=listOf("low","high"))
        val provider=Provider(key.providerId,"local","",ProviderProtocol.OpenAICompatible,"http://127.0.0.1:8080","",emptyList(),true,listOf(model))
        val q=JSONObject().put("reasoning","ultra")
        val trial=StudioRoute.from(q,listOf(provider),key)
        assertEquals("high",trial.wire);assertEquals(ReasoningEffort.High,trial.local)
        assertEquals(ReasoningEffort.Ultra,StudioRoute.from(q,listOf(provider),key,interactive=true).local)
        assertNull(StudioRoute.from(q.put("reasoning","max"),listOf(provider),key).wire)
        assertThrows(IllegalStateException::class.java){StudioRoute.from(q,listOf(provider.copy(enabled=false)),key)}
    }
}
