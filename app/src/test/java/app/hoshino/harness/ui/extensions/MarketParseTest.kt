package app.hoshino.harness.ui.extensions

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** m2.29：内核 market 返回值 → 界面模型。 */
class MarketParseTest {
    @Test fun pageAndCards() {
        val p = MarketParse.page(JSONObject("""
            {"title":"测试","total":2,"hiddenWeb":5,"fetchedAt":123,"stale":true,
             "categories":[{"id":"tools","title":"工具","count":3}],
             "plugins":[
               {"name":"dsh-a","title":"甲","description":" 一句话 ","icon":"","author":"me","category":"tools","recommended":"1.0.0","latest":"1.1.0-rc.1","compatible":true,"status":"update","installedVersion":"0.9.0","published":1790000000,"web":false},
               {"name":"dsh-b","title":"","recommended":null,"latest":"2.0.0","compatible":false,"requires":">=0.2.2-rc.1","status":"available","installedVersion":null}
             ],"error":null}
        """.trimIndent()))
        assertEquals(2, p.total); assertEquals(5, p.hiddenWeb); assertTrue(p.stale); assertEquals(123L, p.fetchedAt)
        assertEquals(MarketOption("tools", "工具", 3), p.categories[0])
        val a = p.cards[0]
        assertEquals("一句话", a.description); assertEquals("1.0.0", a.version); assertTrue(a.canInstall); assertEquals("0.9.0", a.installedVersion)
        val b = p.cards[1]
        assertEquals("dsh-b", b.title); assertNull(b.recommended); assertEquals("2.0.0", b.version); assertFalse(b.compatible); assertEquals(">=0.2.2-rc.1", b.requires)
        assertNull(p.error)
    }

    @Test fun sourcesDetailAndInstalled() {
        val s = MarketParse.sources(JSONObject("""{"sources":[{"url":"https://a.org/i.json","title":"A","builtin":true,"count":12,"fetchedAt":5,"error":null},{"url":"https://b.org/i.json","title":"","count":null,"error":"索引读取失败"}]}"""))
        assertEquals(listOf(true, false), s.map { it.builtin }); assertEquals(12, s[0].count); assertNull(s[1].count); assertEquals("https://b.org/i.json", s[1].title)
        val d = MarketParse.detail(JSONObject("""{"name":"x","title":"X","status":"available","keywords":["a","b"],"homepage":"https://x.org","repository":"","sourceTitle":"T","sourceUrl":"https://a.org/i.json",
            "versions":[{"version":"1.0.0","published":1,"prerelease":false,"compatible":null,"engines":null,"source":"npm x@1.0.0"},{"version":"0.9.0","compatible":true,"loose":true,"engines":">=0.2.2-rc.1","source":"npm x@0.9.0"}]}"""))
        assertEquals(listOf("a", "b"), d.keywords); assertNull(d.versions[0].compatible); assertFalse(d.versions[0].loose); assertTrue(d.versions[1].loose); assertEquals("T", d.sourceTitle)
        val i = MarketParse.installed(JSONObject("""{"plugins":[{"name":"@s/x","id":"s-x","title":"X","version":"1.0.0","latest":"1.2.0","update":true,"source":"https://a.org/i.json","installedAt":9}],"updates":1}"""))
        assertEquals("s-x", i[0].id); assertTrue(i[0].update); assertEquals("1.2.0", i[0].latest)
    }

    @Test fun texts() {
        val now = 1_800_000_000_000L
        assertEquals("今天", MarketText.ago(now / 1000 - 100, now))
        assertEquals("3 天前", MarketText.ago(now / 1000 - 3 * 86400, now))
        assertEquals("2 个月前", MarketText.ago(now / 1000 - 65 * 86400, now))
        assertEquals("", MarketText.ago(0, now))
        assertEquals("K", MarketText.monogram("dsh-kanban"))
        assertEquals("看", MarketText.monogram("看板"))
        assertEquals("下载插件包失败" to "· a：HTTP 404", MarketText.splitError("下载插件包失败\n· a：HTTP 404"))
        assertEquals("1.5 MB", MarketText.bytes(1572864))
    }
}
