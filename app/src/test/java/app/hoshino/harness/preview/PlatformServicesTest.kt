package app.hoshino.harness.preview

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickMultipleVisualMedia
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.test.core.app.ApplicationProvider
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [29, 36])
class PlatformServicesTest {
    @Test fun systemPhotoPickerAndDocumentFallbackKeepTheResultContract() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val request = PickVisualMediaRequest(PickVisualMedia.ImageOnly)
        val pick = PickVisualMedia()
        val one = pick.createIntent(context, request)
        val many = PickMultipleVisualMedia(3).createIntent(context, request)
        assertEquals("image/*", one.type)
        if (Build.VERSION.SDK_INT >= 33) {
            assertEquals(MediaStore.ACTION_PICK_IMAGES, one.action)
            assertEquals(MediaStore.ACTION_PICK_IMAGES, many.action)
            assertEquals(3, many.getIntExtra(MediaStore.EXTRA_PICK_IMAGES_MAX, 0))
        } else {
            assertEquals(Intent.ACTION_OPEN_DOCUMENT, one.action)
            assertEquals(Intent.ACTION_OPEN_DOCUMENT, many.action)
            assertTrue(many.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE, false))
        }
        val uri = Uri.parse("content://media/external/images/media/1")
        val result = Intent().setData(uri)
        assertEquals(uri, pick.parseResult(Activity.RESULT_OK, result))
        assertNull(pick.parseResult(Activity.RESULT_CANCELED, result))
    }

    @Test fun clientStillLoadsTlsDefaultsAndPerformsALoopbackRequest() {
        val client = OkHttpClient.Builder().build()
        assertTrue(client.connectionSpecs.any { it.isTls })
        assertTrue(client.sslSocketFactory.defaultCipherSuites.isNotEmpty())
        MockWebServer().use { local ->
            local.enqueue(MockResponse().setBody("local-only"))
            local.start(java.net.InetAddress.getByName("127.0.0.1"), 0)
            val request = Request.Builder().url(local.url("/platform-check")).build()
            client.newCall(request).execute().use {
                assertTrue(it.isSuccessful)
                assertEquals("local-only", it.body!!.string())
            }
            assertEquals("/platform-check", local.takeRequest().path)
        }
        client.connectionPool.evictAll()
        client.dispatcher.executorService.shutdown()
    }
}
