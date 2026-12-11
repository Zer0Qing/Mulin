package io.zer0.memory.summary

import androidx.room.withTransaction
import io.zer0.common.Logger
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

/**
 * 会话上下文检查点的读取与有效性判定。
 *
 * 检查点本身只是一行数据；真正决定"它还算不算数"的是它引用的历史是否还在。
 * 这里把判定收敛到一处，避免每个调用方各自实现一套（并各自漏掉边界情况）。
 */
class ContextCheckpointReader(
    private val db: MemoryDb,
) {
    private fun dao(): ContextCheckpointDao = db.contextCheckpointDao()

    private val json = Json { ignoreUnknownKeys = true }

    /** 读取某会话**仍可用**的检查点（已失效的返回 null）。 */
    suspend fun get(sessionId: String?): ContextCheckpointEntity? =
        getIncludingInvalid(sessionId)?.takeIf { it.invalidatedAt == null }

    /** 读取原始检查点（含已失效记录，供界面说明失效原因）。 */
    suspend fun getIncludingInvalid(sessionId: String?): ContextCheckpointEntity? =
        sessionId?.takeIf { it.isNotBlank() }?.let { dao().get(it) }

    /**
     * 读取检查点并校验它引用的边界与来源消息是否仍在给定历史里。
     *
     * - 检查点不存在或已失效 → null
     * - [ContextCheckpointEntity.lastCoveredMessageId] 为空 → 无从校验，退回"按 seq 边界"使用
     *   （消息 id 在极旧数据里可能不是 UUID，此时 [ContextCheckpointEntity.coveredSeq] 仍是有效上界）
     * - 边界消息已不在历史中 → **判定作废并标记**：历史被改动过（删除/清空/回滚），
     *   继续用这份摘要会把"已经不在上下文里的内容"又说成发生过，属于丢历史，宁可不用
     * - [ContextCheckpointEntity.sourceMessageIdsJson] 非空时，任何一条来源消息不在历史中
     *   → 同样判定作废；这覆盖了"删除的不是边界，而是摘要中间某条原话"的情况
     *
     * 失效采用标记而不是物理删除：界面需要能解释"旧摘要为什么不能用了"；
     * 读取方用 [get] / [getValid] 只会拿到仍有效的记录，不会误用。
     *
     * @param knownMessageIds 当前会话**完整**历史中可见的消息 id（字符串形式）。
     *   只传分页窗口会把窗口外的来源误判成已删除 —— 调用方必须先加载全量历史。
     */
    suspend fun getValid(
        sessionId: String?,
        knownMessageIds: Collection<String>,
        expected: ContextCheckpointEntity? = null,
    ): ContextCheckpointEntity? {
        val entity = getIncludingInvalid(sessionId) ?: return null
        if (expected != null && entity != expected) return null
        if (entity.invalidatedAt != null) return null
        val boundaryId = entity.lastCoveredMessageId.orEmpty()
        val boundaryStillPresent = boundaryId.isBlank() || boundaryId in knownMessageIds
        if (!boundaryStillPresent) {
            invalidate(entity.sessionId, REASON_SOURCE_MISSING)
            return null
        }
        val sourceIds = sourceMessageIds(entity)
        if (sourceIds.isNotEmpty()) {
            val missing = sourceIds.firstOrNull { it !in knownMessageIds }
            if (missing != null) {
                Logger.w(TAG, "checkpoint source message missing: session=${entity.sessionId} message=$missing")
                invalidate(entity.sessionId, REASON_SOURCE_MISSING)
                return null
            }
        }
        return entity
    }

    /** 解析来源消息 id 集合；格式损坏按"无法证明来源"处理（失效，不猜测）。 */
    suspend fun sourceMessageIds(sessionId: String): List<String> {
        val entity = getIncludingInvalid(sessionId) ?: return emptyList()
        return sourceMessageIds(entity)
    }

    private fun sourceMessageIds(entity: ContextCheckpointEntity): List<String> {
        val raw = entity.sourceMessageIdsJson.trim()
        if (raw.isEmpty() || raw == "[]") return emptyList()
        return try {
            json.decodeFromString(ListSerializer(String.serializer()), raw)
        } catch (t: Throwable) {
            Logger.w(TAG, "checkpoint source ids json corrupt: session=${entity.sessionId}", t)
            // 解析不出就无法证明摘要来源；交给 getValid 按"来源缺失"失效，不能当作"没有来源集合"放行。
            listOf(CORRUPT_SOURCE_MARKER)
        }
    }

    /** 标记检查点失效（幂等：已失效的记录不会重复写）。 */
    suspend fun invalidate(sessionId: String, reason: String, at: Long = System.currentTimeMillis()) {
        dao().markInvalid(sessionId, at, reason)
    }

    /**
     * 写入检查点。
     *
     * 覆盖式：同一会话只保留一条，新一次压缩把旧检查点与新增区间一起改写成新的。
     */
    suspend fun put(entity: ContextCheckpointEntity) {
        db.withTransaction { dao().upsert(entity) }
    }

    /** 删除某会话的检查点（会话删除 / 历史清空时调用）。 */
    suspend fun clear(sessionId: String) {
        db.withTransaction { dao().deleteById(sessionId) }
    }

    private companion object {
        const val TAG = "ContextCheckpointReader"
        const val REASON_SOURCE_MISSING = "source_missing"
        const val CORRUPT_SOURCE_MARKER = "__corrupt_source_metadata__"
    }
}
