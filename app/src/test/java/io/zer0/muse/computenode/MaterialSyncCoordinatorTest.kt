package io.zer0.muse.computenode

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.zer0.common.AppJson
import io.zer0.common.Hashing
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.data.computenode.RemoteComputeNodeEntity
import io.zer0.muse.quicktask.MaterialPackageSigner
import io.zer0.muse.quicktask.MaterialResultPackage
import io.zer0.muse.quicktask.MaterialSyncImportResult
import io.zer0.muse.quicktask.QuickTaskAction
import io.zer0.muse.quicktask.QuickTaskDraft
import io.zer0.muse.quicktask.QuickTaskInboxFile
import io.zer0.muse.quicktask.QuickTaskInboxMaterial
import io.zer0.muse.quicktask.QuickTaskInput
import io.zer0.muse.quicktask.QuickTaskReceipt
import io.zer0.muse.quicktask.QuickTaskStore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class MaterialSyncCoordinatorTest {
    @get:Rule val files = TemporaryFolder()

    @Test
    fun restartReplaysTheFrozenSendAndOnlyAcknowledgesAnAlreadyImportedPackage() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val context = ApplicationProvider.getApplicationContext<Context>()
            val tasks = QuickTaskStore(context)
            val generation = ProcessWriteGate.generation
            val node = RemoteComputeNodeEntity(nodeId = "node-sync", host = "fixture-host", encryptedNodeToken = "fixture-paired")
            val signer = testSigner()
            val other = testSigner()
            val directory = files.newFolder()
            val scheduled = AtomicInteger()
            var pairing = node
            fun coordinator() = MaterialSyncCoordinator(
                lookupNode = { id -> pairing.takeIf { it.nodeId == id } },
                client = MuseNodeClient(
                    baseClient = OkHttpClient(),
                    endpointOverride = NodeEndpointOverride(server.url("/").toString(), "fixture-token"),
                ),
                tasks = tasks,
                queue = MaterialSyncQueue(directory),
                signer = signer,
                schedule = { scheduled.incrementAndGet() },
            )

            val first = coordinator()
            first.recoverScheduling()
            assertEquals(0, scheduled.get())
            val material = requireNotNull(tasks.captureMaterial(QuickTaskInput.Content("Local material"), 10L, generation))
            val job = first.enqueue(node, other.materialSyncFingerprint(), material.id, null, generation)
            assertEquals(job, first.enqueue(node, other.materialSyncFingerprint(), material.id, null, generation))
            val frozen = MaterialSyncQueue(directory).archive(job.id)
            assertTrue(frozen.delete())
            val broken = first.enqueue(node, other.materialSyncFingerprint(), material.id, null, generation)
            assertEquals(MaterialSyncTransferIssue.MissingArchive, broken.issue)
            first.stopSending(job.id)
            val requeued = first.enqueue(node, other.materialSyncFingerprint(), material.id, null, generation)
            assertEquals(MaterialSyncSendState.Pending, requeued.state)
            assertTrue(frozen.isFile)
            val originalBytes = frozen.readBytes()
            first.runCycle { false }
            assertEquals(0, server.requestCount)

            server.enqueue(MockResponse().setResponseCode(503).setBody("""{"code":"TRY_LATER"}"""))
            first.runCycle()
            val failed = requireNotNull(server.takeRequest(2, TimeUnit.SECONDS))
            assertEquals("PUT", failed.method)
            assertArrayEquals(originalBytes, failed.body.readByteArray())
            assertEquals(MaterialSyncSendState.Pending, first.snapshot().outgoing.single().state)

            val restarted = coordinator()
            val beforeRecovery = scheduled.get()
            restarted.recoverScheduling()
            assertEquals(beforeRecovery + 1, scheduled.get())
            server.enqueue(MockResponse().setBody(AppJson.encodeToString(requeued.delivery.receipt)))
            restarted.runCycle()
            val retry = requireNotNull(server.takeRequest(2, TimeUnit.SECONDS))
            assertEquals(failed.path, retry.path)
            assertArrayEquals(originalBytes, retry.body.readByteArray())
            assertEquals(MaterialSyncSendState.Delivered, restarted.snapshot().outgoing.single().state)
            assertFalse(frozen.exists())

            restarted.watch(node)
            val incomingArchive = remoteArchive(other)
            val receipt = MaterialSyncReceipt.inspect(signer.materialSyncFingerprint(), other, incomingArchive)
            val path = "/material-sync/${receipt.recipient}/${receipt.sha256}"
            server.enqueue(MockResponse().setBody(AppJson.encodeToString(MaterialSyncPage(receipt.recipient, listOf(receipt)))))
            restarted.runCycle()
            assertEquals("/material-sync/${receipt.recipient}", server.takeRequest(2, TimeUnit.SECONDS)?.path)
            val candidate = restarted.snapshot().incoming.single()
            server.enqueue(
                MockResponse().setHeader("Content-Type", MaterialResultPackage.MIME)
                    .setBody(Buffer().write(incomingArchive.readBytes())),
            )
            val review = restarted.review(candidate)
            assertEquals(path, server.takeRequest(2, TimeUnit.SECONDS)?.path)
            assertTrue(runCatching { restarted.confirm(review, signer.materialSyncFingerprint()) }.isFailure)
            assertTrue(tasks.library.first().receipts.isEmpty())

            server.enqueue(MockResponse().setResponseCode(503).setBody("""{"code":"TRY_LATER"}"""))
            val confirmed = restarted.confirm(review, receipt.sender)
            assertTrue(confirmed is MaterialSyncImportResult.Imported)
            val expected = requireNotNull(confirmed as? MaterialSyncImportResult.Imported).value
            val receiptId = requireNotNull(expected.receiptId)
            tasks.change(receiptId) { it.copy(draft = it.draft.copy(title = "Local edits")) }
            assertEquals("$path/ack", server.takeRequest(2, TimeUnit.SECONDS)?.path)
            assertEquals(listOf(candidate), tasks.pendingSyncAcknowledgements())
            assertEquals(1, tasks.library.first().receipts.size)

            val afterImport = coordinator()
            val ack = MaterialSyncAcknowledgement(receipt.recipient, receipt.sha256, true)
            server.enqueue(MockResponse().setBody(AppJson.encodeToString(ack)))
            server.enqueue(MockResponse().setBody(AppJson.encodeToString(MaterialSyncPage(receipt.recipient, listOf(receipt)))))
            afterImport.runCycle()
            assertEquals("$path/ack", server.takeRequest(2, TimeUnit.SECONDS)?.path)
            assertEquals("/material-sync/${receipt.recipient}", server.takeRequest(2, TimeUnit.SECONDS)?.path)
            assertTrue(afterImport.snapshot().incoming.isEmpty())
            assertTrue(tasks.pendingSyncAcknowledgements().isEmpty())
            assertEquals(MaterialSyncImportResult.AlreadyImported, afterImport.confirm(review, receipt.sender))
            assertEquals("Local edits", tasks.library.first().receipts.single().draft.title)

            val stale = afterImport.enqueue(node, other.materialSyncFingerprint(), expected.materialId, null, generation)
            pairing = node.copy(encryptedNodeToken = "different-pairing")
            val requests = server.requestCount
            val afterRepairing = coordinator()
            afterRepairing.runCycle()
            assertEquals(requests, server.requestCount)
            assertEquals(MaterialSyncSendState.PairingChanged, coordinator().snapshot().outgoing.last().state)
            afterRepairing.stopSending(stale.id)
            assertFalse(MaterialSyncQueue(directory).archive(stale.id).exists())
            assertTrue(tasks.library.first().materials.any { it.id == expected.materialId })
        }
    }

    private suspend fun remoteArchive(signer: MaterialPackageSigner): File {
        val bytes = "Original from the other device".encodeToByteArray()
        val file = QuickTaskInboxFile(Hashing.sha256Hex(bytes), "source.txt", "text/plain", bytes.size)
        val material = requireNotNull(
            QuickTaskInboxMaterial.capture(
                QuickTaskInput.Content("Remote material", fromFile = true),
                20L,
                files = listOf(file),
            ),
        )
        val receipt = QuickTaskReceipt(
            id = "source-task",
            action = QuickTaskAction.CHECKLIST,
            source = material.text,
            draft = QuickTaskDraft(title = "Original title", items = listOf("One")),
            reminderMinutes = 0,
            savedRuleApplied = false,
            materialId = material.id,
        )
        val archive = files.newFile()
        archive.outputStream().use { output ->
            MaterialResultPackage.write(output, MaterialResultPackage.manifest(material, receipt), signer) { bytes }
        }
        return archive
    }

    private fun testSigner(): MaterialPackageSigner {
        val keys = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
        return object : MaterialPackageSigner {
            override val publicKey = keys.public
            override fun sign(payload: ByteArray): ByteArray = Signature.getInstance("SHA256withECDSA").run {
                initSign(keys.private)
                update(payload)
                sign()
            }
        }
    }
}
