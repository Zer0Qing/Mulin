package io.zer0.muse.ui.agentbot

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID

/**
 * 单条消息跨页面交办的一次性传递总线。
 *
 * 只携带目标助手与数据库原始会话/消息标识（保留非 UUID 历史 ID），
 * 目标助手专聊绑定完成后按目标身份校验并消费，避免切换助手或页面重建时误展开。
 * 请求带短期有效期；重复提交同一来源不会延长首次有效期，失败或返回时应主动清除。
 */
internal data class PendingMessageHandoffRequest(
    val requestId: String,
    val targetAssistantId: String,
    val sourceSessionId: String,
    val sourceMessageId: String,
    val sourceBranchKey: String = "",
    val sourceVariantGroupId: String? = null,
    val sourceVariantIndex: Int = 0,
    val sourceVariantCount: Int = 1,
    val sourceSeq: Long = 0L,
    val expiresAtNanos: Long = 0L,
    val version: String = "",
    val sourceAssistantId: String = "",
    val generation: Long = io.zer0.common.ProcessWriteGate.generation,
    val destination: io.zer0.muse.data.agentbot.HandoffDestination? = null,
)

internal object PendingMessageHandoffBus {
    private const val DEFAULT_TTL_NANOS = 30_000_000_000L

    private val _pending = MutableStateFlow<PendingMessageHandoffRequest?>(null)
    val pending: StateFlow<PendingMessageHandoffRequest?> = _pending.asStateFlow()

    @Synchronized
    fun publish(
        targetAssistantId: String,
        sourceSessionId: String,
        sourceMessageId: String,
        sourceBranchKey: String = "",
        sourceVariantGroupId: String? = null,
        sourceVariantIndex: Int = 0,
        sourceVariantCount: Int = 1,
        sourceSeq: Long = 0L,
        nowNanos: Long = System.nanoTime(),
        ttlNanos: Long = DEFAULT_TTL_NANOS,
        version: String = "",
        sourceAssistantId: String = "",
        generation: Long = io.zer0.common.ProcessWriteGate.generation,
        destination: io.zer0.muse.data.agentbot.HandoffDestination? = null,
    ): Boolean {
        if (targetAssistantId.isBlank() || sourceSessionId.isBlank() || sourceMessageId.isBlank()) return false
        if (ttlNanos <= 0L || io.zer0.common.ProcessWriteGate.restoring || generation != io.zer0.common.ProcessWriteGate.generation) {
            return false
        }
        if (destination != null && (destination.generation != generation || destination.origin.sourceSessionId != sourceSessionId ||
                destination.origin.sourceMessageId != sourceMessageId || destination.origin.targetAssistantId != targetAssistantId)
        ) return false
        val current = _pending.value
        if (current != null && !isExpired(current, nowNanos) &&
            current.targetAssistantId == targetAssistantId &&
            current.sourceSessionId == sourceSessionId &&
            current.sourceMessageId == sourceMessageId &&
            current.sourceAssistantId == sourceAssistantId && current.version == version &&
            current.generation == generation && current.destination == destination &&
            current.sourceBranchKey == sourceBranchKey
        ) {
            return true
        }
        if (current != null && !isExpired(current, nowNanos)) return false
        _pending.value = PendingMessageHandoffRequest(
            requestId = UUID.randomUUID().toString(),
            targetAssistantId = targetAssistantId,
            sourceSessionId = sourceSessionId,
            sourceMessageId = sourceMessageId,
            sourceBranchKey = sourceBranchKey,
            sourceVariantGroupId = sourceVariantGroupId,
            sourceVariantIndex = sourceVariantIndex,
            sourceVariantCount = sourceVariantCount,
            sourceSeq = sourceSeq,
            expiresAtNanos = nowNanos + ttlNanos,
            version = version,
            sourceAssistantId = sourceAssistantId,
            generation = generation,
            destination = destination,
        )
        return true
    }

    fun consumeFor(
        assistantId: String,
        nowNanos: Long = System.nanoTime(),
        requestId: String? = null,
    ): PendingMessageHandoffRequest? {
        val current = _pending.value ?: return null
        if (isExpired(current, nowNanos)) {
            _pending.compareAndSet(current, null)
            return null
        }
        if (current.targetAssistantId != assistantId || (requestId != null && current.requestId != requestId)) return null
        return if (_pending.compareAndSet(current, null)) current else null
    }

    fun clear() {
        _pending.value = null
    }

    fun clearRequest(requestId: String) {
        val request = _pending.value ?: return
        if (request.requestId == requestId) _pending.compareAndSet(request, null)
    }

    private fun isExpired(request: PendingMessageHandoffRequest, nowNanos: Long): Boolean =
        nowNanos - request.expiresAtNanos >= 0 || io.zer0.common.ProcessWriteGate.restoring ||
            request.generation != io.zer0.common.ProcessWriteGate.generation
}
