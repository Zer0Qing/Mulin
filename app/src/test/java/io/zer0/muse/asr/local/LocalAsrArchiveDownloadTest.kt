package io.zer0.muse.asr.local

import io.zer0.muse.runtime.RuntimeDownloaderHttpFixture
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LocalAsrArchiveDownloadTest {
    @get:Rule val temporary = TemporaryFolder()
    private val client = OkHttpClient()
    private val body = "expected speech model"
    private val size = body.toByteArray().size.toLong()
    private val hash = MessageDigest.getInstance("SHA-256").digest(body.toByteArray()).joinToString("") { "%02x".format(it) }

    @Test
    fun `full response to a resume request resets the file and progress`() = runBlocking {
        val destination = File(temporary.root, "speech.onnx")
        val partial = File(temporary.root, "speech.onnx.part").apply { writeText("3 stale bytes") }
        val saved = partial.length()
        val progress = mutableListOf<Long>()
        RuntimeDownloaderHttpFixture().use { source ->
            source.enqueue(MockResponse().setBody(body))
            downloadLocalAsrArchive(client, source.url("/speech.onnx"), destination, size, hash, { progress += it }, {})
            assertEquals("bytes=$saved-", source.takeRequest()?.getHeader("Range"))
        }
        assertEquals(listOf(0L, size), progress)
        assertEquals(body, destination.readText())
        assertFalse(partial.exists())
    }

    @Test
    fun `a mismatched range leaves the saved prefix for the next valid response`() = runBlocking {
        val destination = File(temporary.root, "speech.onnx")
        val partial = File(temporary.root, "speech.onnx.part").apply { writeText(body.take(4)) }
        val progress = mutableListOf<Long>()
        RuntimeDownloaderHttpFixture().use { source ->
            val url = source.url("/speech.onnx")
            source.enqueue(MockResponse().setResponseCode(206).setHeader("Content-Range", "bytes 2-${size - 1}/$size").setBody(body.drop(2)))
            val error = runCatching { downloadLocalAsrArchive(client, url, destination, size, hash, { progress += it }, {}) }.exceptionOrNull()
            assertTrue(error is IOException)
            assertEquals(body.take(4), partial.readText())
            assertFalse(destination.exists())
            source.enqueue(MockResponse().setResponseCode(206).setHeader("Content-Range", "bytes 4-${size - 1}/$size").setBody(body.drop(4)))
            downloadLocalAsrArchive(client, url, destination, size, hash, { progress += it }, {})
        }
        assertEquals(listOf(4L, size), progress)
        assertEquals(body, destination.readText())
    }

    @Test
    fun `a fully saved part can be verified and published offline`() = runBlocking {
        val destination = File(temporary.root, "speech.onnx")
        val partial = File(temporary.root, "speech.onnx.part").apply { writeText(body) }
        var verified = 0
        downloadLocalAsrArchive(client, "http://127.0.0.1:1/model", destination, size, hash, {}, { verified++ })
        assertEquals(1, verified)
        assertEquals(body, destination.readText())
        assertFalse(partial.exists())
    }
}
