package io.zer0.muse.data.memory

import io.zer0.common.Logger
import io.zer0.memory.summary.ContextCheckpointDao
import io.zer0.muse.transformer.CompressionSummaryStore

/**
 * 消息被删除/编辑后让相关会话摘要失效的窄接口。
 *
 * 为什么单独抽接口：检查点在 MemoryDb（独立 Room 库），而消息在 MuseDb。两个库无法共享
 * 一个事务；调用方必须在消息事务提交的同一段 IO 流程里立即调用本接口，避免"消息没了、
 * 摘要还说自己见过"的窗口。实现自身按 seq 边界做幂等 UPDATE。
 */
fun interface ContextCheckpointInvalidator {
    /**
     * @param sessionId 会话 id
     * @param firstAffectedSeq 被删除/编辑消息中**最小**的 seq（0 = 旧数据未知，按保守处理）
     * @param reason message_deleted / message_edited / truncate
     */
    suspend fun invalidateIfCovered(sessionId: String, firstAffectedSeq: Long, reason: String)
}

/** 生产实现：直接标记 MemoryDb 的 context_checkpoints 行，并清掉进程内摘要缓存。 */
class MemoryContextCheckpointInvalidator(
    private val checkpointDao: ContextCheckpointDao,
) : ContextCheckpointInvalidator {

    override suspend fun invalidateIfCovered(sessionId: String, firstAffectedSeq: Long, reason: String) {
        if (sessionId.isBlank()) return
        val changed = checkpointDao.invalidateIfCovered(
            sessionId = sessionId,
            firstAffectedSeq = firstAffectedSeq.coerceAtLeast(0L),
            invalidatedAt = System.currentTimeMillis(),
            reason = reason,
        )
        if (changed > 0) {
            // 进程内水位线是检查点的派生索引；检查点失效后必须一起清，
            // 否则下一次压缩还会从旧 Entry 复用摘要。
            CompressionSummaryStore.clear(sessionId)
            Logger.i(TAG, "context checkpoint invalidated: session=$sessionId reason=$reason")
        }
    }

    private companion object {
        const val TAG = "ContextCheckpointInvalidator"
    }
}
