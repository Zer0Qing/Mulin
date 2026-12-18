package io.zer0.muse.ui.chat

import io.zer0.common.AppJson
import io.zer0.muse.data.session.MessageOutboxEntity
import kotlinx.serialization.json.Json
import kotlin.uuid.Uuid

internal data class RestoredSend(
    val row: MessageOutboxEntity,
    val userId: Uuid,
    val assistantId: Uuid,
    val images: List<String>,
    val payload: ChatOutboxPayload?,
)

internal data class PendingSendRecovery(val send: RestoredSend?, val skipped: Int)

// 旧版无负载时保留原路由。已有字段损坏不能按缺省值发送，尤其不能静默去掉图片。
private val submittedJson = Json(AppJson) {
    isLenient = false
    coerceInputValues = false
}

internal fun MessageOutboxEntity.restoreSubmittedSend(): RestoredSend? {
    val userId = Uuid.parseOrNull(userMessageId) ?: return null
    val assistantId = Uuid.parseOrNull(assistantMessageId) ?: return null
    // 落库按 UUID 的规范字符串严格比对，能解析但不能按原键回写的记录也不能占住队首。
    if (userId.toString() != userMessageId || assistantId.toString() != assistantMessageId) return null
    if (id.isBlank() || userId == assistantId || queueOrder != null || id.startsWith("edit/")) return null
    return try {
        val images = submittedJson.decodeFromString<List<String>>(imageBase64Json)
        if (images.any(String::isBlank)) return null
        val payload = payloadJson?.let { submittedJson.decodeFromString<ChatOutboxPayload>(it) }
        RestoredSend(this, userId, assistantId, images, payload)
    } catch (error: IllegalArgumentException) {
        // 解码异常可能包含原文，调用方只汇总未恢复的条数，原记录留在库中。
        io.zer0.common.Logger.w("ChatVM", "Incomplete pending send: ${error.javaClass.simpleName}")
        null
    }
}

internal fun nextSubmittedSend(rows: List<MessageOutboxEntity>): PendingSendRecovery {
    rows.forEachIndexed { index, row ->
        val send = row.restoreSubmittedSend()
        if (send != null) return PendingSendRecovery(send, index)
    }
    return PendingSendRecovery(null, rows.size)
}

/** 建会话与首条消息送达分两步：记下请求号、会话号和首发回执。 */
internal data class FirstSendCheckpoint(
    val requestId: String,
    val sessionId: String,
    val sessionCreated: Boolean = false,
    val firstSendReceipt: String? = null,
) {
    fun withSession(created: String): FirstSendCheckpoint = copy(sessionId = created, sessionCreated = true)

    fun withReceipt(receipt: String): FirstSendCheckpoint = copy(firstSendReceipt = receipt)
}

internal sealed interface FirstSendRecoveryPlan {
    /** 首发回执已在，绝不重复补发。 */
    data object Complete : FirstSendRecoveryPlan

    /** 对不上已有会话或回执先核对，不新建也不发送。 */
    data object VerifyFirst : FirstSendRecoveryPlan

    /** 找到已有会话，只补发缺的首条消息。 */
    data class SendFirstMessageOnly(val requestId: String, val sessionId: String) : FirstSendRecoveryPlan

    /** 核对确认会话尚不存在，先建会话再送首条消息。 */
    data class CreateSessionThenSend(val requestId: String) : FirstSendRecoveryPlan
}

/**
 * 重启后的恢复判断：有首发回执或服务端已收（deliveredRequestIds）就完成，不重复生成任务；
 * 能找到已有会话时只补缺的一步；找不到会话时先核对，核对确认不存在（verifiedAbsent）才创建。
 */
internal fun planFirstSendRecovery(
    checkpoint: FirstSendCheckpoint,
    foundSessionId: String?,
    deliveredRequestIds: Set<String> = emptySet(),
    verifiedAbsent: Boolean = false,
): FirstSendRecoveryPlan = when {
    checkpoint.firstSendReceipt != null || checkpoint.requestId in deliveredRequestIds -> FirstSendRecoveryPlan.Complete
    checkpoint.sessionCreated && foundSessionId != null && foundSessionId == checkpoint.sessionId ->
        FirstSendRecoveryPlan.SendFirstMessageOnly(checkpoint.requestId, foundSessionId)
    foundSessionId != null -> FirstSendRecoveryPlan.VerifyFirst
    verifiedAbsent -> FirstSendRecoveryPlan.CreateSessionThenSend(checkpoint.requestId)
    else -> FirstSendRecoveryPlan.VerifyFirst
}
