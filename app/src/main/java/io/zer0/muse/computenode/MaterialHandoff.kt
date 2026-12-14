package io.zer0.muse.computenode

import io.zer0.common.Hashing
import io.zer0.common.Logger
import io.zer0.muse.data.AtomicFileStore
import io.zer0.muse.data.computenode.RemoteComputeNodeDao
import io.zer0.muse.data.computenode.RemoteComputeNodeEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream

internal class MaterialHandoff(
    materialId: String,
    name: String,
    val sha256: String,
    val bytes: Int,
    val target: RemoteComputeNodeEntity,
) {
    val title: String = safeTitle(name)
    private val pairing = target.pairingIdentity()
    val id: String = Hashing.sha256Hex(listOf("material-v1", pairing, materialId, sha256, title).joinToString("\u0000"))
    val remotePath: String = "muse-inbox/$id/original-$title"

    init {
        require(sha256.matches(Regex("[a-f0-9]{64}")) && bytes in 1..MAX_BYTES)
    }

    fun matchesPairing(node: RemoteComputeNodeEntity?): Boolean = node != null && pairing == node.pairingIdentity()

    companion object {
        private val invalidFilename = Regex("""[\p{Cc}<>:"/\\|?*]""")
        const val MAX_TITLE_BYTES = 200
        const val MAX_BYTES = 128 * 1024 * 1024
        const val LEGACY_MAX_BYTES = 10 * 1024 * 1024

        private fun safeTitle(name: String): String {
            val cleaned = name.replace(invalidFilename, "_").trimStart().trimEnd(' ', '.').ifBlank { "file" }
            if (cleaned.length <= 120 && cleaned.encodeToByteArray().size <= MAX_TITLE_BYTES) return cleaned
            val extension = cleaned.substringAfterLast('.', "").takeIf { it.length in 1..10 }?.let { ".$it" }.orEmpty()
            val stem = cleaned.removeSuffix(extension)
            val title = buildString {
                var offset = 0
                var byteCount = extension.encodeToByteArray().size
                while (offset < stem.length && length + extension.length < 120) {
                    val codePoint = Character.codePointAt(stem, offset)
                    val next = String(Character.toChars(codePoint))
                    val nextSize = next.encodeToByteArray().size
                    if (byteCount + nextSize > MAX_TITLE_BYTES || length + next.length + extension.length > 120) break
                    append(next)
                    byteCount += nextSize
                    offset += next.length
                }
            }.trimEnd(' ', '.')
            return title.ifBlank { "file" } + extension
        }
    }
}

internal fun RemoteComputeNodeEntity.pairingIdentity(): String = Hashing.sha256Hex(
    listOf(nodeId, connectionMode, host, sshPort, daemonPort, username, tlsFingerprint, encryptedNodeToken).joinToString("\u0000"),
)

internal enum class MaterialHandoffStage {
    UNCONFIRMED,
    MISSING,
    DELIVERED,
    REFUSED,
    CONFLICT,
    UNSUPPORTED,
    SOURCE_MISSING,
    PAIRING_CHANGED,
    TOO_LARGE,
    BUSY,
}

internal class HandoffSourceUnavailable(cause: Throwable? = null) : IOException("Handoff source is unreadable or changed", cause)
internal class HandoffFileTooLarge : IOException("Handoff source exceeds the transfer limit")
internal data class HandoffFileDigest(val sha256: String, val bytes: Int)

internal suspend fun inspectHandoffSource(open: () -> InputStream?): HandoffFileDigest = withContext(Dispatchers.IO) {
    val operation = currentCoroutineContext()
    var count = 0
    val reader = open() ?: throw HandoffSourceUnavailable()
    val sha256 = reader.use {
        val limited = object : FilterInputStream(it) {
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                operation.ensureActive()
                val read = super.read(buffer, offset, minOf(length, MaterialHandoff.MAX_BYTES - count + 1))
                val n = if (length > 0 && read == 0) {
                    val one = super.read()
                    if (one < 0) {
                        -1
                    } else {
                        buffer[offset] = one.toByte()
                        1
                    }
                } else {
                    read
                }
                if (n > 0) {
                    count += n
                    if (count > MaterialHandoff.MAX_BYTES) throw HandoffFileTooLarge()
                }
                return n
            }
        }
        Hashing.sha256Hex(limited)
    }
    if (count == 0) throw HandoffSourceUnavailable()
    HandoffFileDigest(sha256, count)
}

internal class MaterialHandoffService(
    private val nodes: RemoteComputeNodeDao,
    private val client: MuseNodeClient,
    private val receiptDirectory: File,
) {
    private val gate = Mutex()

    suspend fun lastStage(delivery: MaterialHandoff): MaterialHandoffStage? = withContext(Dispatchers.IO) {
        val file = receiptFile(delivery)
        if (!file.exists()) return@withContext null
        if (file.length() > 64) return@withContext MaterialHandoffStage.UNCONFIRMED
        MaterialHandoffStage.entries.firstOrNull { it.name == file.readText() } ?: MaterialHandoffStage.UNCONFIRMED
    }

    suspend fun checkReceipt(delivery: MaterialHandoff): MaterialHandoffStage = gate.withLock {
        val node = nodes.getById(delivery.target.nodeId)
        if (node == null || !delivery.matchesPairing(node)) return@withLock MaterialHandoffStage.PAIRING_CHANGED
        val stage = requestStage { client.checkHandoff(node, delivery) }
        save(delivery, stage)
    }

    suspend fun documentStatus(delivery: MaterialHandoff, operation: HandoffDocumentOperation): HandoffDocumentStatus =
        client.documentStatus(confirmedNode(delivery), delivery, operation)

    suspend fun startDocument(delivery: MaterialHandoff, operation: HandoffDocumentOperation): HandoffDocumentStatus =
        client.startDocument(confirmedNode(delivery), delivery, operation)

    suspend fun cancelDocument(delivery: MaterialHandoff, operation: HandoffDocumentOperation): HandoffDocumentStatus =
        client.cancelDocument(confirmedNode(delivery), delivery, operation)

    suspend fun downloadDocument(
        delivery: MaterialHandoff,
        operation: HandoffDocumentOperation,
        result: HandoffDocumentResult,
        output: File,
    ) = client.downloadDocument(confirmedNode(delivery), delivery, operation, result, output)

    private suspend fun confirmedNode(delivery: MaterialHandoff): RemoteComputeNodeEntity {
        val node = nodes.getById(delivery.target.nodeId)
        if (node == null || !delivery.matchesPairing(node)) {
            throw MuseNodeException(MuseNodeError.INVALID_RESPONSE, serverCode = "PAIRING_CHANGED", message = "Pairing changed")
        }
        return node
    }

    suspend fun send(delivery: MaterialHandoff, readOriginal: suspend () -> ByteArray?): MaterialHandoffStage = submit(delivery) { node ->
        val bytes = readOriginal()
        if (bytes == null || bytes.size != delivery.bytes ||
            withContext(Dispatchers.Default) { Hashing.sha256Hex(bytes) } != delivery.sha256
        ) {
            MaterialHandoffStage.SOURCE_MISSING
        } else {
            upload(delivery, node) { client.uploadHandoff(node, delivery, bytes) }
        }
    }

    suspend fun sendStream(delivery: MaterialHandoff, openOriginal: () -> InputStream?): MaterialHandoffStage = submit(delivery) { node ->
        upload(delivery, node) { client.uploadHandoffStream(node, delivery, openOriginal) }
    }

    private suspend fun submit(
        delivery: MaterialHandoff,
        transfer: suspend (RemoteComputeNodeEntity) -> MaterialHandoffStage,
    ): MaterialHandoffStage = gate.withLock {
        val node = nodes.getById(delivery.target.nodeId)
        if (node == null || !delivery.matchesPairing(node)) return@withLock MaterialHandoffStage.PAIRING_CHANGED
        when (lastStage(delivery)) {
            MaterialHandoffStage.DELIVERED -> return@withLock MaterialHandoffStage.DELIVERED
            MaterialHandoffStage.UNCONFIRMED -> {
                val recovered = requestStage { client.checkHandoff(node, delivery) }
                if (recovered != MaterialHandoffStage.MISSING) return@withLock save(delivery, recovered)
            }
            else -> Unit
        }
        var allowedBytes = MaterialHandoff.LEGACY_MAX_BYTES
        val ready = requestStage { allowedBytes = client.requestHandoff(node, delivery) }
        if (ready != MaterialHandoffStage.DELIVERED) return@withLock save(delivery, ready)
        if (delivery.bytes > allowedBytes) {
            val limit = if (allowedBytes <= MaterialHandoff.LEGACY_MAX_BYTES) {
                MaterialHandoffStage.UNSUPPORTED
            } else {
                MaterialHandoffStage.TOO_LARGE
            }
            return@withLock save(delivery, limit)
        }
        transfer(node)
    }

    private suspend fun upload(
        delivery: MaterialHandoff,
        node: RemoteComputeNodeEntity,
        transfer: suspend () -> Unit,
    ): MaterialHandoffStage {
        if (!delivery.matchesPairing(nodes.getById(node.nodeId))) return MaterialHandoffStage.PAIRING_CHANGED
        save(delivery, MaterialHandoffStage.UNCONFIRMED)
        return save(delivery, requestStage(transfer))
    }

    private suspend fun requestStage(call: suspend () -> Unit): MaterialHandoffStage = try {
        call()
        MaterialHandoffStage.DELIVERED
    } catch (failure: MuseNodeException) {
        when (if (failure.cause is HandoffSourceUnavailable) "HANDOFF_INTEGRITY" else failure.serverCode) {
            "HANDOFF_NOT_FOUND" -> MaterialHandoffStage.MISSING
            "HANDOFF_REFUSED", "BROWSER_ONLY_NODE", "AUTH_REQUIRED" -> MaterialHandoffStage.REFUSED
            "HANDOFF_CONFLICT" -> MaterialHandoffStage.CONFLICT
            "HANDOFF_INTEGRITY" -> MaterialHandoffStage.SOURCE_MISSING
            "HANDOFF_TOO_LARGE" -> MaterialHandoffStage.TOO_LARGE
            "HANDOFF_BUSY" -> MaterialHandoffStage.BUSY
            "NOT_FOUND" -> MaterialHandoffStage.UNSUPPORTED
            else -> {
                Logger.w("MaterialHandoff", "Handoff unconfirmed: ${failure.error.name}")
                MaterialHandoffStage.UNCONFIRMED
            }
        }
    }

    private suspend fun save(delivery: MaterialHandoff, stage: MaterialHandoffStage): MaterialHandoffStage = withContext(Dispatchers.IO) {
        AtomicFileStore.writeText(receiptFile(delivery), stage.name)
        stage
    }

    private fun receiptFile(delivery: MaterialHandoff): File = File(receiptDirectory, delivery.id)
}
