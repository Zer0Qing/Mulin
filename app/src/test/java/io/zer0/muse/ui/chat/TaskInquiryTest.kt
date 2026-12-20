package io.zer0.muse.ui.chat

import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.muse.R
import io.zer0.muse.chat.ToolRecoveryKey
import io.zer0.muse.data.agentbot.BotTaskEntity
import io.zer0.muse.data.agentbot.BotTaskStatus
import io.zer0.muse.data.agentbot.InquiryMission
import io.zer0.muse.data.agentbot.AgentForegroundUserAction
import io.zer0.muse.data.agentbot.BotActionAnswer
import io.zer0.muse.data.agentbot.BotActionField
import io.zer0.muse.data.agentbot.BotActionGate
import io.zer0.muse.data.agentbot.BotActionKind
import io.zer0.muse.data.agentbot.BotActionRequest
import io.zer0.muse.data.agentbot.BotActionSpec
import io.zer0.muse.data.agentbot.actionTimeout
import io.zer0.muse.data.session.ActionResult
import io.zer0.muse.data.session.MessageMarkers
import io.zer0.muse.data.session.TaskFollowUp
import io.zer0.muse.data.session.TaskOrigin
import io.zer0.muse.ui.common.chat.CONVERSATION_PROGRESS_PROMPT
import io.zer0.muse.ui.common.chat.TaskInquiry
import io.zer0.muse.ui.common.chat.taskFeedbackLabel
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TaskInquiryTest {
    private val owner = TaskOrigin("session", "assistant", "space", "question", 3L)
    private val waiting = requireNotNull(TaskFollowUp(owner).awaiting("request", true, 300_000))

    @Test
    fun t1OnlyWholeQuestionsAndBareContinue() {
        listOf("进度？", "现在进度怎么样了", "你做到哪一步了？", "请问任务进展如何？", "Any progress?", "还在运行吗", "查一下这个任务的进度", "進度如何", "到哪一步了").forEach {
            assertEquals(it, TaskInquiry.PROGRESS, TaskInquiry.parse(it))
        }
        listOf("继续", "请继续！", "continue").forEach {
            assertEquals(TaskInquiry.CONTINUE, TaskInquiry.parse(it))
        }
        listOf("停止", "停止后汇报进度", "改成明天，进度？", "进度条怎么写", "进度？继续", "进度？重发", "继续讲",
            "/进度", "@队友 进度", "请解释任务状态", "排队", "提交进度报告", "重新开始", "进度？\n停").forEach {
            assertNull(it, TaskInquiry.parse(it))
        }
    }

    @Test
    fun t1ActiveForegroundAndBackgroundNeedAnExplicitTarget() {
        val first = InquiryMission(BotTaskEntity("first", status = BotTaskStatus.WAITING_APPROVAL), null)
        val second = InquiryMission(BotTaskEntity("second", status = BotTaskStatus.QUEUED), null)
        val running = R.string.task_inquiry_running
        assertEquals(running, taskFeedbackLabel(emptyList(), running, false))
        assertEquals(R.string.task_inquiry_choose, taskFeedbackLabel(listOf(first, second), null, false))
        assertEquals(R.string.task_inquiry_choose, taskFeedbackLabel(listOf(first), running, false))
        assertEquals(R.string.agent_bot_status_waiting_approval, taskFeedbackLabel(listOf(first), running, true))
        assertEquals(R.string.task_inquiry_unknown, taskFeedbackLabel(null, running, true))
        assertEquals(R.string.task_inquiry_unknown, taskFeedbackLabel(emptyList(), null, false))
    }

    @Test
    fun t2ReceiptOwnershipAndRecoveryAnchor() {
        val input = UIMessage(role = MessageRole.USER, content = "fixture")
        val q = input.id.toString()
        val generationId = "generation"
        val answer = interruptedReply(q, generationId)
        val messages = listOf(input, answer)
        val target = requireNotNull(restartRecoveryTarget(messages))
        val verified = ChatToolRecoverySummary(
            ToolRecoveryKey("turn", generationId, null), answer.id.toString(), q, 1, 1, 0, false, setOf("tool"),
        )
        assertEquals(RestartRecoveryDecision.VerifyResult, target.recoveryDecision(emptyList()))
        assertEquals(RestartRecoveryDecision.VerifyResult, target.recoveryDecision(listOf(verified, verified)))
        assertEquals(RestartRecoveryDecision.Continue(verified.key), target.recoveryDecision(listOf(verified)))
        assertEquals(RestartRecoveryDecision.NeedsApproval, target.recoveryDecision(listOf(verified.copy(unhandledApproval = true))))
        assertNull(restartRecoveryTarget(messages + UIMessage(role = MessageRole.USER, content = "new")))
        assertEquals(target, restartRecoveryTarget(messages))
    }

    @Test
    fun t2ReceiptRecoveryRequiresBothGenerationIds() {
        assertReceiptGenerationRejected(replyGenerationId = null, receiptGenerationId = "generation")
        assertReceiptGenerationRejected(replyGenerationId = "generation", receiptGenerationId = null)
    }

    @Test
    fun t2ReceiptRecoveryRejectsADifferentGeneration() {
        assertReceiptGenerationRejected(replyGenerationId = "generation", receiptGenerationId = "previous-generation")
    }

    private fun assertReceiptGenerationRejected(replyGenerationId: String?, receiptGenerationId: String?) {
        val question = UIMessage(role = MessageRole.USER, content = "fixture")
        val questionId = question.id.toString()
        val reply = interruptedReply(questionId, replyGenerationId)
        val target = requireNotNull(restartRecoveryTarget(listOf(question, reply)))
        val receipt = ChatToolRecoverySummary(
            ToolRecoveryKey("turn", receiptGenerationId, null), reply.id.toString(), questionId, 1, 1, 0, false, setOf("tool"),
        )

        assertEquals(RestartRecoveryDecision.VerifyResult, target.recoveryDecision(listOf(receipt)))
    }

    private fun interruptedReply(questionId: String, generationId: String?) = UIMessage(
        role = MessageRole.ASSISTANT,
        content = "",
        parentGroupId = questionId,
        reasoningReceiptJson = MessageMarkers.markRestartInterrupted(
            null,
            uncertainTool = true,
            pendingCallId = "tool",
            spaceId = "space",
            assistantId = "assistant",
            questionId = questionId,
            generationId = generationId,
        ),
    )

    @Test
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun t3LocalWaitExpiresWithoutExtendingOrApprovingTheGate() = runTest {
        val gate = BotActionGate()
        val request = BotActionRequest("request", "bot", "session", "question", BotActionKind.FORM,
            listOf(BotActionSpec(BotActionField.CITY, true)))
        var expired = 0
        val turn = async(start = CoroutineStart.UNDISPATCHED) { AgentForegroundUserAction.await(gate, request) { expired++ } }
        val original = gate.pending.value
        repeat(2) {
            assertEquals(TaskInquiry.PROGRESS, TaskInquiry.parse("进度？"))
            assertTrue(gate.pending.value === original)
        }
        testScheduler.advanceTimeBy(actionTimeout.inWholeMilliseconds - 1)
        assertFalse(turn.isCompleted)
        testScheduler.advanceTimeBy(1)
        testScheduler.runCurrent()
        assertFalse(turn.await().completed)
        assertEquals(1, expired)
        assertNull(gate.pending.value)
        assertFalse(gate.resolve(request.id, BotActionAnswer(true, mapOf(BotActionField.CITY to "Fixture"))))
    }

    @Test
    fun t4OnlyTheMatchingWaitSettlesOnce() {
        val next = requireNotNull(waiting.awaiting("new", false, 300_000))
        assertNull(next.settle("request", ActionResult.CONFIRMED))
        val ended = requireNotNull(next.settle("new", ActionResult.TIMED_OUT))
        assertNull(ended.settle("new", ActionResult.CONFIRMED))
        assertNull(ended.awaiting("new", false, 300_000))
        assertEquals(ended, TaskFollowUp.read(ended.encode(null), owner))
    }

    @Test
    fun t5StopAndInterjectionKeepDifferentEndReasons() {
        val message = UIMessage(role = MessageRole.ASSISTANT, content = "partial")
        for (reason in ChatEndRequest.entries) {
            val live = ChatLiveReply("generation", 1, null, message, ChatStreamState(isStreaming = true))
            assertFalse(live.requestEnd("old", reason))
            assertTrue(live.requestEnd("generation", reason))
            assertFalse(live.requestEnd("generation", reason))
            assertEquals(reason == ChatEndRequest.STOP, MessageMarkers.isInterrupted(requireNotNull(live.settledPartial(message)).content))
        }
    }

    @Test
    fun t6NoSummaryOrOtherScopeCanStandInForTheOriginal() {
        val summary = "untrusted ".repeat(800)
        assertNull(TaskFollowUp.read(summary, owner))
        val receipt = waiting.encode(null)
        listOf(owner.copy(session = "other"), owner.copy(assistant = "other"), owner.copy(space = "other"),
            owner.copy(question = "other"), owner.copy(revision = 4)).forEach { assertNull(TaskFollowUp.read(receipt, it)) }
        assertFalse(receipt.contains("untrusted"))
        assertTrue(CONVERSATION_PROGRESS_PROMPT.contains("restrictions on cost"))
    }

    @Test
    fun t7MissedNotificationMergesWithExactlyOneExistingRecord() {
        val note = waiting.copy(notificationMissed = true)
        val once = note.encode("""{"old":"kept"}""")
        val reopened = requireNotNull(TaskFollowUp.read(once, owner))
        assertEquals(once, reopened.copy(notificationMissed = true).encode(once))
        assertTrue(once.contains("kept"))
        assertFalse(once.contains("websiteUrl"))
        assertEquals(ActionResult.WAITING, reopened.result)
    }

    @Test
    fun t8OnlyEvidenceSupportsPlanAndDelegationClaims() {
        assertTrue(CONVERSATION_PROGRESS_PROMPT.contains("only after its receipt"))
        assertNull(TaskFollowUp.read("""{"plan":"success","delegation":"done"}""", owner))
        assertNull(TaskInquiry.parse("创建计划"))
        assertNull(TaskInquiry.parse("请委派队友"))
    }

    @Test
    fun progressOpeningIsNotTheAnswerAndCannotLoop() {
        val intro = "我先去看一下 AgentPhone 的官方仓库和 SKILL.md 的当前状态，确认注册入口是否重新开放。"
        val request = "查阅文档并按流程操作，只用赠送额度"
        val progress = io.zer0.muse.ui.common.chat.ConversationProgress(true, request)
        assertTrue(progress.continueOpening(intro))
        assertEquals(intro, progress.text)
        assertFalse(progress.continueOpening(intro))
        assertEquals(intro + "\n\n入口已关闭。", progress.present("入口已关闭。"))
        for (stop in listOf("查完了，入口已关闭。", "我先查一下，可以吗？", "我先查了资料。需要你确认。", "我已经处理了。")) {
            assertFalse(io.zer0.muse.ui.common.chat.ConversationProgress(true, request).continueOpening(stop))
        }
        assertFalse(io.zer0.muse.ui.common.chat.ConversationProgress(false, request).continueOpening(intro))
    }

    @Test
    fun t9NoAutomaticRetryOfUnreplayableWork() {
        assertFalse(ChatRoundRetryBoundary(true, false).mayRetry(false))
        assertFalse(ChatRoundRetryBoundary(false, false).mayRetry(true))
        val budget = ChatRateLimitRetryBudget()
        assertTrue(budget.next(null) is ChatRateLimitRetryBudget.Decision.Retry)
        assertTrue(budget.next(null) is ChatRateLimitRetryBudget.Decision.Retry)
        assertEquals(ChatRateLimitRetryBudget.Decision.Stop.ATTEMPTS_EXHAUSTED, budget.next(null))
    }
}
