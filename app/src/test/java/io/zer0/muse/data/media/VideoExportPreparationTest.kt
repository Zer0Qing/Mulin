package io.zer0.muse.data.media

import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import io.zer0.muse.ui.common.SsrfGuard
import java.io.File
import java.net.InetAddress
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody
import okio.Buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class VideoExportPreparationTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test
    fun anIncompleteDownloadCannotBecomeTheSourceForARetry() = runTest {
        val cache = temporary.newFolder()
        val context = object : ContextWrapper(ApplicationProvider.getApplicationContext<Context>()) {
            override fun getCacheDir(): File = cache
        }
        val bytes = byteArrayOf(1, 2, 3, 4)
        val requests = AtomicInteger()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val received = if (requests.incrementAndGet() == 1) bytes.copyOf(2) else bytes
            val body = object : ResponseBody() {
                private val buffer = Buffer().write(received)
                override fun contentType(): MediaType? = null
                override fun contentLength(): Long = bytes.size.toLong()
                override fun source() = buffer
            }
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(body)
                .build()
        }.build()
        val storage = MediaAssetStorage(context, client)
        val source = Uri.parse("https://video-fixture.example/sample.mp4")
        SsrfGuard.setResolverForTest { arrayOf(InetAddress.getByAddress(byteArrayOf(8, 8, 8, 8))) }
        try {
            assertNull(storage.prepareVideoFile(source))
            assertEquals(emptyList<File>(), File(cache, "video-exports").listFiles()?.toList())
            val file = requireNotNull(storage.prepareVideoFile(source))
            assertArrayEquals(bytes, file.readBytes())
            assertEquals(file, storage.prepareVideoFile(source))
            assertEquals(2, requests.get())
        } finally {
            SsrfGuard.resetForTest()
        }
    }
}
