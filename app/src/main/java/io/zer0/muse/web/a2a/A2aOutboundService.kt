package io.zer0.muse.web.a2a

import io.zer0.common.AppJson
import io.zer0.common.Hashing
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.data.AtomicFileStore
import io.zer0.muse.data.SecureKeyCipher
import io.zer0.muse.data.SecureKeyStore
import io.zer0.muse.data.agentbot.PublicationService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.io.File
import java.util.UUID

internal data class A2aDispatchScope(val botId: String, val originSessionId: String) {
    val key = Hashing.sha256Hex("a2a-outbound-v1\u0000$botId\u0000$originSessionId")

    init {
        require(botId.isNotBlank() && originSessionId.isNotBlank())
    }
}

@Serializable
internal data class A2aOutboundPeer(
    val id: String,
    val title: String,
    val endpoint: String,
    val encryptedToken: String = "",
)

@Serializable
internal data class A2aDispatchReceipt(
    val id: String,
    val peerId: String,
    val peerTitle: String,
    val prompt: String,
    val createdAt: Long,
    val result: A2aOutboundResult? = null,
    val publishedMessageId: String? = null,
) {
    val state: A2aOutboundState get() = result?.state ?: A2aOutboundState.UNCONFIRMED
}

@Serializable
internal data class A2aOutboundJournal(
    val peer: A2aOutboundPeer? = null,
    val tasks: List<A2aDispatchReceipt> = emptyList(),
)

internal class A2aOutboundService(
    private val client: A2aOutboundClient,
    private val publication: PublicationService,
    private val directory: File,
    private val cipher: SecureKeyCipher = SecureKeyStore,
) {
    private val gate = Mutex()

    suspend fun snapshot(scope: A2aDispatchScope): A2aOutboundJournal = withContext(Dispatchers.IO) {
        val journal = File(directory, scope.key)
        if (!journal.exists()) return@withContext A2aOutboundJournal()
        require(journal.length() in 1..MAX_JOURNAL_BYTES)
        AppJson.decodeFromString<A2aOutboundJournal>(journal.readText())
    }

    suspend fun configure(scope: A2aDispatchScope, title: String, endpoint: String, bearer: String?) = gate.withLock {
        val normalized = requireNotNull(A2aOutboundClient.address(endpoint)).toString()
        val label = title.trim()
        require(label.length in 1..100 && label.none(Char::isISOControl))
        require(bearer == null || A2aOutboundClient.validToken(bearer))
        val journal = snapshot(scope)
        val previous = journal.peer?.takeIf { it.endpoint == normalized }
        val reuse = previous != null && (bearer == null || bearer == storedToken(previous))
        val peer = if (reuse) {
            checkNotNull(previous).copy(title = label)
        } else {
            val encrypted = bearer?.takeIf(String::isNotEmpty)?.let { cipher.encrypt(it) }.orEmpty()
            A2aOutboundPeer(UUID.randomUUID().toString(), label, normalized, encrypted)
        }
        save(scope, journal.copy(peer = peer))
    }

    suspend fun disconnect(scope: A2aDispatchScope) = gate.withLock {
        val journal = snapshot(scope)
        save(scope, journal.copy(peer = null))
    }

    suspend fun send(scope: A2aDispatchScope, prompt: String): A2aDispatchReceipt = gate.withLock {
        check(!ProcessWriteGate.restoring)
        require(prompt.isNotBlank() && prompt.length <= A2aOutboundClient.MAX_PROMPT_CHARS)
        val journal = snapshot(scope)
        val peer = checkNotNull(journal.peer)
        val bearer = token(peer)
        check(journal.tasks.size < MAX_TASKS)
        check(journal.tasks.none { it.peerId == peer.id && it.result == null && it.prompt == prompt })
        val receipt = A2aDispatchReceipt(UUID.randomUUID().toString(), peer.id, peer.title, prompt, System.currentTimeMillis())
        save(scope, journal.copy(tasks = listOf(receipt) + journal.tasks))
        val result = try {
            client.send(peer.endpoint, bearer, receipt.id, prompt)
        } catch (failure: A2aOutboundException) {
            // 明确拒绝没有生成任务。断线、超时或响应损坏仍保留占位，防止重复提交。
            if (failure.status == 401 || failure.status == 403) {
                withContext(kotlinx.coroutines.NonCancellable) { save(scope, journal) }
            }
            throw failure
        }
        update(scope, receipt.copy(result = result))
    }

    suspend fun refresh(scope: A2aDispatchScope, id: String, recoveryTaskId: String? = null): A2aDispatchReceipt = gate.withLock {
        val (receipt, peer) = target(scope, id)
        val known = receipt.result
        if (known?.state?.terminal == true) return@withLock receipt
        val remoteId = known?.taskId ?: requireNotNull(recoveryTaskId)
        val result = client.get(peer.endpoint, token(peer), remoteId, receipt.id.takeIf { known == null })
        update(scope, receipt.copy(result = verifiedResult(known, result)))
    }

    suspend fun cancel(scope: A2aDispatchScope, id: String): A2aDispatchReceipt = gate.withLock {
        val (receipt, peer) = target(scope, id)
        val known = checkNotNull(receipt.result)
        if (known.state.terminal) return@withLock receipt
        val result = client.cancel(peer.endpoint, token(peer), checkNotNull(known.taskId))
        update(scope, receipt.copy(result = verifiedResult(known, result)))
    }

    suspend fun publish(scope: A2aDispatchScope, id: String, summary: String, fallbackTitle: String, generation: Long): A2aDispatchReceipt =
        gate.withLock {
            val receipt = find(scope, id)
            if (receipt.publishedMessageId != null) return@withLock receipt
            val result = checkNotNull(receipt.result)
            check(result.state == A2aOutboundState.COMPLETED && result.artifacts.isNotEmpty())
            val message = publication.publishExternalResult(
                publicationKey = "a2a-dispatch:${scope.key}:${receipt.id}",
                scope = PublicationService.PublicationScope(scope.botId, scope.originSessionId),
                content = PublicationService.PublishedContent(summary),
                artifacts = result.artifacts.map {
                    PublicationService.ExternalArtifact(it.key, it.title.ifBlank { fallbackTitle }, it.text, it.json)
                },
                generation = generation,
            )
            update(scope, receipt.copy(publishedMessageId = message))
        }

    suspend fun forget(scope: A2aDispatchScope, id: String) = gate.withLock {
        val journal = snapshot(scope)
        save(scope, journal.copy(tasks = journal.tasks.filterNot { it.id == id }))
    }

    private suspend fun target(scope: A2aDispatchScope, id: String): Pair<A2aDispatchReceipt, A2aOutboundPeer> {
        val journal = snapshot(scope)
        val receipt = requireNotNull(journal.tasks.firstOrNull { it.id == id })
        val peer = requireNotNull(journal.peer?.takeIf { it.id == receipt.peerId })
        return receipt to peer
    }

    private suspend fun find(scope: A2aDispatchScope, id: String): A2aDispatchReceipt =
        requireNotNull(snapshot(scope).tasks.firstOrNull { it.id == id })

    private suspend fun token(peer: A2aOutboundPeer): String = checkNotNull(storedToken(peer))

    private suspend fun storedToken(peer: A2aOutboundPeer): String? =
        if (peer.encryptedToken.isEmpty()) "" else cipher.decryptOrNull(peer.encryptedToken)

    private fun verifiedResult(previous: A2aOutboundResult?, result: A2aOutboundResult): A2aOutboundResult {
        check(previous == null || previous.contextId == result.contextId)
        return result
    }

    private suspend fun update(scope: A2aDispatchScope, receipt: A2aDispatchReceipt): A2aDispatchReceipt {
        val journal = snapshot(scope)
        save(scope, journal.copy(tasks = journal.tasks.map { if (it.id == receipt.id) receipt else it }))
        return receipt
    }

    private suspend fun save(scope: A2aDispatchScope, journal: A2aOutboundJournal) = withContext(Dispatchers.IO) {
        val bytes = AppJson.encodeToString(A2aOutboundJournal.serializer(), journal).encodeToByteArray()
        check(bytes.size <= MAX_JOURNAL_BYTES)
        AtomicFileStore.writeBytes(File(directory, scope.key), bytes)
    }

    companion object {
        const val MAX_TASKS = 20
        private const val MAX_JOURNAL_BYTES = 20 * 1024 * 1024
    }
}
