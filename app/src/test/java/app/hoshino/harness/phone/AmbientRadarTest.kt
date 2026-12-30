package app.hoshino.harness.phone
import org.junit.Test
import org.junit.Assert.*
class AmbientRadarTest {
    @Test fun localTransformsDoNotTouchTheNetworkOrRewriteUnrelatedQueryValues() {
        val raw="  项目  名称\n项目 名称\nhttps://example.invalid/a?q=hello&utm_source=sample&n=2#result  "
        val actions=LocalIntents.choices(raw).toMap()
        assertEquals("项目 名称\nhttps://example.invalid/a?q=hello&utm_source=sample&n=2#result",actions["合并重复行"])
        assertTrue(actions.getValue("移除追踪参数").contains("/a?q=hello&n=2#result"))
        assertTrue(LocalIntents.choices("  ").isEmpty())
    }
}
