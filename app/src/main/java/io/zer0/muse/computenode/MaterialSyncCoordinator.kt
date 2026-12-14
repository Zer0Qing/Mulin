package io.zer0.muse.computenode

import io.zer0.common.AppJson
import io.zer0.common.Hashing
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.common.resultOf
import io.zer0.muse.data.computenode.RemoteComputeNodeEntity
import io.zer0.muse.quicktask.MaterialPackageSigner
import io.zer0.muse.quicktask.MaterialResultPackage
import io.zer0.muse.quicktask.MaterialSyncImportResult
import io.zer0.muse.quicktask.QuickTaskStore
import io.zer0.muse.quicktask.ReviewedMaterialPackage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

internal data class MaterialSyncReview(
    val delivery: MaterialSyncDelivery,
    val archive: ReviewedMaterialPackage,
    val generation: Long,
)

internal class MaterialSyncCoordinator(
    private val lookupNode: suspend (String) -> RemoteComputeNodeEntity?,
    private val client: MuseNodeClient,
    private val tasks: QuickTaskStore,
    private val queue: MaterialSyncQueue,
    private val signer: MaterialPackageSigner,
    private val schedule: () -> Unit,
) {
    private val stagingLock = Mutex()
    private val cycleLock = Mutex()

    val updates get() = queue.updates
    val acknowledgements get() = tasks.syncAcknowledgements

    suspend fun snapshot(): MaterialSyncIndex = queue.snapshot()

    suspend fun recoverScheduling() {
        if (!queue.hasIndex()) return
        val index = queue.snapshot()
        if (index.watched.isNotEmpty() || index.outgoing.any { it.state == MaterialSyncSendState.Pending } ||
            tasks.pendingSyncAcknowledgements().isNotEmpty()
        ) {
            scheduleWork()
        }
    }

    suspend fun fingerprint(): String = withContext(Dispatchers.IO) { signer.materialSyncFingerprint() }

    suspend fun watch(node: RemoteComputeNodeEntity) {
        val binding = MaterialSyncBinding.from(node)
        requireCurrentNode(binding)
        queue.update { before ->
            val updated = before.watched.filterNot { it.nodeId == binding.nodeId } + binding
            before.copy(
                watched = updated,
                incoming = before.incoming.filter { it.binding.nodeId != binding.nodeId || it.binding == binding },
            )
        }
        scheduleWork()
    }

    suspend fun unwatch(binding: MaterialSyncBinding) {
        queue.update { before ->
            before.copy(
                watched = before.watched - binding,
                incoming = before.incoming.filterNot { it.binding == binding },
                receiveIssues = before.receiveIssues - binding.pairing,
            )
        }
    }

    suspend fun stopSending(id: String) = cycleLock.withLock {
        stagingLock.withLock stop@{
            val item = queue.snapshot().outgoing.find { it.id == id } ?: return@stop
            check(item.state != MaterialSyncSendState.Delivered)
            queue.update { current -> current.copy(outgoing = current.outgoing.filterNot { it.id == id }) }
            withContext(Dispatchers.IO) { removeTemporary(queue.archive(id)) }
        }
    }

    suspend fun enqueue(
        node: RemoteComputeNodeEntity,
        recipient: String,
        materialId: String,
        taskId: String?,
        generation: Long,
    ): MaterialSyncOutgoing = withContext(Dispatchers.IO) {
        stagingLock.withLock {
            check(!ProcessWriteGate.restoring && ProcessWriteGate.generation == generation)
            val binding = MaterialSyncBinding.from(node)
            requireCurrentNode(binding)
            require(recipient.matches(MATERIAL_SYNC_DIGEST) && recipient != signer.materialSyncFingerprint())
            val library = tasks.library.first()
            val material = requireNotNull(library.materials.find { it.id == materialId })
            val task = taskId?.let { id -> requireNotNull(library.receipts.find { it.id == id }) }
            val manifest = MaterialResultPackage.manifest(material, task)
            val source = AppJson.encodeToString(manifest)
            val id = Hashing.sha256Hex(
                listOf("muse-material-out-v1", binding.pairing, recipient, signer.materialSyncFingerprint(), source)
                    .joinToString("\u0000"),
            )
            val existing = queue.snapshot().outgoing.find { it.id == id }
            if (existing != null) {
                if (existing.state == MaterialSyncSendState.Pending) {
                    val archive = queue.archive(existing.id)
                    if (!archive.isFile || archive.length() != existing.delivery.receipt.bytes) {
                        return@withLock existing.copy(issue = MaterialSyncTransferIssue.MissingArchive)
                    }
                    scheduleWork()
                }
                return@withLock existing
            }

            check(queue.directory.isDirectory || queue.directory.mkdirs())
            val staged = File.createTempFile("outgoing-", ".tmp", queue.directory)
            try {
                staged.outputStream().use { output ->
                    MaterialResultPackage.write(output, manifest, signer) { metadata ->
                        val original = material.files.first { it.hash == metadata.hash }
                        requireNotNull(tasks.readableOriginalBytes(materialId, original))
                    }
                }
                RandomAccessFile(staged, "rw").use { it.fd.sync() }
                check(!ProcessWriteGate.restoring && ProcessWriteGate.generation == generation)
                val delivery = MaterialSyncDelivery(binding, MaterialSyncReceipt.inspect(recipient, signer, staged))
                val item = MaterialSyncOutgoing(id, delivery, label = task?.draft?.title?.takeIf(String::isNotBlank) ?: material.label)
                val queued = queue.archive(id)
                Files.move(staged.toPath(), queued.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
                try {
                    queue.update { it.copy(outgoing = it.outgoing + item) }
                } catch (failure: Exception) {
                    withContext(NonCancellable) {
                        if (resultOf { queue.snapshot().outgoing.any { it.id == id } }.getOrNull() == false) {
                            removeTemporary(queued)
                        }
                    }
                    throw failure
                }
                scheduleWork()
                item
            } finally {
                removeTemporary(staged)
            }
        }
    }

    suspend fun review(delivery: MaterialSyncDelivery): MaterialSyncReview = withContext(Dispatchers.IO) {
        check(!ProcessWriteGate.restoring)
        val generation = ProcessWriteGate.generation
        require(delivery.receipt.recipient == signer.materialSyncFingerprint())
        require(delivery.id !in tasks.importedSyncDeliveries())
        require(delivery in queue.snapshot().incoming)
        val node = requireCurrentNode(delivery.binding)
        check(queue.directory.isDirectory || queue.directory.mkdirs())
        val staged = File.createTempFile("review-", ".muse-material", queue.directory)
        try {
            val archive = client.downloadMaterialSync(node, delivery.receipt, staged)
            check(!ProcessWriteGate.restoring && ProcessWriteGate.generation == generation)
            MaterialSyncReview(delivery, archive, generation)
        } finally {
            removeTemporary(staged)
        }
    }

    suspend fun confirm(review: MaterialSyncReview, approvedSender: String): MaterialSyncImportResult {
        val delivery = review.delivery
        require(approvedSender == delivery.receipt.sender && review.archive.signerFingerprint == approvedSender)
        require(delivery.receipt.recipient == fingerprint())
        requireCurrentNode(delivery.binding)
        val result = tasks.importSyncedMaterialPackage(review.archive, delivery, review.generation)
        scheduleWork()
        try {
            queue.update { index -> index.copy(incoming = index.incoming.filterNot { it.id == delivery.id }) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            Logger.w(TAG, "Imported material is pending removal from the relay list: ${failure.javaClass.simpleName}")
        }
        attemptAcknowledgement(delivery)
        return result
    }

    suspend fun runCycle(allowed: suspend () -> Boolean = { true }) = cycleLock.withLock {
        val permitted = suspend { !ProcessWriteGate.restoring && allowed() }
        if (!permitted()) return@withLock
        val index = queue.snapshot()
        withContext(Dispatchers.IO) {
            index.outgoing.filter { it.state == MaterialSyncSendState.Delivered }.forEach { removeTemporary(queue.archive(it.id)) }
        }
        for (item in index.outgoing.filter { it.state == MaterialSyncSendState.Pending }) {
            if (!permitted()) return@withLock
            send(item)
        }
        for (delivery in tasks.pendingSyncAcknowledgements()) {
            if (!permitted()) return@withLock
            attemptAcknowledgement(delivery)
        }
        for (binding in index.watched) {
            if (!permitted()) return@withLock
            try {
                poll(binding, permitted)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                Logger.w(TAG, "Could not refresh material relay: ${failure.javaClass.simpleName}")
                queue.update { current ->
                    if (binding in current.watched) {
                        current.copy(receiveIssues = current.receiveIssues + (binding.pairing to transferIssue(failure)))
                    } else {
                        current
                    }
                }
            }
        }
    }

    private suspend fun poll(binding: MaterialSyncBinding, allowed: suspend () -> Boolean) {
        val node = currentNode(binding) ?: return
        val recipient = fingerprint()
        var cursor: String? = null
        val found = mutableListOf<MaterialSyncDelivery>()
        do {
            if (!allowed() || binding !in queue.snapshot().watched || currentNode(binding) == null) return
            val response = client.materialSyncPage(node, recipient, cursor)
            found += response.deliveries.map { MaterialSyncDelivery(binding, it) }
            cursor = response.next
        } while (cursor != null)
        if (!allowed() || currentNode(binding) == null) return
        val imported = tasks.importedSyncDeliveries()
        queue.update { before ->
            if (binding !in before.watched) {
                before
            } else {
                before.copy(
                    incoming = before.incoming.filterNot { it.binding == binding } + found.filterNot { it.id in imported },
                    receiveIssues = before.receiveIssues - binding.pairing,
                )
            }
        }
    }

    private suspend fun send(item: MaterialSyncOutgoing) {
        val binding = item.delivery.binding
        val node = currentNode(binding)
        if (node == null) {
            saveOutgoing(item.copy(state = MaterialSyncSendState.PairingChanged, issue = null))
            return
        }
        val file = queue.archive(item.id)
        if (!withContext(Dispatchers.IO) { file.isFile && file.length() == item.delivery.receipt.bytes }) {
            saveOutgoing(item.copy(issue = MaterialSyncTransferIssue.MissingArchive))
            return
        }
        val sent = try {
            client.uploadMaterialSync(node, item.delivery.receipt, file, signer)
            item.copy(state = MaterialSyncSendState.Delivered, issue = null)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            item.copy(issue = transferIssue(failure))
        }
        saveOutgoing(sent)
        if (sent.state == MaterialSyncSendState.Delivered) withContext(Dispatchers.IO) { removeTemporary(file) }
    }

    private suspend fun saveOutgoing(item: MaterialSyncOutgoing) {
        queue.update { index -> index.copy(outgoing = index.outgoing.map { if (it.id == item.id) item else it }) }
    }

    private fun transferIssue(failure: Exception): MaterialSyncTransferIssue = when ((failure as? MuseNodeException)?.serverCode) {
        "MATERIAL_SYNC_DISABLED", "AUTH_REQUIRED", "BROWSER_ONLY_NODE" -> MaterialSyncTransferIssue.Disabled
        "NOT_FOUND" -> MaterialSyncTransferIssue.Unsupported
        "MATERIAL_SYNC_CONFLICT" -> MaterialSyncTransferIssue.Conflict
        else -> MaterialSyncTransferIssue.Unavailable
    }

    private suspend fun attemptAcknowledgement(delivery: MaterialSyncDelivery) {
        try {
            if (ProcessWriteGate.restoring || delivery !in tasks.pendingSyncAcknowledgements()) return
            val node = currentNode(delivery.binding) ?: return
            client.acknowledgeMaterialSync(node, delivery.receipt, signer)
            tasks.confirmSyncAcknowledgement(delivery)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            Logger.w(TAG, "Material acknowledgement is pending: ${failure.javaClass.simpleName}")
        }
    }

    private suspend fun requireCurrentNode(binding: MaterialSyncBinding): RemoteComputeNodeEntity =
        requireNotNull(currentNode(binding)) { "Material relay pairing changed" }

    private suspend fun currentNode(binding: MaterialSyncBinding): RemoteComputeNodeEntity? =
        lookupNode(binding.nodeId)?.takeIf(binding::matches)

    private fun scheduleWork() {
        try {
            schedule()
        } catch (failure: IllegalStateException) {
            Logger.w(TAG, "Material relay work could not be scheduled", failure)
        }
    }

    private fun removeTemporary(file: File) {
        if (file.exists() && !file.delete()) Logger.w(TAG, "Could not remove staged material package")
    }

    private companion object {
        const val TAG = "MaterialSyncCoordinator"
    }
}
