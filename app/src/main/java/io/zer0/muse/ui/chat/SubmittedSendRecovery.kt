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
