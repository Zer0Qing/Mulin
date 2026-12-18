package io.zer0.muse.computenode

import io.mockk.coEvery
import io.mockk.mockk
import io.zer0.common.Hashing
import io.zer0.muse.data.computenode.RemoteComputeNodeDao
import io.zer0.muse.data.computenode.RemoteComputeNodeEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.InputStream
import java.util.concurrent.TimeUnit

class MaterialHandoffTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val node = RemoteComputeNodeEntity(nodeId = "paired-1", host = "example.invalid", encryptedNodeToken = "cipher")
    private val dao = mockk<RemoteComputeNodeDao>()
    private val original = "Test original".encodeToByteArray()
    private val delivery = MaterialHandoff("inbox-1", "合同.pdf", Hashing.sha256Hex(original), original.size, node)
    private lateinit var server: MockWebServer
    private lateinit var client: MuseNodeClient

    @Before
    fun setUp() {
        coEvery { dao.getById(node.nodeId) } returns node
        server = MockWebServer()
        server.start()
        client = MuseNodeClient(
            baseClient = OkHttpClient(),
            endpointOverride = NodeEndpointOverride(server.url("/").toString().trimEnd('/'), "test-placeholder"),
        )
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun verifiesReceiptAndDoesNotRepeatSuccessfulUploadAfterReopening() = runBlocking {
        server.enqueue(ready())
        server.enqueue(receipt())

        assertEquals(MaterialHandoffStage.DELIVERED, service().send(delivery) { original })
        assertEquals(MaterialHandoffStage.DELIVERED, service().send(delivery) { error("Original must not be read again") })
        assertEquals(MaterialHandoffStage.DELIVERED, service().lastStage(delivery))
        assertEquals(2, server.requestCount)
        val offer = request()
        val upload = request()
        assertEquals("POST", offer.method)
        assertEquals(0L, offer.bodySize)
        assertEquals("PUT", upload.method)
        assertEquals("/handoffs/${delivery.id}", upload.requestUrl?.encodedPath)
        assertEquals("合同.pdf", upload.requestUrl?.queryParameter("title"))
        assertEquals(delivery.sha256, upload.requestUrl?.queryParameter("sha256"))
        assertEquals("Bearer test-placeholder", upload.getHeader("Authorization"))
        assertTrue(original.contentEquals(upload.body.readByteArray()))
    }

    @Test
    fun refusingOrRedirectingTheOfferNeverReadsOrUploadsTheOriginal() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(403).setBody("""{"code":"HANDOFF_REFUSED"}"""))
        server.enqueue(MockResponse().setResponseCode(307).addHeader("Location", server.url("/other")))

        val service = service()
        assertEquals(MaterialHandoffStage.REFUSED, service.send(delivery) { error("Receiver refused") })
        assertEquals(MaterialHandoffStage.UNCONFIRMED, service.send(delivery) { error("Receiver redirected") })
        assertEquals(2, server.requestCount)
        repeat(2) {
            val offer = request()
            assertEquals("/handoffs/${delivery.id}", offer.path)
            assertEquals(0L, offer.bodySize)
        }
    }

    @Test
    fun cancellationDuringUploadLeavesAReceiptThatCanBeRecoveredWithoutUploadingAgain() = runBlocking {
        server.enqueue(ready())
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val service = service()
        val job = launch { service.send(delivery) { original } }
        assertEquals("POST", request().method)
        assertEquals("PUT", request().method)
        job.cancelAndJoin()

        assertEquals(MaterialHandoffStage.UNCONFIRMED, service().lastStage(delivery))
        server.enqueue(receipt())
        assertEquals(MaterialHandoffStage.DELIVERED, service().send(delivery) { error("Computer already has it") })
        assertEquals("GET", request().method)
        assertEquals(MaterialHandoffStage.DELIVERED, service().lastStage(delivery))
        assertEquals(3, server.requestCount)
    }

    @Test
    fun verifiesReceiptContentsInsteadOfTrustingHttpSuccess() = runBlocking {
        server.enqueue(ready())
        server.enqueue(receipt(hash = "9".repeat(64)))

        assertEquals(MaterialHandoffStage.UNCONFIRMED, service().send(delivery) { original })
        assertEquals(MaterialHandoffStage.UNCONFIRMED, service().lastStage(delivery))
    }

    @Test
    fun changedPairingAndModifiedSourceAreNotUploaded() = runBlocking {
        val service = service()
        coEvery { dao.getById(node.nodeId) } returns node.copy(encryptedNodeToken = "changed")
        assertEquals(MaterialHandoffStage.PAIRING_CHANGED, service.send(delivery) { error("Pairing changed") })
        assertEquals(0, server.requestCount)

        coEvery { dao.getById(node.nodeId) } returns node
        server.enqueue(ready())
        assertEquals(MaterialHandoffStage.SOURCE_MISSING, service.send(delivery) { ByteArray(original.size) })
        assertEquals(1, server.requestCount)
    }

    @Test
    fun documentResultUsesVerifiedOriginDigestAndStreamsTheSavedCopy() = runBlocking {
        val report = "## Paragraph 3\n\nOriginal excerpt".encodeToByteArray()
        val result = HandoffDocumentResult("source-index.md", report.size, Hashing.sha256Hex(report))
        val state = """
            {"deliveryId":"${delivery.id}","operation":"index","status":"READY","result":{
              "name":"${result.name}","bytes":${result.bytes},"sha256":"${result.sha256}","sourceSha256":"${delivery.sha256}"}}
        """.trimIndent()
        val service = service()
        server.enqueue(MockResponse().setBody(state))
        val document = service.documentStatus(delivery, HandoffDocumentOperation.INDEX)
        assertEquals(HandoffDocumentStatus(HandoffDocumentStage.READY, result), document)
        assertEquals("/handoffs/${delivery.id}/documents/index", request().path)

        val file = folder.newFile()
        server.enqueue(MockResponse().setHeader("Content-Type", "text/markdown; charset=utf-8").setBody(report.decodeToString()))
        service.downloadDocument(delivery, HandoffDocumentOperation.INDEX, result, file)
        assertTrue(file.readBytes().contentEquals(report))
        assertEquals("/handoffs/${delivery.id}/documents/index/file", request().path)

        server.enqueue(MockResponse().setBody(state.replace(delivery.sha256, "0".repeat(64))))
        try {
            service.documentStatus(delivery, HandoffDocumentOperation.INDEX)
            error("Result from a different source was accepted")
        } catch (failure: MuseNodeException) {
            assertEquals(MuseNodeError.INVALID_RESPONSE, failure.error)
        }
        server.enqueue(MockResponse().setHeader("Content-Type", "text/markdown").setBody("a".repeat(result.bytes)))
        try {
            service.downloadDocument(delivery, HandoffDocumentOperation.INDEX, result, file)
            error("Changed result was accepted")
        } catch (failure: MuseNodeException) {
            assertEquals(MuseNodeError.INVALID_RESPONSE, failure.error)
        }
    }

    @Test
    fun streamsFilesAboveLegacyLimitOnlyWhenTheComputerNegotiatesIt() = runBlocking {
        val large = MaterialHandoff("picked", "scan.pdf", "a".repeat(64), 12 * 1024 * 1024, node)
        val service = service()
        server.enqueue(ready(large))
        assertEquals(MaterialHandoffStage.UNSUPPORTED, service.sendStream(large) { error("File must stay unopened") })
        assertEquals("POST", request().method)

        server.bodyLimit = 16L
        server.enqueue(ready(large, MaterialHandoff.MAX_BYTES))
        server.enqueue(receipt(large))
        var maxRead = 0
        val stage = service.sendStream(large) {
            zeroStream(large.bytes) { size -> maxRead = maxOf(maxRead, size) }
        }
        assertEquals(MaterialHandoffStage.DELIVERED, stage)
        assertEquals("POST", request().method)
        val put = request()
        assertEquals("PUT", put.method)
        assertEquals(large.bytes.toLong(), put.bodySize)
        assertEquals(large.bytes.toString(), put.getHeader("Content-Length"))
        assertTrue(maxRead in 1..(64 * 1024))
    }

    @Test
    fun boundsInspectionAndRejectsGrowthBeforeSendingTheApprovedLength() = runBlocking {
        val inspected = inspectHandoffSource { original.inputStream() }
        assertEquals(HandoffFileDigest(delivery.sha256, delivery.bytes), inspected)
        val oversized = runCatching {
            inspectHandoffSource { zeroStream(MaterialHandoff.MAX_BYTES + 1) }
        }.exceptionOrNull()
        assertTrue(oversized is HandoffFileTooLarge)
        server.enqueue(ready(delivery, MaterialHandoff.MAX_BYTES))
        val service = service()
        val stage = service.sendStream(delivery) { (original + 0.toByte()).inputStream() }
        assertEquals(MaterialHandoffStage.SOURCE_MISSING, stage)
        assertEquals(MaterialHandoffStage.SOURCE_MISSING, service.lastStage(delivery))
    }

    @Test
    fun boundsUnicodeFileNamesWhileKeepingExtensionAndExactPairing() {
        val large = MaterialHandoff("inbox-1", "章节".repeat(70) + "/章节.pdf", delivery.sha256, delivery.bytes, node)
        assertTrue(large.title.endsWith(".pdf"))
        assertTrue(large.title.encodeToByteArray().size <= MaterialHandoff.MAX_TITLE_BYTES)
        assertFalse(large.title.contains('/'))
        assertTrue(large.matchesPairing(node.copy(status = "ONLINE", name = "renamed")))
        assertFalse(large.matchesPairing(node.copy(host = "other.example.invalid")))
    }

    private fun service() = MaterialHandoffService(dao, client, folder.root)

    private fun ready(entry: MaterialHandoff = delivery, limit: Int? = null) = MockResponse().setBody(
        """{"deliveryId":"${entry.id}","ready":true${limit?.let { ""","maxBytes":$it""" }.orEmpty()}}""",
    )

    private fun receipt(entry: MaterialHandoff) = MockResponse().setBody(
        """{"deliveryId":"${entry.id}","sha256":"${entry.sha256}","bytes":${entry.bytes},"path":"${entry.remotePath}"}""",
    )

    private fun receipt(hash: String = delivery.sha256) = MockResponse().setBody(
        """{"deliveryId":"${delivery.id}","sha256":"$hash","bytes":${delivery.bytes},"path":"${delivery.remotePath}"}""",
    )

    private suspend fun request(): RecordedRequest = withContext(Dispatchers.IO) {
        requireNotNull(server.takeRequest(5, TimeUnit.SECONDS))
    }

    private fun zeroStream(length: Int, observeRead: (Int) -> Unit = {}): InputStream = object : InputStream() {
        private var remaining = length
        override fun read(): Int = if (remaining == 0) -1 else 0.also { remaining-- }
        override fun read(buffer: ByteArray, offset: Int, size: Int): Int {
            if (remaining == 0) return -1
            observeRead(size)
            val returned = minOf(remaining, size)
            buffer.fill(0, offset, offset + returned)
            remaining -= returned
            return returned
        }
    }
}
