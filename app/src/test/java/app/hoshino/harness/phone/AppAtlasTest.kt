package app.hoshino.harness.phone

import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import androidx.test.core.app.ApplicationProvider
import app.hoshino.harness.preview.PreviewApplication
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.*

@RunWith(RobolectricTestRunner::class)
@Config(application=PreviewApplication::class,sdk=[36])
class AppAtlasTest {
    private val r=AtlasEntry("example.atlas",44,"地图","example.atlas.PublicPage","deeplink",Intent.ACTION_VIEW,
        "https","demo.example","/place",launchable=true)

    @Test fun databaseSearchRefreshAndRevocation() {
        AppAtlas.isolated(ApplicationProvider.getApplicationContext()).use { db ->
            db.replace(r.pkg,44,listOf(r,r.copy(kind="activity",action="",launchable=false)))
            assertEquals(r,db.lookup(r.id))
            assertEquals(listOf(r),db.search("地图","deeplink"))
            assertTrue(db.search("x' OR 1=1 --").isEmpty())
            assertEquals(2,db.search("EXAMPLE.ATLAS").size)
            assertTrue(db.search("地图",pkg="org.unrelated").isEmpty())
            val changed=r.copy(updated=55)
            assertNotEquals(r.id,changed.id)
            assertTrue(runCatching { db.replace(r.pkg,55,listOf(r)) }.isFailure)
            assertEquals(r,db.lookup(r.id))
            db.replace(r.pkg,55,listOf(changed))
            assertNull(db.lookup(r.id))
            assertEquals(changed,db.lookup(changed.id))
            db.replace(r.pkg,null,emptyList())
            assertNull(db.lookup(changed.id))
        }
    }
    @Test fun publicEntrypointsNoSecretsOrUntrustedComponents() {
        val activity=ActivityInfo().apply { enabled=true;exported=true;applicationInfo=ApplicationInfo().apply { enabled=true } }
        assertTrue(AtlasSource.visible(activity))
        activity.permission="org.example.SPECIAL"
        assertFalse(AtlasSource.visible(activity))
        activity.permission=null
        activity.exported=false
        assertFalse(AtlasSource.visible(activity))
        assertTrue(AtlasLaunch.accepts(r,"https://demo.example/place/today"))
        for(url in listOf("file:///tmp/example","content://demo.example/","javascript:0","intent://demo.example/",
               "https://demo.example.net/","https://user@demo.example/","https://demo.example:9000/",
               "https://demo.example/a/../redirect","https://demo.example/a%2f%2f","https://demo.example/a?b=c",
               "https://demo.example/#section","https://demo.example//unsafe","https://demo.example/%0a")) {
            assertFalse(url,AtlasLaunch.accepts(r,url))
        }
        val noHost=r.copy(host="")
        assertFalse(AtlasLaunch.accepts(noHost,"https://demo.example/place"))
        assertEquals(4,AtlasLaunch(r,"https://demo.example/place").launch(ApplicationProvider.getApplicationContext(),0))
        assertFalse(r.json().has("url"))
        assertFalse(AtlasLaunch(r,"https://demo.example/place").toString().contains("place"))
        val fake=PhoneStep.parse(org.json.JSONObject().put("action","open_app").put("app",r.pkg).put("atlas",r.id))
        assertNull(fake.atlas)
    }
    @Test fun hostWarmLookupBudgetNotApplicationLaunch() {
        AppAtlas.isolated(ApplicationProvider.getApplicationContext()).use { store ->
            val items=List(512){r.copy(name=r.name+it)}
            store.replace(r.pkg,r.updated,items)
            val query=List(110) {
                val user=items[(it*37)%512]
                val t=System.nanoTime()
                assertEquals(user,store.lookup(user.id))
                (System.nanoTime()-t)/1e6
            }.drop(10).sorted()
            println("ATLAS_LOOKUP_HOST index=512 samples=100 p50="+query[49]+" p95="+query[94]+" androidLaunch=false")
        }
    }
}
