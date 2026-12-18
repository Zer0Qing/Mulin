package io.zer0.muse.data.review

import io.zer0.common.AppJson
import io.zer0.common.Logger
import io.zer0.muse.data.AtomicFileStore
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable

@Serializable
internal data class MessageReviewFile(
    val records: List<MessageReviewRecord> = emptyList(),
)

/**
 * 复核记录的文件持久化。
 *
 * 不新增数据库表：记录落在一个小的原子 JSON 文件里，按 spaceId/sessionId 读取，
 * 同一来源消息 + 同一复核助手只保留最新一条，总数有上限。
 */
internal class MessageReviewStore(private val file: File) {
    private val mutex = Mutex()
    private var cached: List<MessageReviewRecord>? = null

    suspend fun list(spaceId: String, sessionId: String): List<MessageReviewRecord> = withContext(Dispatchers.IO) {
        mutex.withLock {
            read().filter { it.spaceId == spaceId && it.sessionId == sessionId }
                .sortedBy { it.createdAt }
        }
    }

    suspend fun save(record: MessageReviewRecord): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            val current = read()
            val next = (current.filterNot { existing ->
                existing.id == record.id ||
                    (existing.spaceId == record.spaceId &&
                        existing.sessionId == record.sessionId &&
                        existing.sourceDisplayId == record.sourceDisplayId &&
                        existing.targetAssistantId == record.targetAssistantId)
            } + record).sortedBy { it.createdAt }.takeLast(MAX_RECORDS)
            val encoded = runCatching {
                AppJson.encodeToString(MessageReviewFile.serializer(), MessageReviewFile(next))
            }.getOrNull() ?: return@withLock false
            val written = runCatching {
                AtomicFileStore.writeText(file, encoded)
            }.onFailure { error ->
                Logger.w("MessageReview", "Could not persist message review", error)
            }.isSuccess
            if (!written) return@withLock false
            cached = next
            true
        }
    }

    suspend fun delete(id: String): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            val current = read()
            val next = current.filterNot { it.id == id }
            if (next.size == current.size) return@withLock true
            val encoded = runCatching {
                AppJson.encodeToString(MessageReviewFile.serializer(), MessageReviewFile(next))
            }.getOrNull() ?: return@withLock false
            val written = runCatching {
                AtomicFileStore.writeText(file, encoded)
            }.onFailure { error ->
                Logger.w("MessageReview", "Could not update message review", error)
            }.isSuccess
            if (written) cached = next
            written
        }
    }

    private fun read(): List<MessageReviewRecord> {
        cached?.let { return it }
        if (!file.exists()) {
            cached = emptyList()
            return emptyList()
        }
        val records = runCatching {
            AppJson.decodeFromString(MessageReviewFile.serializer(), file.readText()).records
        }.onFailure { error ->
            Logger.w("MessageReview", "Could not read stored message reviews", error)
        }.getOrNull()
        val result = records?.filter { it.id.isNotBlank() }?.sortedBy { it.createdAt }?.takeLast(MAX_RECORDS).orEmpty()
        cached = result
        return result
    }

    private companion object {
        const val MAX_RECORDS = 128
    }
}
