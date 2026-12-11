package app.hoshino.harness.core

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application=Application::class,sdk=[36])
class SquadHomeHistoryTest {
    private fun row(id:String,title:String,archived:Boolean=false)=SessionInfo(id,title,"ws","chat",PermissionTier.ReadOnly,1,2,archived=archived)
    @Test fun oldCacheAndPinsDoNotRevealChildOrHideDirectChatWithSameTitle() {
        val prefs=ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("visibility",0)
        val index=SquadSessionDirectory(prefs,true)
        val rows=listOf(row("private","通用"),row("direct","群聊 · 前端"),row("private2","已归档",true),row("gone","普通"))
        val pins=mapOf("private" to 30L,"direct" to 33L)
        assertTrue(directSessionHistory(rows,index.owned.value,setOf("gone"),pins).isEmpty())
        index.hydrate(mapOf("room" to setOf("private")))
        index.claim("room2","private2")
        val visible=directSessionHistory(rows,index.owned.value,setOf("gone"),pins)
        assertEquals(listOf("direct"),visible.map { it.id });assertEquals(33L,visible.single().pinnedAt)
        val restart=SquadSessionDirectory(prefs,false)
        assertEquals(setOf("private","private2"),restart.owned.value)
        assertEquals(setOf("private"),restart.forRemoval("room",setOf("private","private2","direct","gone"),emptySet()))
        assertTrue(restart.forRemoval("room",setOf("private"),setOf("private")).isEmpty())
        assertTrue(isDirectSession("direct",restart.owned.value,emptySet()))
        assertFalse(isDirectSession("private",restart.owned.value,emptySet()))
        assertFalse(isDirectSession("new",null,emptySet()))
    }
}
