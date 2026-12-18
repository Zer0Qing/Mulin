package io.zer0.muse.data.agentbot

import io.zer0.muse.proactive.AssistantProactivePolicy
import io.zer0.muse.proactive.ProactiveDeliveryPolicyEvaluator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BotConversationRecoveryContractTest {

    @Test
    fun replyDeliveryStatesRemainDistinctFromModelEndedToDelivered() {
        assertFalse(ReplyDeliveryState.MODEL_ENDED.isReadableToUser)
        assertFalse(ReplyDeliveryState.MODEL_ENDED.isConfirmedDelivered)

        assertTrue(ReplyDeliveryState.BODY_READABLE.isReadableToUser)
        assertFalse(ReplyDeliveryState.BODY_READABLE.isConfirmedDelivered)

        assertTrue(ReplyDeliveryState.DELIVERED.isReadableToUser)
        assertTrue(ReplyDeliveryState.DELIVERED.isConfirmedDelivered)

        assertEquals(
            ReplyDeliveryState.MODEL_ENDED,
            BotConversationRecoveryContract.advanceDeliveryState(
                current = ReplyDeliveryState.MODEL_ENDED,
                bodyReadable = false,
                committedToConversation = true,
            ),
        )
        assertEquals(
            ReplyDeliveryState.BODY_READABLE,
            BotConversationRecoveryContract.advanceDeliveryState(
                current = ReplyDeliveryState.MODEL_ENDED,
                bodyReadable = true,
                committedToConversation = false,
            ),
        )
        assertEquals(
            ReplyDeliveryState.DELIVERED,
            BotConversationRecoveryContract.advanceDeliveryState(
                current = ReplyDeliveryState.BODY_READABLE,
                bodyReadable = true,
                committedToConversation = true,
            ),
        )
        assertEquals(
            ReplyDeliveryState.MODEL_ENDED,
            BotConversationRecoveryContract.advanceDeliveryState(
                current = ReplyDeliveryState.BODY_READABLE,
                bodyReadable = true,
                committedToConversation = true,
                userCancelled = true,
            ),
        )
    }

    @Test
    fun hidingEntryKeepsAgreedRemindersAndTaskReceiptsButStopsProactiveChat() {
        val hidden = ProactiveDeliveryPolicyEvaluator.evaluateChatEntryVisibility(
            AssistantProactivePolicy(assistantId = "a", isAssistantDisabled = true),
        )
        assertFalse(hidden.chatEntryVisible)
        assertFalse(hidden.proactiveChatContinues)
        assertTrue(hidden.scheduledRemindersContinue)
        assertTrue(hidden.taskNoticesContinue)
        assertTrue(hidden.preservesHistory)
        assertFalse(hidden.cancelsRunningTasks)
        val manualOff = ProactiveDeliveryPolicyEvaluator.evaluateChatEntryVisibility(
            AssistantProactivePolicy(
                assistantId = "a",
                chatEntryVisibleOverride = false,
                scheduledReminderEnabled = false,
                taskCompletionNoticeEnabled = false,
            ),
        )
        assertFalse(manualOff.scheduledRemindersContinue)
        assertFalse(manualOff.taskNoticesContinue)
    }

    @Test
    fun wakeDeliveryVerdictSeparatesSilenceProgressAndLostReplies() {
        val silent = BotConversationRecoveryContract.wakeDeliveryVerdict(
            source = WakeSource.PROACTIVE_RELAY,
            delivered = false,
            followUpAttempted = false,
            hasCompletedToolResults = false,
            hasBody = false,
            stopReason = BodyFollowUpReason.USER_REQUESTED_SILENCE,
        )
        assertEquals(WakeDeliveryOutcome.SILENT_BY_POLICY, silent.outcome)
        assertFalse(silent.writeFailure)
        assertFalse(silent.exposePrivateDraft)

        val toolOnly = BotConversationRecoveryContract.wakeDeliveryVerdict(
            source = WakeSource.TOOL_RESULT,
            delivered = false,
            followUpAttempted = false,
            hasCompletedToolResults = true,
            hasBody = false,
        )
        assertEquals(WakeDeliveryOutcome.PROGRESS_ONLY, toolOnly.outcome)
        assertFalse(toolOnly.writeFailure)

        val userLost = BotConversationRecoveryContract.wakeDeliveryVerdict(
            source = WakeSource.USER_QUESTION,
            delivered = false,
            followUpAttempted = false,
            hasCompletedToolResults = false,
            hasBody = false,
        )
        assertEquals(WakeDeliveryOutcome.MISSING_REPLY, userLost.outcome)
        assertTrue(userLost.writeFailure)
        assertFalse(userLost.exposePrivateDraft)

        val followUpFailed = BotConversationRecoveryContract.wakeDeliveryVerdict(
            source = WakeSource.USER_QUESTION,
            delivered = false,
            followUpAttempted = true,
            hasCompletedToolResults = false,
            hasBody = false,
            stopReason = BodyFollowUpReason.FOLLOW_UP_LIMIT_REACHED,
        )
        assertEquals(WakeDeliveryOutcome.FOLLOW_UP_FAILED, followUpFailed.outcome)
        assertTrue(followUpFailed.writeFailure)

        val delivered = BotConversationRecoveryContract.wakeDeliveryVerdict(
            source = WakeSource.USER_QUESTION,
            delivered = true,
            followUpAttempted = false,
            hasCompletedToolResults = false,
            hasBody = true,
        )
        assertEquals(WakeDeliveryOutcome.DELIVERED, delivered.outcome)
        assertFalse(delivered.writeFailure)
    }

    @Test
    fun evaluateBodyFollowUpHandlesAllMissingBodyAndStopConditions() {
        // 1. 空正文 -> 允许单次补正文且禁止调用工具
        val empty = BotConversationRecoveryContract.evaluateBodyFollowUp(
            BodyFollowUpInput(rawAssistantText = "   ", userText = "帮我总结一下今天的日程"),
        )
        assertTrue(empty.shouldRunFollowUp)
        assertEquals(BodyFollowUpReason.EMPTY_BODY, empty.reason)
        assertEquals(ReplyDeliveryState.MODEL_ENDED, empty.deliveryState)
        assertFalse(empty.allowToolExecution)
        assertEquals(1, empty.nextAttemptCount)

        // 2. 仅思考内容 -> 允许单次补正文且禁止调用工具
        val thinkingMarkup = BotConversationRecoveryContract.evaluateBodyFollowUp(
            BodyFollowUpInput(
                rawAssistantText = "<think>先核对一下步骤</think>",
                userText = "请给我结论",
            ),
        )
        assertTrue(thinkingMarkup.shouldRunFollowUp)
        assertEquals(BodyFollowUpReason.THINKING_ONLY, thinkingMarkup.reason)
        assertFalse(thinkingMarkup.allowToolExecution)
        assertEquals(1, thinkingMarkup.nextAttemptCount)

        val thinkingFlag = BotConversationRecoveryContract.evaluateBodyFollowUp(
            BodyFollowUpInput(
                rawAssistantText = "",
                userText = "请给我结论",
                hasThinkingOnly = true,
            ),
        )
        assertTrue(thinkingFlag.shouldRunFollowUp)
        assertEquals(BodyFollowUpReason.THINKING_ONLY, thinkingFlag.reason)

        // 3. 仅表情符号 -> 允许单次补正文
        val emojiOnly = BotConversationRecoveryContract.evaluateBodyFollowUp(
            BodyFollowUpInput(rawAssistantText = "👍🎉", userText = "检查完成了吗？"),
        )
        assertTrue(emojiOnly.shouldRunFollowUp)
        assertEquals(BodyFollowUpReason.EMOJI_ONLY, emojiOnly.reason)
        assertFalse(emojiOnly.allowToolExecution)

        // 4. 仅工具结果 -> 补正文但严禁重跑已完成工具
        val toolResultOnly = BotConversationRecoveryContract.evaluateBodyFollowUp(
            BodyFollowUpInput(
                rawAssistantText = "",
                userText = "帮我查一下今天的天气",
                hasCompletedToolResults = true,
            ),
        )
        assertTrue(toolResultOnly.shouldRunFollowUp)
        assertEquals(BodyFollowUpReason.TOOL_RESULT_ONLY, toolResultOnly.reason)
        assertFalse(toolResultOnly.allowToolExecution)

        // 5. 流中断 -> 即使有半截文本也触发一次补正文，不重跑工具
        val interrupted = BotConversationRecoveryContract.evaluateBodyFollowUp(
            BodyFollowUpInput(
                rawAssistantText = "第一点是",
                userText = "列出三条建议",
                streamInterrupted = true,
            ),
        )
        assertTrue(interrupted.shouldRunFollowUp)
        assertEquals(BodyFollowUpReason.STREAM_INTERRUPTED, interrupted.reason)
        assertEquals(ReplyDeliveryState.MODEL_ENDED, interrupted.deliveryState)
        assertFalse(interrupted.allowToolExecution)

        // 6. 用户明确要求沉默或仅表情 -> 不补正文
        val userSilenceZh = BotConversationRecoveryContract.evaluateBodyFollowUp(
            BodyFollowUpInput(rawAssistantText = "", userText = "记一下就行。不用回复我"),
        )
        assertFalse(userSilenceZh.shouldRunFollowUp)
        assertEquals(BodyFollowUpReason.USER_REQUESTED_SILENCE, userSilenceZh.reason)

        val userSilenceEn = BotConversationRecoveryContract.evaluateBodyFollowUp(
            BodyFollowUpInput(rawAssistantText = "", userText = "Noted. No reply needed."),
        )
        assertFalse(userSilenceEn.shouldRunFollowUp)
        assertEquals(BodyFollowUpReason.USER_REQUESTED_SILENCE, userSilenceEn.reason)

        val userSilencePolicy = BotConversationRecoveryContract.evaluateBodyFollowUp(
            BodyFollowUpInput(rawAssistantText = "", userText = "收到", allowsSilenceByPolicy = true),
        )
        assertFalse(userSilencePolicy.shouldRunFollowUp)
        assertEquals(BodyFollowUpReason.USER_REQUESTED_SILENCE, userSilencePolicy.reason)

        // 7. 合法简短回复 -> 直接进入 BODY_READABLE，不补正文
        val validShort = BotConversationRecoveryContract.evaluateBodyFollowUp(
            BodyFollowUpInput(rawAssistantText = "好", userText = "明天九点提醒我"),
        )
        assertFalse(validShort.shouldRunFollowUp)
        assertEquals(BodyFollowUpReason.VALID_BODY_ALREADY_PRESENT, validShort.reason)
        assertEquals(ReplyDeliveryState.BODY_READABLE, validShort.deliveryState)

        // 8. 用户取消 -> 立即停止补正文
        val cancelled = BotConversationRecoveryContract.evaluateBodyFollowUp(
            BodyFollowUpInput(
                rawAssistantText = "",
                userText = "帮我查资料",
                hasCompletedToolResults = true,
                userCancelled = true,
            ),
        )
        assertFalse(cancelled.shouldRunFollowUp)
        assertEquals(BodyFollowUpReason.USER_CANCELLED, cancelled.reason)
        assertEquals(ReplyDeliveryState.MODEL_ENDED, cancelled.deliveryState)
        assertFalse(cancelled.allowToolExecution)

        // 9. 至多补正文一次 -> 第 2 次必须停止
        val limitReached = BotConversationRecoveryContract.evaluateBodyFollowUp(
            BodyFollowUpInput(
                rawAssistantText = "",
                userText = "请回复正文",
                followUpAttemptCount = BotConversationRecoveryContract.MAX_BODY_FOLLOW_UP_ATTEMPTS,
            ),
        )
        assertFalse(limitReached.shouldRunFollowUp)
        assertEquals(BodyFollowUpReason.FOLLOW_UP_LIMIT_REACHED, limitReached.reason)
        assertEquals(1, limitReached.nextAttemptCount)
    }

    @Test
    fun idleGapSplitterRespects54Vs56MinuteBoundaryAndIsolatesAssistants() {
        val base = 1_700_000_000_000L
        val minuteMs = 60_000L
        val messages = listOf(
            RecoverableChatMessage("m1", "bot-a", "s1", "user", "第一条", base),
            RecoverableChatMessage("m-other-bot", "bot-b", "s1", "user", "其他助手消息", base + 10 * minuteMs),
            RecoverableChatMessage("m2", "bot-a", "s1", "assistant", "54分钟内仍在同段", base + 54 * minuteMs),
            RecoverableChatMessage("m3", "bot-a", "s1", "user", "间隔56分钟后开新段", base + (54 + 56) * minuteMs),
        )

        val segments = BotConversationRecoveryContract.splitConversationSegments(
            assistantId = "bot-a",
            sessionId = "s1",
            messages = messages,
        )

        assertEquals(2, segments.size)
        assertEquals(listOf("m1", "m2"), segments[0].messages.map { it.messageId })
        assertEquals(listOf("m3"), segments[1].messages.map { it.messageId })
        assertTrue(segments.flattenIds().none { it == "m-other-bot" })
    }

    @Test
    fun rollingSummaryTriggersAt20thMessageAndHandlesModelSwitchAndInterruption() {
        val base = 1_700_000_000_000L
        val nineteen = (1..19).map { idx ->
            RecoverableChatMessage("m$idx", "bot-a", "s1", "user", "消息内容$idx", base + idx * 60_000L)
        }
        var generatorCalls = 0
        val generator = SegmentSummaryGenerator { previous, segments, maxChars ->
            generatorCalls += 1
            val body = segments.flatMap { it.messages }.joinToString(",") { it.messageId }
            val merged = if (previous.isNullOrBlank()) "摘要:$body" else "$previous|$body"
            merged.take(maxChars)
        }

        val below = BotConversationRecoveryContract.buildRecoverableConversationContext(
            assistantId = "bot-a",
            sessionId = "s1",
            allMessages = nineteen,
            modelId = "model-a",
            summaryGenerator = generator,
        )
        assertEquals(SummaryFallbackReason.BELOW_TRIGGER_THRESHOLD, below.fallbackReason)
        assertNull(below.activeCheckpoint)
        assertEquals(0, generatorCalls)
        assertEquals(19, below.originalMessagesPreserved.size)

        val twenty = nineteen + RecoverableChatMessage("m20", "bot-a", "s1", "assistant", "第20条消息", base + 20 * 60_000L)
        val triggered = BotConversationRecoveryContract.buildRecoverableConversationContext(
            assistantId = "bot-a",
            sessionId = "s1",
            allMessages = twenty,
            modelId = "model-a",
            summaryGenerator = generator,
        )
        assertEquals(SummaryFallbackReason.NONE, triggered.fallbackReason)
        val checkpoint1 = triggered.activeCheckpoint
        assertNotNull(checkpoint1)
        assertEquals("model-a", checkpoint1?.modelId)
        assertEquals(1, generatorCalls)
        assertEquals(20, triggered.originalMessagesPreserved.size)
        assertEquals("消息内容1", triggered.findOriginalMessage("m1")?.content)

        // 切换模型并加入新沉默段后，继续复用已有检查点；若后台中断则保留旧检查点与全部原文。
        val afterGap = twenty + RecoverableChatMessage(
            "m21",
            "bot-a",
            "s1",
            "user",
            "一小时后继续",
            base + 20 * 60_000L + 56 * 60_000L,
        )
        val interrupted = BotConversationRecoveryContract.buildRecoverableConversationContext(
            assistantId = "bot-a",
            sessionId = "s1",
            allMessages = afterGap,
            previousCheckpoint = checkpoint1,
            summaryInterrupted = true,
            modelId = "model-b",
            summaryGenerator = generator,
        )
        assertEquals(SummaryFallbackReason.SUMMARY_INTERRUPTED, interrupted.fallbackReason)
        assertEquals(checkpoint1, interrupted.activeCheckpoint)
        assertEquals(21, interrupted.originalMessagesPreserved.size)

        val resumedOnNewModel = BotConversationRecoveryContract.buildRecoverableConversationContext(
            assistantId = "bot-a",
            sessionId = "s1",
            allMessages = afterGap,
            previousCheckpoint = checkpoint1,
            modelId = "model-b",
            summaryGenerator = generator,
        )
        assertEquals(SummaryFallbackReason.NONE, resumedOnNewModel.fallbackReason)
        assertEquals("model-b", resumedOnNewModel.activeCheckpoint?.modelId)
        assertEquals(2, resumedOnNewModel.segments.size)
        assertNotNull(resumedOnNewModel.findOriginalMessage("m1"))
    }

    @Test
    fun memoryDisabledGeneratorFailureAndCrossAssistantCheckpointFallBackCleanly() {
        val base = 1_700_000_000_000L
        val messages = listOf(
            RecoverableChatMessage("m1", "bot-a", "s1", "user", "第一段历史内容", base),
            RecoverableChatMessage("m2", "bot-a", "s1", "user", "第二段最新内容", base + 60 * 60_000L),
        )
        val foreignCheckpoint = RollingSummaryCheckpoint(
            checkpointId = "bot-b:s1:ckpt:x",
            assistantId = "bot-b",
            sessionId = "s1",
            coveredSegmentIds = listOf("bot-b:s1:seg-1"),
            coveredThroughMessageId = "x",
            coveredThroughTimestampMs = base,
            coveredMessageCount = 5,
            summaryText = "其他助手的摘要",
            modelId = "model-x",
            updatedAtMs = base,
        )

        val disabled = BotConversationRecoveryContract.buildRecoverableConversationContext(
            assistantId = "bot-a",
            sessionId = "s1",
            allMessages = messages,
            previousCheckpoint = foreignCheckpoint,
            memoryEnabled = false,
            summaryGenerator = { _, _, _ -> error("memory disabled must not call generator") },
        )
        assertEquals(SummaryFallbackReason.MEMORY_DISABLED, disabled.fallbackReason)
        assertNull(disabled.activeCheckpoint)
        assertEquals(2, disabled.originalMessagesPreserved.size)
        assertTrue(disabled.recentWindowMessages.isNotEmpty())

        val failed = BotConversationRecoveryContract.buildRecoverableConversationContext(
            assistantId = "bot-a",
            sessionId = "s1",
            allMessages = messages,
            previousCheckpoint = foreignCheckpoint,
            recentWindowBudgetChars = 4,
            summaryGenerator = { _, _, _ -> throw IllegalStateException("summary timeout") },
        )
        assertEquals(SummaryFallbackReason.SUMMARY_GENERATOR_FAILED, failed.fallbackReason)
        assertNull(failed.activeCheckpoint)
        assertEquals(2, failed.originalMessagesPreserved.size)
        assertEquals("第一段历史内容", failed.findOriginalMessage("m1")?.content)
        // 小预算下仍至少保留最新一条消息，不截断用户继续办事。
        assertEquals(listOf("m2"), failed.recentWindowMessages.map { it.messageId })
    }

    private fun List<ConversationSegment>.flattenIds(): List<String> =
        flatMap { segment -> segment.messages.map { it.messageId } }
}
