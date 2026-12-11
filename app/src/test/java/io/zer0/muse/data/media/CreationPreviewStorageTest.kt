package io.zer0.muse.data.media

import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import androidx.test.core.app.ApplicationProvider
import io.zer0.muse.ui.common.SsrfGuard
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetAddress
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CreationPreviewStorageTest {
    @get:Rule val temporary = TemporaryFolder()

    @Before
    fun installFixtureResolver() {
        SsrfGuard.setResolverForTest { host ->
            val address = if (host == "blocked-private.example") byteArrayOf(10, 0, 0, 1) else byteArrayOf(8, 8, 8, 8)
            arrayOf(InetAddress.getByAddress(address))
        }
    }

    @After
    fun resetResolver() = SsrfGuard.resetForTest()

    @Test
    fun partialDownloadCannotBeSharedOrPoisonItsRetry() = runTest {
        val bytes = png()
        var requests = 0
        val (storage, cache) = storage(onRequest = { requests++ }) { response ->
            if (requests == 1) {
                response.body(object : ResponseBody() {
                    private val buffer = Buffer().write(bytes.copyOf(12))
                    override fun contentType(): okhttp3.MediaType? = null
                    override fun contentLength(): Long = bytes.size.toLong()
                    override fun source() = buffer
                })
            } else {
                response.body(bytes.toResponseBody())
            }
        }
        val original = File(temporary.root, "missing.png")
        val asset = image(original)
        assertNull(storage.prepareCreationPreview(asset))
        assertTrue(File(cache, "creation-previews").listFiles().orEmpty().isEmpty())
        val ready = requireNotNull(storage.prepareCreationPreview(asset))
        assertArrayEquals(bytes, ready.file.readBytes())
        assertEquals("image/png", ready.mimeType)
        assertEquals(ready, storage.prepareCreationPreview(asset))
        assertEquals(2, requests)
        assertTrue(!original.exists())
    }

    @Test
    fun remoteIdentityAndLocalFilesDoNotShareACacheSlot() = runTest {
        val bytes = png()
        var requests = 0
        val (storage) = storage(onRequest = { requests++ }) { it.body(bytes.toResponseBody()) }
        val local = temporary.newFile("existing.jpg").apply { writeBytes(bytes) }
        val original = image(local)
        assertEquals(PreviewMediaFile(local, "image/jpeg"), storage.prepareCreationPreview(original))
        assertEquals(0, requests)
        val missing = original.copy(localPath = File(temporary.root, "missing.jpg").path)
        val first = requireNotNull(storage.prepareCreationPreview(missing))
        val other = requireNotNull(storage.prepareCreationPreview(missing.copy(id = "different-asset")))
        assertNotEquals(first.file, other.file)
        assertEquals(2, requests)
    }

    @Test
    fun privateRedirectAndNonMediaResponseLeaveNoUsableFile() = runTest {
        val requests = mutableListOf<String>()
        val (storage, cache) = storage(onRequest = { requests.add(it) }) { response ->
            if (requests.size == 1) {
                response.code(302).header("Location", "https://blocked-private.example/creation.png").body(ByteArray(0).toResponseBody())
            } else {
                response.body("<html>Link expired</html>".toResponseBody())
            }
        }
        val asset = image(File(temporary.root, "missing.png"))
        assertNull(storage.prepareCreationPreview(asset))
        assertEquals(listOf(asset.remoteUrl), requests)
        assertNull(storage.prepareCreationPreview(asset))
        assertEquals(listOf(asset.remoteUrl, asset.remoteUrl), requests)
        assertTrue(File(cache, "creation-previews").listFiles().orEmpty().isEmpty())
    }

    private fun storage(
        onRequest: (String) -> Unit,
        response: (Response.Builder) -> Response.Builder,
    ): Pair<MediaAssetStorage, File> {
        val cache = temporary.newFolder()
        val context = object : ContextWrapper(ApplicationProvider.getApplicationContext<Context>()) {
            override fun getCacheDir(): File = cache
        }
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            onRequest(chain.request().url.toString())
            response(Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("Fixture")).build()
        }.build()
        return MediaAssetStorage(context, client) to cache
    }

    private fun png(): ByteArray {
        val bitmap = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)
        return try {
            ByteArrayOutputStream().apply { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, this)) }.toByteArray()
        } finally {
            bitmap.recycle()
        }
    }

    private fun image(original: File) = MediaGenAssetEntity(
        id = "asset", taskId = "task", kind = MediaGenTaskEntity.KIND_IMAGE, localPath = original.path,
        remoteUrl = "https://creation-preview.example/file.png", mimeType = "image/jpeg",
        prompt = "Fixture", modelId = "model", providerId = "provider", createdAt = 0,
    )

}
