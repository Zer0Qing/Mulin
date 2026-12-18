package io.zer0.muse.data.agentbot

import io.zer0.common.Logger
import io.zer0.muse.data.session.ReplyTextKind
import io.zer0.muse.data.session.classifyReplyText
import io.zer0.muse.data.session.explicitlyAllowsNoText
import io.zer0.muse.ui.common.chat.replyBodyForClassification

/**
 * 回复送达三阶段状态：明确区分模型结束、正文可读与已送达对话，避免把流结束误判成正文已送达。
 */
enum class ReplyDeliveryState {
    MODEL_ENDED,
    BODY_READABLE,
    DELIVERED;

    val isReadableToUser: Boolean
        get() = this == BODY_READABLE || this == DELIVERED

    val isConfirmedDelivered: Boolean
        get() = this == DELIVERED
}

/**
 * 唤醒来源：区分用户问答、主动转述与工具续轮，供送达结果分类使用。
 */
enum class WakeSource {
    USER_QUESTION,
    PROACTIVE_RELAY,
    TOOL_RESULT,
}

/**
 * 唤醒送达结果：主动沉默、仅进度与回复丢失分开记录。
 */
enum class WakeDeliveryOutcome {
    DELIVERED,
    SILENT_BY_POLICY,
    PROGRESS_ONLY,
    MISSING_REPLY,
    FOLLOW_UP_FAILED,
}

/**
 * 单次唤醒的送达结论：是否写失败与是否允许展示草稿。
 */
data class WakeDeliveryVerdict(
    val source: WakeSource,
    val outcome: WakeDeliveryOutcome,
    val writeFailure: Boolean,
    val exposePrivateDraft: Boolean,
)

/**
 * 单次补正文评估原因。
 */
enum class BodyFollowUpReason {
    USER_CANCELLED,
    FOLLOW_UP_LIMIT_REACHED,
    VALID_BODY_ALREADY_PRESENT,
    USER_REQUESTED_SILENCE,
    EMPTY_BODY,
    THINKING_ONLY,
    EMOJI_ONLY,
    TOOL_RESULT_ONLY,
    STREAM_INTERRUPTED,
}

/**
 * 补正文资格判定输入。
 */
data class BodyFollowUpInput(
    val rawAssistantText: String,
    val userText: String,
    val hasThinkingOnly: Boolean = false,
    val hasCompletedToolResults: Boolean = false,
    val hasVisiblePayload: Boolean = false,
    val streamInterrupted: Boolean = false,
    val userCancelled: Boolean = false,
    val allowsSilenceByPolicy: Boolean = false,
    val followUpAttemptCount: Int = 0,
) {
    init {
        require(followUpAttemptCount >= 0) { "followUpAttemptCount must be non-negative" }
    }
}

/**
 * 补正文判定结果：补正文轮次严格禁止重跑工具，且至多执行一次。
 */
data class BodyFollowUpDecision(
    val shouldRunFollowUp: Boolean,
    val reason: BodyFollowUpReason,
    val deliveryState: ReplyDeliveryState,
    val allowToolExecution: Boolean,
    val nextAttemptCount: Int,
)

/**
 * 可恢复对话记录中的单条原始消息，按助手与会话双键隔离。
 */
data class RecoverableChatMessage(
    val messageId: String,
    val assistantId: String,
    val sessionId: String,
    val role: String,
    val content: String,
    val createdAtMs: Long,
) {
    init {
        require(messageId.isNotBlank()) { "messageId is required" }
        require(assistantId.isNotBlank()) { "assistantId is required" }
        require(sessionId.isNotBlank()) { "sessionId is required" }
    }
}

/**
 * 按沉默时间切分的连续对话片段，保留原始消息引用。
 */
data class ConversationSegment(
    val segmentId: String,
    val assistantId: String,
    val sessionId: String,
    val messages: List<RecoverableChatMessage>,
    val startTimestampMs: Long,
    val endTimestampMs: Long,
    val startMessageId: String,
    val endMessageId: String,
) {
    val messageCount: Int
        get() = messages.size
}

/**
 * 同一助手会话内的滚动摘要检查点，切换模型或中断后台后可复用且不删原文。
 */
data class RollingSummaryCheckpoint(
    val checkpointId: String,
    val assistantId: String,
    val sessionId: String,
    val coveredSegmentIds: List<String>,
    val coveredThroughMessageId: String,
    val coveredThroughTimestampMs: Long,
    val coveredMessageCount: Int,
    val summaryText: String,
    val modelId: String,
    val updatedAtMs: Long,
)

/**
 * 滚动摘要未更新或回退原因。
 */
enum class SummaryFallbackReason {
    NONE,
    MEMORY_DISABLED,
    SUMMARY_GENERATOR_FAILED,
    SUMMARY_INTERRUPTED,
    BELOW_TRIGGER_THRESHOLD,
}

/**
 * 可恢复对话上下文视图：摘要预算与近期窗口预算分离，且始终保留全部原始消息供定位查阅。
 */
data class ConversationRecoveryContext(
    val assistantId: String,
    val sessionId: String,
    val segments: List<ConversationSegment>,
    val activeCheckpoint: RollingSummaryCheckpoint?,
    val recentWindowMessages: List<RecoverableChatMessage>,
    val originalMessagesPreserved: List<RecoverableChatMessage>,
    val fallbackReason: SummaryFallbackReason,
    val summaryBudgetChars: Int,
    val recentWindowBudgetChars: Int,
) {
    fun findOriginalMessage(messageId: String): RecoverableChatMessage? =
        originalMessagesPreserved.firstOrNull { it.messageId == messageId }
}

/**
 * 片段滚动摘要生成器接口，调用方可在测试或运行时注入模型实现。
 */
fun interface SegmentSummaryGenerator {
    fun summarize(
        previousSummary: String?,
        segmentsToSummarize: List<ConversationSegment>,
        maxChars: Int,
    ): String
}

object BotConversationRecoveryContract {
    private const val TAG = "BotConversationRecovery"

    const val MAX_BODY_FOLLOW_UP_ATTEMPTS = 1
    const val DEFAULT_IDLE_GAP_MS = 55 * 60 * 1000L
    const val DEFAULT_SUMMARY_TRIGGER_MESSAGE_COUNT = 20
    const val DEFAULT_SUMMARY_BUDGET_CHARS = 1_200
    const val DEFAULT_RECENT_WINDOW_BUDGET_CHARS = 4_000
    const val DEFAULT_RECENT_WINDOW_MAX_MESSAGES = 12

    /**
     * 校验回复送达状态推进，确保必须先确认正文可读再进入已送达。
     */
    fun advanceDeliveryState(
        current: ReplyDeliveryState,
        bodyReadable: Boolean,
        committedToConversation: Boolean,
        userCancelled: Boolean = false,
    ): ReplyDeliveryState {
        if (userCancelled) return ReplyDeliveryState.MODEL_ENDED
        return when (current) {
            ReplyDeliveryState.MODEL_ENDED -> when {
                bodyReadable && committedToConversation -> ReplyDeliveryState.DELIVERED
                bodyReadable -> ReplyDeliveryState.BODY_READABLE
                else -> ReplyDeliveryState.MODEL_ENDED
            }
            ReplyDeliveryState.BODY_READABLE ->
                if (committedToConversation) ReplyDeliveryState.DELIVERED else ReplyDeliveryState.BODY_READABLE
            ReplyDeliveryState.DELIVERED -> ReplyDeliveryState.DELIVERED
        }
    }

    /**
     * 判定是否需要触发单次仅补正文轮次：
     * - 用户取消立即终止；
     * - 已有可读短回复或可见载荷直接进入 BODY_READABLE；
     * - 用户明确要求沉默或仅表情时不补正文；
     * - 空正文、仅思考、仅表情、仅工具结果、流中断时至多补一次正文，且绝不重新执行已完成工具。
     */
    fun evaluateBodyFollowUp(input: BodyFollowUpInput): BodyFollowUpDecision {
        if (input.userCancelled) {
            return BodyFollowUpDecision(
                shouldRunFollowUp = false,
                reason = BodyFollowUpReason.USER_CANCELLED,
                deliveryState = ReplyDeliveryState.MODEL_ENDED,
                allowToolExecution = false,
                nextAttemptCount = input.followUpAttemptCount,
            )
        }
        val classifiedBody = replyBodyForClassification(input.rawAssistantText)
        val textKind = classifyReplyText(classifiedBody)
        if ((!input.streamInterrupted && textKind == ReplyTextKind.BODY) || input.hasVisiblePayload) {
            return BodyFollowUpDecision(
                shouldRunFollowUp = false,
                reason = BodyFollowUpReason.VALID_BODY_ALREADY_PRESENT,
                deliveryState = ReplyDeliveryState.BODY_READABLE,
                allowToolExecution = false,
                nextAttemptCount = input.followUpAttemptCount,
            )
        }
        if (input.allowsSilenceByPolicy || explicitlyAllowsNoText(input.userText)) {
            return BodyFollowUpDecision(
                shouldRunFollowUp = false,
                reason = BodyFollowUpReason.USER_REQUESTED_SILENCE,
                deliveryState = ReplyDeliveryState.BODY_READABLE,
                allowToolExecution = false,
                nextAttemptCount = input.followUpAttemptCount,
            )
        }
        if (input.followUpAttemptCount >= MAX_BODY_FOLLOW_UP_ATTEMPTS) {
            return BodyFollowUpDecision(
                shouldRunFollowUp = false,
                reason = BodyFollowUpReason.FOLLOW_UP_LIMIT_REACHED,
                deliveryState = ReplyDeliveryState.MODEL_ENDED,
                allowToolExecution = false,
                nextAttemptCount = input.followUpAttemptCount,
            )
        }

        val missingReason = when {
            input.streamInterrupted -> BodyFollowUpReason.STREAM_INTERRUPTED
            textKind == ReplyTextKind.EMOJI -> BodyFollowUpReason.EMOJI_ONLY
            input.hasCompletedToolResults -> BodyFollowUpReason.TOOL_RESULT_ONLY
            input.hasThinkingOnly || hasHiddenMarkupOnly(input.rawAssistantText, classifiedBody) ->
                BodyFollowUpReason.THINKING_ONLY
            else -> BodyFollowUpReason.EMPTY_BODY
        }
        return BodyFollowUpDecision(
            shouldRunFollowUp = true,
            reason = missingReason,
            deliveryState = ReplyDeliveryState.MODEL_ENDED,
            allowToolExecution = false,
            nextAttemptCount = input.followUpAttemptCount + 1,
        )
    }

    // 断流前已显示的正文保留在原分支，只有缺正文时才允许自动补答。
    fun missingBody(input: BodyFollowUpInput): BodyFollowUpDecision {
        val visible = evaluateBodyFollowUp(input.copy(streamInterrupted = false))
        return if (input.streamInterrupted && visible.shouldRunFollowUp) evaluateBodyFollowUp(input) else visible
    }

    /**
     * 归类一次唤醒的送达结果：
     * - 已确认送达或已有可见正文 -> DELIVERED；
     * - 主动转述允许沉默且模型无话 -> SILENT_BY_POLICY，不写失败；
     * - 已有工具结果但无正文且未发起补正文 -> PROGRESS_ONLY，不写失败；
     * - 已尝试补正文仍无正文 -> FOLLOW_UP_FAILED，写失败；
     * - 其余缺正文 -> MISSING_REPLY，写失败。
     * 任何结果都不展示私有草稿。
     */
    fun wakeDeliveryVerdict(
        source: WakeSource,
        delivered: Boolean,
        followUpAttempted: Boolean,
        hasCompletedToolResults: Boolean,
        hasBody: Boolean,
        stopReason: BodyFollowUpReason = BodyFollowUpReason.VALID_BODY_ALREADY_PRESENT,
    ): WakeDeliveryVerdict {
        if (delivered || hasBody) {
            return WakeDeliveryVerdict(source, WakeDeliveryOutcome.DELIVERED, writeFailure = false, exposePrivateDraft = false)
        }
        if (source == WakeSource.PROACTIVE_RELAY && stopReason == BodyFollowUpReason.USER_REQUESTED_SILENCE) {
            return WakeDeliveryVerdict(source, WakeDeliveryOutcome.SILENT_BY_POLICY, writeFailure = false, exposePrivateDraft = false)
        }
        if (!followUpAttempted && hasCompletedToolResults) {
            return WakeDeliveryVerdict(source, WakeDeliveryOutcome.PROGRESS_ONLY, writeFailure = false, exposePrivateDraft = false)
        }
        if (followUpAttempted) {
            return WakeDeliveryVerdict(source, WakeDeliveryOutcome.FOLLOW_UP_FAILED, writeFailure = true, exposePrivateDraft = false)
        }
        return WakeDeliveryVerdict(source, WakeDeliveryOutcome.MISSING_REPLY, writeFailure = true, exposePrivateDraft = false)
    }

    /**
     * 按沉默时间间隔将同一助手同一会话的消息切分为有序片段；严格隔离其他助手与会话的消息。
     */
    fun splitConversationSegments(
        assistantId: String,
        sessionId: String,
        messages: List<RecoverableChatMessage>,
        idleGapMs: Long = DEFAULT_IDLE_GAP_MS,
    ): List<ConversationSegment> {
        require(assistantId.isNotBlank()) { "assistantId is required" }
        require(sessionId.isNotBlank()) { "sessionId is required" }
        require(idleGapMs > 0L) { "idleGapMs must be positive" }

        val isolated = isolateAndOrderMessages(assistantId, sessionId, messages)
        if (isolated.isEmpty()) return emptyList()

        val groups = mutableListOf<MutableList<RecoverableChatMessage>>()
        for (message in isolated) {
            val currentGroup = groups.lastOrNull()
            if (currentGroup == null) {
                groups += mutableListOf(message)
            } else {
                val gap = message.createdAtMs - currentGroup.last().createdAtMs
                if (gap >= idleGapMs) {
                    groups += mutableListOf(message)
                } else {
                    currentGroup += message
                }
            }
        }
        return groups.mapIndexed { index, group ->
            val first = group.first()
            val last = group.last()
            ConversationSegment(
                segmentId = "$assistantId:$sessionId:seg-${index + 1}",
                assistantId = assistantId,
                sessionId = sessionId,
                messages = group.toList(),
                startTimestampMs = first.createdAtMs,
                endTimestampMs = last.createdAtMs,
                startMessageId = first.messageId,
                endMessageId = last.messageId,
            )
        }
    }

    /**
     * 构建可恢复对话上下文与滚动摘要检查点：
     * - 严格按 (assistantId, sessionId) 隔离消息与历史检查点；
     * - 禁用记忆、摘要中断或摘要生成失败时平滑降级，不丢原文且保留近期窗口继续办事；
     * - 摘要预算与近期窗口预算独立控制。
     */
    fun buildRecoverableConversationContext(
        assistantId: String,
        sessionId: String,
        allMessages: List<RecoverableChatMessage>,
        previousCheckpoint: RollingSummaryCheckpoint? = null,
        memoryEnabled: Boolean = true,
        summaryInterrupted: Boolean = false,
        modelId: String = "",
        idleGapMs: Long = DEFAULT_IDLE_GAP_MS,
        summaryTriggerMessageCount: Int = DEFAULT_SUMMARY_TRIGGER_MESSAGE_COUNT,
        summaryBudgetChars: Int = DEFAULT_SUMMARY_BUDGET_CHARS,
        recentWindowBudgetChars: Int = DEFAULT_RECENT_WINDOW_BUDGET_CHARS,
        recentWindowMaxMessages: Int = DEFAULT_RECENT_WINDOW_MAX_MESSAGES,
        nowMs: Long = System.currentTimeMillis(),
        summaryGenerator: SegmentSummaryGenerator? = null,
    ): ConversationRecoveryContext {
        require(summaryTriggerMessageCount > 0) { "summaryTriggerMessageCount must be positive" }
        require(summaryBudgetChars > 0) { "summaryBudgetChars must be positive" }
        require(recentWindowBudgetChars > 0) { "recentWindowBudgetChars must be positive" }
        require(recentWindowMaxMessages > 0) { "recentWindowMaxMessages must be positive" }

        val isolated = isolateAndOrderMessages(assistantId, sessionId, allMessages)
        val segments = splitConversationSegments(assistantId, sessionId, isolated, idleGapMs)
        val recentWindow = selectRecentWindow(isolated, recentWindowBudgetChars, recentWindowMaxMessages)
        val validPrevious = previousCheckpoint?.takeIf {
            it.assistantId == assistantId && it.sessionId == sessionId
        }

        if (!memoryEnabled) {
            return ConversationRecoveryContext(
                assistantId = assistantId,
                sessionId = sessionId,
                segments = segments,
                activeCheckpoint = null,
                recentWindowMessages = recentWindow,
                originalMessagesPreserved = isolated,
                fallbackReason = SummaryFallbackReason.MEMORY_DISABLED,
                summaryBudgetChars = summaryBudgetChars,
                recentWindowBudgetChars = recentWindowBudgetChars,
            )
        }

        if (summaryInterrupted) {
            return ConversationRecoveryContext(
                assistantId = assistantId,
                sessionId = sessionId,
                segments = segments,
                activeCheckpoint = validPrevious,
                recentWindowMessages = recentWindow,
                originalMessagesPreserved = isolated,
                fallbackReason = SummaryFallbackReason.SUMMARY_INTERRUPTED,
                summaryBudgetChars = summaryBudgetChars,
                recentWindowBudgetChars = recentWindowBudgetChars,
            )
        }

        val candidates = selectSegmentsForSummary(
            assistantId = assistantId,
            sessionId = sessionId,
            isolated = isolated,
            segments = segments,
            recentWindow = recentWindow,
            previousCheckpoint = validPrevious,
            summaryTriggerMessageCount = summaryTriggerMessageCount,
        )
        if (candidates.isEmpty()) {
            return ConversationRecoveryContext(
                assistantId = assistantId,
                sessionId = sessionId,
                segments = segments,
                activeCheckpoint = validPrevious,
                recentWindowMessages = recentWindow,
                originalMessagesPreserved = isolated,
                fallbackReason = SummaryFallbackReason.BELOW_TRIGGER_THRESHOLD,
                summaryBudgetChars = summaryBudgetChars,
                recentWindowBudgetChars = recentWindowBudgetChars,
            )
        }

        if (summaryGenerator == null) {
            return ConversationRecoveryContext(
                assistantId = assistantId,
                sessionId = sessionId,
                segments = segments,
                activeCheckpoint = validPrevious,
                recentWindowMessages = recentWindow,
                originalMessagesPreserved = isolated,
                fallbackReason = SummaryFallbackReason.SUMMARY_GENERATOR_FAILED,
                summaryBudgetChars = summaryBudgetChars,
                recentWindowBudgetChars = recentWindowBudgetChars,
            )
        }

        val generated = try {
            summaryGenerator.summarize(
                previousSummary = validPrevious?.summaryText,
                segmentsToSummarize = candidates,
                maxChars = summaryBudgetChars,
            ).trim()
        } catch (error: Exception) {
            Logger.w(TAG, "滚动摘要生成异常，回退保留既有检查点与全部原文", error)
            ""
        }

        if (generated.isEmpty()) {
            return ConversationRecoveryContext(
                assistantId = assistantId,
                sessionId = sessionId,
                segments = segments,
                activeCheckpoint = validPrevious,
                recentWindowMessages = recentWindow,
                originalMessagesPreserved = isolated,
                fallbackReason = SummaryFallbackReason.SUMMARY_GENERATOR_FAILED,
                summaryBudgetChars = summaryBudgetChars,
                recentWindowBudgetChars = recentWindowBudgetChars,
            )
        }

        val clampedSummary = generated.take(summaryBudgetChars)
        val lastCandidate = candidates.last()
        val combinedSegmentIds = buildList {
            validPrevious?.coveredSegmentIds?.let { addAll(it) }
            candidates.forEach { segment ->
                if (segment.segmentId !in this) add(segment.segmentId)
            }
        }
        val newlyCoveredCount = candidates.sumOf { it.messageCount }
        val checkpoint = RollingSummaryCheckpoint(
            checkpointId = "$assistantId:$sessionId:ckpt:${lastCandidate.endMessageId}",
            assistantId = assistantId,
            sessionId = sessionId,
            coveredSegmentIds = combinedSegmentIds,
            coveredThroughMessageId = lastCandidate.endMessageId,
            coveredThroughTimestampMs = lastCandidate.endTimestampMs,
            coveredMessageCount = (validPrevious?.coveredMessageCount ?: 0) + newlyCoveredCount,
            summaryText = clampedSummary,
            modelId = modelId,
            updatedAtMs = nowMs,
        )
        return ConversationRecoveryContext(
            assistantId = assistantId,
            sessionId = sessionId,
            segments = segments,
            activeCheckpoint = checkpoint,
            recentWindowMessages = recentWindow,
            originalMessagesPreserved = isolated,
            fallbackReason = SummaryFallbackReason.NONE,
            summaryBudgetChars = summaryBudgetChars,
            recentWindowBudgetChars = recentWindowBudgetChars,
        )
    }

    private fun hasHiddenMarkupOnly(rawAssistantText: String, classifiedBody: String): Boolean =
        rawAssistantText.isNotBlank() && classifiedBody.isBlank()

    private fun isolateAndOrderMessages(
        assistantId: String,
        sessionId: String,
        messages: List<RecoverableChatMessage>,
    ): List<RecoverableChatMessage> = messages
        .withIndex()
        .filter { (_, msg) -> msg.assistantId == assistantId && msg.sessionId == sessionId }
        .sortedWith(compareBy<IndexedValue<RecoverableChatMessage>> { it.value.createdAtMs }.thenBy { it.index })
        .map { it.value }

    private fun selectRecentWindow(
        isolated: List<RecoverableChatMessage>,
        budgetChars: Int,
        maxMessages: Int,
    ): List<RecoverableChatMessage> {
        if (isolated.isEmpty()) return emptyList()
        val picked = mutableListOf<RecoverableChatMessage>()
        var totalChars = 0
        for (message in isolated.asReversed()) {
            if (picked.size >= maxMessages) break
            val cost = message.content.length
            if (picked.isNotEmpty() && totalChars + cost > budgetChars) break
            picked += message
            totalChars += cost
        }
        return picked.asReversed()
    }

    private fun selectSegmentsForSummary(
        assistantId: String,
        sessionId: String,
        isolated: List<RecoverableChatMessage>,
        segments: List<ConversationSegment>,
        recentWindow: List<RecoverableChatMessage>,
        previousCheckpoint: RollingSummaryCheckpoint?,
        summaryTriggerMessageCount: Int,
    ): List<ConversationSegment> {
        if (segments.isEmpty()) return emptyList()
        val coveredIds = previousCheckpoint?.coveredSegmentIds?.toSet().orEmpty()
        val coveredThroughIndex = previousCheckpoint?.coveredThroughMessageId?.let { coveredId ->
            isolated.indexOfFirst { it.messageId == coveredId }
        } ?: -1

        val earlierSegments = if (segments.size > 1) {
            segments.dropLast(1).filter { segment ->
                if (segment.segmentId in coveredIds) return@filter false
                val endIndex = isolated.indexOfFirst { it.messageId == segment.endMessageId }
                endIndex > coveredThroughIndex
            }
        } else {
            emptyList()
        }
        if (earlierSegments.isNotEmpty()) return earlierSegments

        if (isolated.size < summaryTriggerMessageCount) return emptyList()
        val firstRecentId = recentWindow.firstOrNull()?.messageId ?: return emptyList()
        val recentStartIndex = isolated.indexOfFirst { it.messageId == firstRecentId }
        if (recentStartIndex <= 0) return emptyList()
        val startIndex = (coveredThroughIndex + 1).coerceAtLeast(0)
        if (startIndex >= recentStartIndex) return emptyList()
        val overflowMessages = isolated.subList(startIndex, recentStartIndex)
        if (overflowMessages.isEmpty()) return emptyList()
        val first = overflowMessages.first()
        val last = overflowMessages.last()
        return listOf(
            ConversationSegment(
                segmentId = "$assistantId:$sessionId:roll-${first.messageId}-${last.messageId}",
                assistantId = assistantId,
                sessionId = sessionId,
                messages = overflowMessages.toList(),
                startTimestampMs = first.createdAtMs,
                endTimestampMs = last.createdAtMs,
                startMessageId = first.messageId,
                endMessageId = last.messageId,
            ),
        )
    }
}
