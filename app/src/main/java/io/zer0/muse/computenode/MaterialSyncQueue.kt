package io.zer0.muse.computenode

import io.zer0.common.AppJson
import io.zer0.common.Hashing
import io.zer0.muse.data.AtomicFileStore
import io.zer0.muse.data.computenode.RemoteComputeNodeEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.io.File

@Serializable
internal data class MaterialSyncBinding(val nodeId: String, val pairing: String) {
    init {
        require(nodeId.isNotBlank() && pairing.matches(MATERIAL_SYNC_DIGEST))
    }

    fun matches(node: RemoteComputeNodeEntity?): Boolean = node != null && node.nodeId == nodeId && node.pairingIdentity() == pairing

    companion object {
        fun from(node: RemoteComputeNodeEntity) = MaterialSyncBinding(node.nodeId, node.pairingIdentity())
    }
}

@Serializable
internal data class MaterialSyncDelivery(val binding: MaterialSyncBinding, val receipt: MaterialSyncReceipt) {
    val id: String get() = Hashing.sha256Hex(
        listOf(
            "muse-material-in-v1",
            binding.pairing,
            receipt.recipient,
            receipt.sender,
            receipt.sha256,
        ).joinToString("\u0000"),
    )
}

@Serializable
internal enum class MaterialSyncSendState { Pending, Delivered, PairingChanged }

@Serializable
internal enum class MaterialSyncTransferIssue { Unavailable, Disabled, Unsupported, Conflict, MissingArchive }

@Serializable
internal data class MaterialSyncOutgoing(
    val id: String,
    val delivery: MaterialSyncDelivery,
    val state: MaterialSyncSendState = MaterialSyncSendState.Pending,
    val issue: MaterialSyncTransferIssue? = null,
    val label: String = "",
) {
    init {
        require(id.matches(MATERIAL_SYNC_DIGEST))
    }
}

@Serializable
internal data class MaterialSyncIndex(
    val watched: List<MaterialSyncBinding> = emptyList(),
    val outgoing: List<MaterialSyncOutgoing> = emptyList(),
    val incoming: List<MaterialSyncDelivery> = emptyList(),
    val receiveIssues: Map<String, MaterialSyncTransferIssue> = emptyMap(),
)

internal class MaterialSyncQueue(internal val directory: File) {
    private val mutex = Mutex()
    private val current = MutableStateFlow<MaterialSyncIndex?>(null)
    val updates = current.asStateFlow()
    private val indexFile get() = File(directory, "queue.json")

    suspend fun hasIndex(): Boolean = withContext(Dispatchers.IO) { indexFile.isFile }

    suspend fun snapshot(): MaterialSyncIndex = withContext(Dispatchers.IO) { mutex.withLock { load() } }

    suspend fun update(edit: (MaterialSyncIndex) -> MaterialSyncIndex): MaterialSyncIndex = withContext(Dispatchers.IO) {
        mutex.withLock {
            val before = load()
            val after = edit(before)
            if (after != before) {
                AtomicFileStore.writeText(indexFile, AppJson.encodeToString(after))
                current.value = after
            }
            after
        }
    }

    fun archive(id: String): File {
        require(id.matches(MATERIAL_SYNC_DIGEST))
        return File(directory, "$id.muse-material")
    }

    private fun load(): MaterialSyncIndex {
        current.value?.let { return it }
        val loaded = if (!indexFile.exists()) MaterialSyncIndex() else AppJson.decodeFromString<MaterialSyncIndex>(indexFile.readText())
        require(loaded.watched.distinctBy { it.nodeId }.size == loaded.watched.size)
        require(loaded.outgoing.distinctBy { it.id }.size == loaded.outgoing.size)
        require(loaded.incoming.distinctBy { it.id }.size == loaded.incoming.size)
        current.value = loaded
        return loaded
    }
}
