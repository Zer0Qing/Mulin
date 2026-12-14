package io.zer0.muse.asr.local

import io.zer0.muse.runtime.RuntimeDownloaderHttpFixture
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.net.SocketException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

class LocalAsrArchiveDownloadTest {
    @get:Rule val temporary = TemporaryFolder()
    private val client = OkHttpClient()
    private val body = "expected speech model"
    private val size = body.toByteArray().size.toLong()
    private val hash = MessageDigest.getInstance("SHA-256").digest(body.toByteArray()).joinToString("") { "%02x".format(it) }

    @Test
    fun reopeningRejectsTruncationAndEqualLengthCorruption() {
        val file = temporary.newFile()
        file.writeText(body)
        assertTrue(matchesSpeechArtifact(file, size, hash))
        file.writeText(body.dropLast(1))
        assertFalse(matchesSpeechArtifact(file, size, hash))
        file.writeText(body.dropLast(1) + "!")
        assertEquals(size, file.length())
        assertFalse(matchesSpeechArtifact(file, size, hash))
        file.writeText(body)
        assertTrue(matchesSpeechArtifact(file, size, hash))
    }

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
    fun `same origin range rejection retries once from zero`() = runBlocking {
        val destination = File(temporary.root, "speech.onnx")
        val partial = File(temporary.root, "speech.onnx.part").apply { writeText(body.take(4)) }
        val progress = mutableListOf<Long>()
        RuntimeDownloaderHttpFixture().use { source ->
            source.enqueue(MockResponse().setResponseCode(416))
            source.enqueue(MockResponse().setBody(body))
            downloadLocalAsrArchive(
                client,
                source.url("/speech.onnx"),
                destination,
                size,
                hash,
                { progress += it },
                {},
            )
            assertEquals("bytes=4-", source.takeRequest()?.getHeader("Range"))
            val retry = requireNotNull(source.takeRequest())
            assertEquals("/speech.onnx", retry.path)
            assertNull(retry.getHeader("Range"))
        }
        assertEquals(listOf(0L, size), progress)
        assertEquals(body, destination.readText())
        assertFalse(partial.exists())
    }

    @Test
    fun `full request rejection cannot restart again and keeps the partial file`() = runBlocking {
        val destination = File(temporary.root, "speech.onnx")
        val partial = File(temporary.root, "speech.onnx.part").apply { writeText(body.take(4)) }
        RuntimeDownloaderHttpFixture().use { source ->
            source.enqueue(MockResponse().setResponseCode(416))
            source.enqueue(MockResponse().setResponseCode(416))
            source.enqueue(MockResponse().setBody(body))
            val failure = runCatching {
                downloadLocalAsrArchive(client, source.url("/speech.onnx"), destination, size, hash, {}, {})
            }.exceptionOrNull()
            assertTrue(failure is IOException)
            assertEquals("HTTP 416", failure?.message)
            assertEquals("bytes=4-", source.takeRequest()?.getHeader("Range"))
            assertNull(requireNotNull(source.takeRequest()).getHeader("Range"))
        }
        assertEquals(body.take(4), partial.readText())
        assertFalse(destination.exists())
    }

    @Test
    fun `a rejected fresh request is not retried`() = runBlocking {
        val destination = File(temporary.root, "speech.onnx")
        RuntimeDownloaderHttpFixture().use { source ->
            source.enqueue(MockResponse().setResponseCode(416))
            source.enqueue(MockResponse().setBody(body))
            val failure = runCatching {
                downloadLocalAsrArchive(client, source.url("/speech.onnx"), destination, size, hash, {}, {})
            }.exceptionOrNull()
            assertEquals("HTTP 416", failure?.message)
            assertNull(requireNotNull(source.takeRequest()).getHeader("Range"))
        }
        assertFalse(destination.exists())
    }

    @Test
    fun `a cross origin range rejection does not restart the original route`() = runBlocking {
        val destination = File(temporary.root, "speech.onnx")
        val partial = File(temporary.root, "speech.onnx.part").apply { writeText(body.take(4)) }
        RuntimeDownloaderHttpFixture().use { source ->
            RuntimeDownloaderHttpFixture().use { other ->
                source.enqueue(MockResponse().setResponseCode(302).setHeader("Location", other.url("/speech.onnx")))
                source.enqueue(MockResponse().setBody(body))
                other.enqueue(MockResponse().setResponseCode(416))
                val failure = runCatching {
                    downloadLocalAsrArchive(client, source.url("/speech.onnx"), destination, size, hash, {}, {})
                }.exceptionOrNull()
                assertEquals("HTTP 416", failure?.message)
                assertEquals("bytes=4-", source.takeRequest()?.getHeader("Range"))
                requireNotNull(other.takeRequest())
            }
        }
        assertEquals(body.take(4), partial.readText())
        assertFalse(destination.exists())
    }

    @Test
    fun `invalid full retry cannot replace an existing model`() = runBlocking {
        val destination = File(temporary.root, "speech.onnx").apply { writeText("existing model") }
        val partial = File(temporary.root, "speech.onnx.part")
        RuntimeDownloaderHttpFixture().use { source ->
            for (badBody in listOf(body.dropLast(1), body.dropLast(1) + "!")) {
                partial.writeText(body.take(4))
                source.enqueue(MockResponse().setResponseCode(416))
                source.enqueue(MockResponse().setBody(badBody))
                val failure = runCatching {
                    downloadLocalAsrArchive(client, source.url("/speech.onnx"), destination, size, hash, {}, {})
                }.exceptionOrNull()
                assertTrue(failure is IOException)
                assertEquals("existing model", destination.readText())
            }
        }
        assertFalse(partial.exists())
    }

    @Test
    fun `cancel during the full retry skips publication`() = runBlocking {
        val destination = File(temporary.root, "speech.onnx")
        File(temporary.root, "speech.onnx.part").writeText(body.take(4))
        RuntimeDownloaderHttpFixture().use { source ->
            source.enqueue(MockResponse().setResponseCode(416))
            source.enqueue(MockResponse().setBody(body).throttleBody(1, 200, TimeUnit.MILLISECONDS))
            val fullRetryStarted = CompletableDeferred<Unit>()
            val downloading = async {
                downloadLocalAsrArchive(
                    client,
                    source.url("/speech.onnx"),
                    destination,
                    size,
                    hash,
                    onBytes = { if (it == 0L) fullRetryStarted.complete(Unit) },
                    onVerify = { error("Cancelled transfer reached verification") },
                )
            }
            withTimeout(5_000L) { fullRetryStarted.await() }
            downloading.cancelAndJoin()
            assertTrue(downloading.isCancelled)
            assertTrue(runCatching { downloading.await() }.exceptionOrNull() is CancellationException)
            assertFalse(destination.exists())
            assertEquals("bytes=4-", source.takeRequest()?.getHeader("Range"))
            assertNull(requireNotNull(source.takeRequest()).getHeader("Range"))
        }
    }

    @Test
    fun `a cancelled HTTP call still reports its transport error while the coroutine is active`() = runBlocking {
        val destination = File(temporary.root, "speech.onnx")
        val part = File(temporary.root, "speech.onnx.part").apply { writeText(body.take(4)) }
        val socketFailure = SocketException("Synthetic transport failure")
        val failingClient = client.newBuilder().addInterceptor { chain ->
            chain.call().cancel()
            throw socketFailure
        }.build()

        val failure = runCatching {
            downloadLocalAsrArchive(
                failingClient,
                "http://127.0.0.1:1/model",
                destination,
                size,
                hash,
                onBytes = {},
                onVerify = { error("Failed transfer reached verification") },
            )
        }.exceptionOrNull()
        val reported = requireNotNull(failure)
        assertEquals(socketFailure.javaClass, reported.javaClass)
        assertEquals(socketFailure.message, reported.message)
        if (reported !== socketFailure) {
            assertSame(socketFailure, reported.cause)
            assertTrue(reported.stackTrace.any { it.className == "_COROUTINE._BOUNDARY" })
        }
        assertEquals(body.take(4), part.readText())
        assertFalse(destination.exists())
    }

    @Test
    fun `a mismatched range leaves the saved prefix for the next valid response`() = runBlocking {
        val destination = File(temporary.root, "speech.onnx")
        val partial = File(temporary.root, "speech.onnx.part").apply { writeText(body.take(4)) }
        val progress = mutableListOf<Long>()
        RuntimeDownloaderHttpFixture().use { source ->
            val url = source.url("/speech.onnx")
            source.enqueue(
                MockResponse().setResponseCode(206).setHeader("Content-Range", "bytes 2-${size - 1}/$size").setBody(body.drop(2)),
            )
            val error = runCatching {
                downloadLocalAsrArchive(
                    client,
                    url,
                    destination,
                    size,
                    hash,
                    { progress += it },
                    {},
                )
            }.exceptionOrNull()
            assertTrue(error is IOException)
            assertEquals(body.take(4), partial.readText())
            assertFalse(destination.exists())
            source.enqueue(
                MockResponse().setResponseCode(206).setHeader("Content-Range", "bytes 4-${size - 1}/$size").setBody(body.drop(4)),
            )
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
