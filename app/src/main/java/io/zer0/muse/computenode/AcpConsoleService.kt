package io.zer0.muse.computenode

import io.zer0.common.AppJson
import io.zer0.common.Hashing
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.data.AtomicFileStore
import io.zer0.muse.data.agentbot.PublicationService
import io.zer0.muse.data.computenode.RemoteComputeNodeDao
import io.zer0.muse.data.computenode.RemoteComputeNodeEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.io.File
import java.util.UUID

internal interface AcpReceipt {
    val id: String
}

@Serializable
internal enum class AcpSessionState {
    @SerialName("connecting")
    CONNECTING,

    @SerialName("ready")
    READY,

    @SerialName("failed")
    FAILED,

    @SerialName("closed")
    CLOSED,
}

@Serializable
internal enum class AcpTurnState {
    @SerialName("running")
    RUNNING,

    @SerialName("cancelling")
    CANCELLING,

    @SerialName("completed")
    COMPLETED,

    @SerialName("cancelled")
    CANCELLED,

    @SerialName("failed")
    FAILED,
    ;

    val terminal: Boolean get() = this == COMPLETED || this == CANCELLED || this == FAILED
}

@Serializable
internal data class AcpSessionReceipt(
    override val id: String,
    val state: AcpSessionState,
    val issue: String? = null,
    val agent: String? = null,
) : AcpReceipt

@Serializable
internal data class AcpTurnReceipt(
    override val id: String,
    val state: AcpTurnState,
    val text: String,
    val issue: String? = null,
    val stopReason: String? = null,
) : AcpReceipt

internal class AcpConversationScope(
    node: RemoteComputeNodeEntity,
    val botId: String,
    val originSessionId: String,
) {
    val nodeId: String = node.nodeId
    private val pairing = node.pairingIdentity()
    val key: String = Hashing.sha256Hex(listOf("acp-v1", pairing, botId, originSessionId).joinToString("\u0000"))

    init {
        require(botId.isNotBlank() && originSessionId.isNotBlank())
    }

    fun matches(node: RemoteComputeNodeEntity): Boolean = node.pairingIdentity() == pairing
}

@Serializable
internal data class AcpConsoleJournal(
    val id: String,
    val ended: Boolean = false,
    val turn: AcpPendingPrompt? = null,
    val result: AcpTurnReceipt? = null,
    val savedToChat: Boolean = false,
)

@Serializable
internal data class AcpPendingPrompt(val id: String, val prompt: String)

internal class AcpConsoleService(
    private val nodes: RemoteComputeNodeDao,
    private val client: MuseNodeClient,
    private val publication: PublicationService,
    private val directory: File,
) {
    private val gate = Mutex()

    suspend fun local(scope: AcpConversationScope): AcpConsoleJournal? = withContext(Dispatchers.IO) {
        val record = File(directory, scope.key)
        if (!record.exists()) return@withContext null
        require(record.length() in 1..MAX_JOURNAL_BYTES)
        AppJson.decodeFromString<AcpConsoleJournal>(record.readText())
    }

    suspend fun open(scope: AcpConversationScope): AcpSessionReceipt = gate.withLock {
        check(!ProcessWriteGate.restoring)
        val node = currentNode(scope)
        val previous = local(scope)?.takeUnless { it.ended }
        val journal = previous ?: AcpConsoleJournal(UUID.randomUUID().toString()).also { save(scope, it) }
        if (journal.turn == null) client.openAcp(node, journal.id) else client.getAcp(node, journal.id)
    }

    suspend fun refresh(scope: AcpConversationScope): AcpSessionReceipt = gate.withLock {
        val journal = checkNotNull(local(scope))
        if (journal.ended) return@withLock AcpSessionReceipt(journal.id, AcpSessionState.CLOSED)
        client.getAcp(currentNode(scope), journal.id)
    }

    suspend fun submit(scope: AcpConversationScope, text: String): AcpTurnReceipt = gate.withLock {
        check(!ProcessWriteGate.restoring)
        val journal = checkNotNull(local(scope))
        val node = currentNode(scope)
        require(!journal.ended && text.isNotBlank() && text.length <= MAX_PROMPT_CHARS)
        val previous = journal.turn?.takeIf { journal.result == null }
        require(previous == null || previous.prompt == text)
        val turn = previous ?: AcpPendingPrompt(UUID.randomUUID().toString(), text)
        val next = journal.copy(turn = turn, result = null, savedToChat = false)
        save(scope, next)
        val result = client.submitAcp(node, journal.id, turn.id, turn.prompt)
        storeTerminal(scope, next, result)
    }

    suspend fun refreshTurn(scope: AcpConversationScope): AcpTurnReceipt? = gate.withLock {
        val journal = local(scope) ?: return@withLock null
        journal.result?.let { return@withLock it }
        val turn = journal.turn ?: return@withLock null
        if (journal.ended) return@withLock null
        storeTerminal(scope, journal, client.getAcpTurn(currentNode(scope), journal.id, turn.id))
    }

    suspend fun cancel(scope: AcpConversationScope): AcpTurnReceipt? = gate.withLock {
        val journal = local(scope) ?: return@withLock null
        journal.result?.let { return@withLock it }
        val turn = journal.turn ?: return@withLock null
        if (journal.ended) return@withLock null
        storeTerminal(scope, journal, client.cancelAcpTurn(currentNode(scope), journal.id, turn.id))
    }

    suspend fun end(scope: AcpConversationScope): AcpSessionReceipt = gate.withLock {
        val journal = checkNotNull(local(scope))
        val node = currentNode(scope)
        try {
            client.closeAcp(node, journal.id)
        } catch (error: MuseNodeException) {
            if (error.serverCode != "ACP_SESSION_NOT_FOUND") throw error
        }
        save(scope, journal.copy(ended = true))
        AcpSessionReceipt(journal.id, AcpSessionState.CLOSED)
    }

    suspend fun publish(scope: AcpConversationScope, generation: Long): Boolean = gate.withLock {
        check(!ProcessWriteGate.restoring && ProcessWriteGate.generation == generation)
        val journal = checkNotNull(local(scope))
        val result = journal.result?.takeIf { it.state == AcpTurnState.COMPLETED && it.text.isNotBlank() }
            ?: return@withLock false
        val publicationKey = "acp:${scope.key}:${journal.id}:${result.id}"
        val published = publication.publishIdempotent(
            publicationKey,
            PublicationService.PublicationScope(scope.botId, scope.originSessionId),
            PublicationService.PublishedContent(result.text),
        )
        if (published.allCommitted) save(scope, journal.copy(savedToChat = true))
        published.allCommitted
    }

    private suspend fun currentNode(scope: AcpConversationScope): RemoteComputeNodeEntity {
        val node = nodes.getById(scope.nodeId)
        if (node != null && scope.matches(node)) return node
        throw MuseNodeException(MuseNodeError.NODE_NOT_CONFIGURED, "ACP_PAIRING_CHANGED", "Compute node pairing changed")
    }

    private suspend fun storeTerminal(scope: AcpConversationScope, journal: AcpConsoleJournal, result: AcpTurnReceipt): AcpTurnReceipt {
        if (result.state.terminal) save(scope, journal.copy(result = result))
        return result
    }

    private suspend fun save(scope: AcpConversationScope, journal: AcpConsoleJournal) = withContext(Dispatchers.IO) {
        AtomicFileStore.writeText(File(directory, scope.key), AppJson.encodeToString(AcpConsoleJournal.serializer(), journal))
    }

    companion object {
        const val MAX_PROMPT_CHARS = 16 * 1024
        private const val MAX_JOURNAL_BYTES = 512 * 1024L
    }
}
