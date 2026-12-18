package io.zer0.muse.data.session

import io.zer0.ai.core.CallOutput
import io.zer0.ai.core.CallReceipt
import io.zer0.ai.core.CallSpeaker
import io.zer0.ai.core.CallTranscriptTurn
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.common.AppJson
import io.zer0.common.Logger

internal fun String.decodeCallReceipt(): CallReceipt? = try {
    AppJson.decodeFromString(CallReceipt.serializer(), this)
} catch (error: IllegalArgumentException) {
    Logger.w("LiveCall", "Could not read stored call receipt (${error.javaClass.simpleName}); showing its text")
    null
}

internal fun SessionEntity.canStoreCallReceipt(assistantId: String): Boolean =
    this.assistantId == assistantId && deletedAt == null && !archived && !isAgentSession && !externalA2aSession

internal fun CallReceipt.toHistoryMessage(): UIMessage = UIMessage(
    id = callId,
    role = MessageRole.ASSISTANT,
    content = toPlainText("You", "Assistant").takeIf(String::isNotBlank)?.let { "Voice call\n\n$it" }.orEmpty(),
    createdAt = endedAt,
    callReceipt = this,
)

internal fun CallReceipt.toPlainText(userLabel: String, assistantLabel: String): String = buildList {
    summary?.takeIf(String::isNotBlank)?.let { add(it) }
    turns.filter { it.text.isNotBlank() }.forEach { turn ->
        val speaker = when (turn.role) {
            CallSpeaker.USER -> userLabel
            CallSpeaker.ASSISTANT -> assistantLabel
        }
        add("$speaker: ${turn.text}")
    }
    outputs.forEach { output ->
        add((listOf(output.title) + output.items.map { "- $it" }).joinToString("\n"))
    }
}.joinToString("\n\n")

/**
 * 撤权后不展开原录音与逐字原话：未获授权时返回空列表，调用方只展示摘要与已确认任务。
 */
internal fun CallReceipt.expandableTurns(verbatimApproved: Boolean): List<CallTranscriptTurn> =
    if (verbatimApproved) turns.filter { it.text.isNotBlank() } else emptyList()

/** 仅移除逐字稿：保留时长、摘要与已确认任务，供用户收回原话留存。 */
internal fun CallReceipt.withoutTranscript(): CallReceipt = copy(turns = emptyList())

/** 是否还有可移除的逐字稿内容。 */
internal fun CallReceipt.hasRemovableTranscript(): Boolean = turns.any { it.text.isNotBlank() }

/** 同消息版本守卫：内存里用户点开的那一版必须与库里的正文和回执一致。 */
internal fun callReceiptRemovalVersionMatches(
    source: CallReceipt?,
    sourceContent: String,
    stored: CallReceipt?,
    storedContent: String,
): Boolean = source != null && stored != null && source == stored && sourceContent == storedContent

/** 已确认任务转成可存入卡片库的正文；重复保存由卡片库的幂等 id 去重。 */
internal fun CallOutput.toCardContent(): String =
    (listOf("## $title") + items.map { "- $it" }).joinToString("\n")

/** 卡片库幂等 id 的来源：回执身份，和会话里直接存卡用的是同一个来源 id，重复保存不会多一份。 */
internal fun CallOutput.cardSourceKey(receipt: CallReceipt): String = receipt.callId.toString()
