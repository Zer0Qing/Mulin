package io.zer0.muse.automation.home

import io.zer0.common.AppJson
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.data.AtomicFileStore
import io.zer0.muse.data.SecureKeyCipher
import io.zer0.muse.data.SecureKeyStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import java.io.File
import java.io.IOException
import java.util.UUID

@Serializable
internal data class HomeSceneReceipt(
    val approvalId: String,
    val title: String,
    val delivery: HomeSceneDelivery,
) {
    val needsReview: Boolean
        get() = delivery == HomeSceneDelivery.IN_PROGRESS || delivery == HomeSceneDelivery.UNKNOWN
}

internal data class HomeSceneConnection(
    val address: String,
    val revision: String,
    val allowActivation: Boolean,
    val receipt: HomeSceneReceipt?,
)

internal data class HomeSceneSnapshot(
    val connection: HomeSceneConnection,
    val scenes: List<HomeScene>,
    val generation: Long,
)

internal data class HomeSceneApproval(val revision: String, val id: String, val scene: HomeScene)

internal class HomeAssistantScenes(
    private val file: File,
    private val gateway: HomeSceneGateway = HomeAssistantClient(),
    private val cipher: SecureKeyCipher = SecureKeyStore,
) {
    private val mutex = Mutex()
    private var listed: HomeSceneSnapshot? = null
    private var offered: HomeSceneApproval? = null

    suspend fun connection(): HomeSceneConnection? = mutex.withLock { load()?.visible() }

    suspend fun save(expectedRevision: String?, address: String, token: String, allowActivation: Boolean): HomeSceneConnection =
        mutex.withLock {
            val generation = captureGeneration()
            val endpoint = HomeAssistantEndpoint.parse(address).url.toString()
            val current = load()
            if (current?.revision != expectedRevision) throw HomeSceneException(HomeSceneProblem.CHANGED)
            val entered = token.trim()
            val sameAddress = current?.address == endpoint
            val bearer = entered.ifBlank { if (sameAddress) current?.token.orEmpty() else "" }
            if (bearer.length !in 1..4_096 || bearer.any { it.code !in 33..126 }) {
                throw HomeSceneException(HomeSceneProblem.TOKEN)
            }
            val record = Stored(
                endpoint,
                bearer,
                UUID.randomUUID().toString(),
                allowActivation,
                current?.receipt?.takeIf { sameAddress },
            )
            persist(record, generation)
            forgetList()
            record.visible()
        }

    suspend fun disconnect(expectedRevision: String?) = mutex.withLock {
        val generation = captureGeneration()
        val current = try {
            load()
        } catch (error: HomeSceneException) {
            if (error.problem != HomeSceneProblem.STORAGE || expectedRevision != null) throw error
            null
        }
        if (current?.revision != expectedRevision) throw HomeSceneException(HomeSceneProblem.CHANGED)
        withContext(Dispatchers.IO) {
            checkGeneration(generation)
            if (file.exists() && !file.delete()) throw HomeSceneException(HomeSceneProblem.STORAGE)
        }
        forgetList()
    }

    suspend fun list(): HomeSceneSnapshot = mutex.withLock {
        val generation = captureGeneration()
        forgetList()
        val current = load() ?: throw HomeSceneException(HomeSceneProblem.CHANGED)
        val scenes = gateway.scenes(HomeAssistantEndpoint.parse(current.address), current.token)
        checkGeneration(generation)
        HomeSceneSnapshot(current.visible(), scenes, generation).also { listed = it }
    }

    suspend fun offer(snapshot: HomeSceneSnapshot, scene: HomeScene): HomeSceneApproval = mutex.withLock {
        checkGeneration(snapshot.generation)
        val current = load() ?: throw HomeSceneException(HomeSceneProblem.CHANGED)
        if (current.receipt?.needsReview == true) throw HomeSceneException(HomeSceneProblem.REVIEW_PENDING)
        if (listed !== snapshot || current.revision != snapshot.connection.revision ||
            !current.allowActivation || !scene.available || scene !in snapshot.scenes
        ) {
            throw HomeSceneException(HomeSceneProblem.CHANGED)
        }
        HomeSceneApproval(current.revision, UUID.randomUUID().toString(), scene).also { offered = it }
    }

    suspend fun activate(approval: HomeSceneApproval): HomeSceneReceipt = mutex.withLock {
        val generation = captureGeneration()
        val current = load() ?: throw HomeSceneException(HomeSceneProblem.CHANGED)
        if (current.revision != approval.revision || !current.allowActivation) {
            throw HomeSceneException(HomeSceneProblem.CHANGED)
        }
        current.receipt?.takeIf { it.approvalId == approval.id }?.let { return@withLock it.visible() }
        if (current.receipt?.needsReview == true) throw HomeSceneException(HomeSceneProblem.REVIEW_PENDING)
        if (offered !== approval || listed?.connection?.revision != approval.revision || listed?.generation != generation) {
            throw HomeSceneException(HomeSceneProblem.CHANGED)
        }
        val started = HomeSceneReceipt(approval.id, approval.scene.title, HomeSceneDelivery.IN_PROGRESS)
        offered = null
        persist(current.withReceipt(started), generation)
        checkGeneration(generation)
        val result = gateway.activate(HomeAssistantEndpoint.parse(current.address), current.token, approval.scene.id)
        val receipt = started.copy(delivery = result)
        persist(current.withReceipt(receipt), generation)
        receipt.visible()
    }

    suspend fun acknowledge(revision: String, receiptId: String): HomeSceneConnection = mutex.withLock {
        val generation = captureGeneration()
        val current = load() ?: throw HomeSceneException(HomeSceneProblem.CHANGED)
        val receipt = current.receipt?.takeIf { it.approvalId == receiptId && it.needsReview }
            ?: throw HomeSceneException(HomeSceneProblem.CHANGED)
        if (current.revision != revision) throw HomeSceneException(HomeSceneProblem.CHANGED)
        val updated = current.withReceipt(receipt.copy(delivery = HomeSceneDelivery.RESOLVED))
        persist(updated, generation)
        forgetList()
        updated.visible()
    }

    private fun forgetList() {
        listed = null
        offered = null
    }

    private suspend fun load(): Stored? = withContext(Dispatchers.IO) {
        if (!file.exists()) return@withContext null
        try {
            if (file.length() !in 1..MAX_FILE_BYTES) throw HomeSceneException(HomeSceneProblem.STORAGE)
            val encrypted = file.readText()
            if (!encrypted.startsWith(ENCRYPTED_PREFIX)) throw HomeSceneException(HomeSceneProblem.STORAGE)
            val text = cipher.decryptOrNull(encrypted) ?: throw HomeSceneException(HomeSceneProblem.STORAGE)
            AppJson.decodeFromString(Stored.serializer(), text)
        } catch (_: IOException) {
            throw HomeSceneException(HomeSceneProblem.STORAGE)
        } catch (_: SerializationException) {
            throw HomeSceneException(HomeSceneProblem.STORAGE)
        }
    }

    private suspend fun persist(record: Stored, generation: Long) = withContext(Dispatchers.IO) {
        val encoded = cipher.encrypt(AppJson.encodeToString(Stored.serializer(), record))
        if (!encoded.startsWith(ENCRYPTED_PREFIX)) throw HomeSceneException(HomeSceneProblem.STORAGE)
        checkGeneration(generation)
        try {
            AtomicFileStore.writeText(file, encoded)
        } catch (_: IOException) {
            throw HomeSceneException(HomeSceneProblem.STORAGE)
        }
    }

    private fun captureGeneration(): Long = ProcessWriteGate.generation.also(::checkGeneration)

    private fun checkGeneration(generation: Long) {
        if (ProcessWriteGate.restoring || ProcessWriteGate.generation != generation) {
            throw HomeSceneException(HomeSceneProblem.CHANGED)
        }
    }

    @Serializable
    private class Stored(
        val address: String,
        val token: String,
        val revision: String,
        val allowActivation: Boolean,
        val receipt: HomeSceneReceipt? = null,
    ) {
        fun visible() = HomeSceneConnection(address, revision, allowActivation, receipt?.visible())

        fun withReceipt(value: HomeSceneReceipt) = Stored(address, token, revision, allowActivation, value)
    }

    private companion object {
        const val ENCRYPTED_PREFIX = "enc_v1:"
        const val MAX_FILE_BYTES = 64 * 1024L
    }
}

private fun HomeSceneReceipt.visible(): HomeSceneReceipt =
    if (delivery == HomeSceneDelivery.IN_PROGRESS) copy(delivery = HomeSceneDelivery.UNKNOWN) else this
