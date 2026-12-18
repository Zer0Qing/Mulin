package io.zer0.muse.data.agentbot

import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.Model
import io.zer0.ai.core.UIMessage
import io.zer0.common.ProcessWriteGate
import io.zer0.memory.runtime.ConversationMemoryAuthorization
import io.zer0.muse.data.agentbot.AgentBotUiState.PublishedMessage
import io.zer0.muse.data.agentbot.AgentBotUiState.Role
import io.zer0.muse.ui.agentbot.BotCasualTimeline
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BotCasualSegmentsTest {
    private fun scope() = BotCasualSegments.Scope(
        "a", "s", "room", ProcessWriteGate.generation, "route", "m", 0, 0,
        checkNotNull(ConversationMemoryAuthorization.capture("a", "s")),
    )

    private fun history(pairs: Int, idleMinutes: Int = 0): List<UIMessage> = buildList {
        repeat(pairs) { index ->
            val time = 1_000L + index * 2
            val question = UIMessage(
                role = MessageRole.USER, content = "My garden has blue flowers $index.", createdAt = time, seq = 2L * index + 1,
            )
            add(question)
            add(
                UIMessage(
                    role = MessageRole.ASSISTANT, content = "Bluebells $index. " + "Petals. ".repeat(16),
                    modelId = "m", parentMessageId = question.id.toString(), createdAt = time + 1, seq = question.seq + 1,
                ),
            )
        }
        add(
            UIMessage(
                role = MessageRole.USER, content = "And what about spring?", seq = 2L * pairs + 1,
                createdAt = last().createdAt + idleMinutes * 60_000L,
            ),
        )
    }

    private fun plan(
        rows: List<UIMessage>,
        scope: BotCasualSegments.Scope = scope(),
        eligible: Set<String> = rows.mapTo(hashSetOf()) { it.id.toString() },
    ) = BotCasualSegments.plan(scope, rows, rows.last().id.toString(), eligible, emptyList())

    @Test
    fun nineteenCompletedEntriesRemainRaw() {
        assertNull(plan(history(10).drop(1)))
    }

    @Test
    fun twentyEntriesRollAndKeepSixRecentEntries() {
        val rows = history(10)
        val candidate = checkNotNull(plan(rows))
        assertEquals(7, candidate.older.size)
        assertEquals(3, candidate.recent.size)
        val raw = rows.dropLast(1)
        val fitted = checkNotNull(candidate.fit(raw, 600) { it.size * 10 })
        assertEquals(raw.takeLast(6), fitted.takeLast(6))
        assertTrue(fitted.sumOf { it.content.length } < raw.sumOf { it.content.length })
        assertEquals(fitted.size, fitted.distinctBy { it.id }.size)
        assertEquals(raw, candidate.older.plus(candidate.recent).flatMap { listOf(it.user, it.reply) })
        assertEquals(candidate, plan(rows))
    }

    @Test
    fun fiftyFourMinutesRemainContinuous() {
        assertNull(plan(history(2, 54)))
    }

    @Test
    fun fiftyFiveMinutesCloseThePreviousSegment() {
        assertEquals(2, plan(history(2, 55))?.older?.size)
    }

    @Test
    fun fiftySixMinutesKeepTheSameSourceKeys() {
        val rows = history(2, 56)
        val older = checkNotNull(plan(rows)).older
        assertEquals(rows.dropLast(1).map { it.id.toString() }, older.flatMap { it.ids })
    }

    @Test
    fun modelAndProviderChangesInvalidateThePlan() {
        val rows = history(10)
        val source = scope()
        assertNull(plan(rows, source.copy(modelId = "other")))
        assertFalse(plan(rows, source) == plan(rows, source.copy(providerId = "elsewhere")))
    }

    @Test
    fun absentAuthorizationAndCrossAssistantOrSessionAreRejected() {
        assertFalse(BotCasualSegments.authorized(null, "a", "s", true, true, true, false))
        assertNull(plan(history(10), scope().copy(assistantId = "b")))
        assertNull(plan(history(10), scope().copy(sessionId = "t")))
    }

    @Test
    fun eachMemoryGateDefaultsToNoProjectionWhenOff() {
        val ticket = scope().ticket
        assertTrue(BotCasualSegments.authorized(ticket, "a", "s", true, true, true, false))
        assertFalse(BotCasualSegments.authorized(ticket, "a", "s", false, true, true, false))
        assertFalse(BotCasualSegments.authorized(ticket, "a", "s", true, false, true, false))
        assertFalse(BotCasualSegments.authorized(ticket, "a", "s", true, true, false, false))
        assertFalse(BotCasualSegments.authorized(ticket, "a", "s", true, true, true, true))
    }

    @Test
    fun pausedIntervalsAndChangedSpaceExcludeOldHistory() {
        val rows = history(10)
        assertNull(plan(rows, scope().copy(authorizedSince = rows.first().createdAt)))
        assertFalse(plan(rows) == plan(rows, scope().copy(spaceId = "other")))
        assertFalse(plan(rows) == plan(rows, scope().copy(restartSequence = 12)))
    }

    @Test
    fun retiredEditedOrUncertainBranchCannotReplay() {
        val rows = history(10)
        val eligible = rows.drop(2).mapTo(hashSetOf()) { it.id.toString() }
        assertNull(plan(rows, eligible = eligible))
        assertNull(plan(listOf(rows.first().copy(variantCount = 2)) + rows.drop(1)))
        assertFalse(plan(rows) == plan(listOf(rows.first().copy(content = "Lilac.")) + rows.drop(1)))
        assertNull(plan(rows.toMutableList().apply { this[1] = this[1].copy(parentMessageId = "stale") }))
    }

    @Test
    fun budgetShortageKeepsOriginalHistoryIntact() {
        val rows = history(10)
        val raw = rows.dropLast(1)
        val before = raw.map { it.content }
        val candidate = checkNotNull(plan(rows))
        assertNull(candidate.fit(raw, 6) { it.size })
        assertEquals(7, candidate.fit(raw, 7) { it.size }?.size)
        assertNull(candidate.fit(raw, 7))
        assertEquals(before, raw.map { it.content })
        assertEquals(0, BotCasualSegments.historyBudget(null, emptyList(), rows.last(), 0))
        val small = Model("m", providerId = "route", contextWindow = 128)
        assertTrue(BotCasualSegments.historyBudget(small, emptyList(), rows.last(), 0) <= 0)
    }

    @Test
    fun cancellationAndRestoreInvalidateTheActiveTurn() = runBlocking {
        val rows = history(10)
        val candidate = checkNotNull(plan(rows))
        val source = BotCasualSegments.Source(candidate.scope, rows, rows.mapTo(hashSetOf()) { it.id.toString() })
        val continuation = BotCasualContinuation(candidate, source) { throw CancellationException("Interrupted") }
        val result = runCatching { continuation.current() }
        assertTrue(result.exceptionOrNull() is CancellationException)
        assertTrue(ProcessWriteGate.begin())
        try {
            assertNull(candidate.fit(rows.dropLast(1), 5_000) { it.size })
        } finally {
            ProcessWriteGate.end()
        }
        assertFalse(candidate.scope.current())
        assertNotNull(plan(rows))
    }

    @Test
    fun reEnablingMemoryCannotReviveAnExistingTicket() = runBlocking {
        val candidate = checkNotNull(plan(history(10)))
        ConversationMemoryAuthorization.changeSession("s") { assertFalse(candidate.scope.current()) }
        assertFalse(candidate.scope.current())
    }

    @Test
    fun failedSummaryFallsBackWithoutTouchingSourceOrRetrying() {
        val rows = history(10)
        val eligible = rows.mapTo(hashSetOf()) { it.id.toString() }
        val before = rows.toList()
        var calls = 0
        val result = BotCasualSegments.plan(scope(), rows, rows.last().id.toString(), eligible, emptyList()) { _, _, _ ->
            calls++
            ""
        }
        assertNull(result)
        assertEquals(1, calls)
        assertEquals(before, rows)
    }

    @Test
    fun summaryOnceBeforeDispatchAndPublishRecheckSourceWithoutGenerating() = runBlocking {
        val rows = history(10)
        val eligible = rows.mapTo(hashSetOf()) { it.id.toString() }
        val original = BotCasualSegments.Source(scope(), rows, eligible)
        var live: BotCasualSegments.Source? = original
        var calls = 0
        val candidate = checkNotNull(
            BotCasualSegments.plan(original.scope, rows, rows.last().id.toString(), eligible, emptyList()) { _, _, _ ->
                calls++
                "Bluebells."
            },
        )
        val continuation = BotCasualContinuation(candidate, original) { live }
        assertTrue(continuation.current())
        assertTrue(continuation.current())
        live = original.copy(eligible = eligible - rows.first().id.toString())
        assertFalse(continuation.current())
        live = original.copy(scope = original.scope.copy(modelId = "next"))
        assertFalse(continuation.current())
        live = original.copy(scope = original.scope.copy(assistantId = "b"))
        assertFalse(continuation.current())
        live = null
        assertFalse(continuation.current())
        assertEquals(1, calls)
    }

    @Test
    fun rollingCheckpointAdvancesAndDoesNotDuplicateTheRecentWindow() {
        val rows = history(14)
        val candidate = checkNotNull(plan(rows))
        assertEquals(22, candidate.checkpoint.coveredMessageCount)
        assertEquals(rows[21].id.toString(), candidate.checkpoint.coveredThroughMessageId)
        val fitted = checkNotNull(candidate.fit(rows.dropLast(1).takeLast(19), 10_000))
        assertEquals(7, fitted.size)
        assertEquals(candidate.checkpoint.summaryText, fitted.first().content)
        assertFalse(fitted.first().content.contains(rows[22].content))
        assertTrue(fitted.first().content.contains(rows[0].content))
        assertEquals(rows.dropLast(1).takeLast(6), fitted.drop(1))
    }

    @Test
    fun multipleSilencesDoNotReplaceTheSessionAndNeverSplitAParentPair() {
        val rows = history(5, 56).mapIndexed { index, row ->
            if (index >= 4) row.copy(createdAt = row.createdAt + BotCasualSegments.SILENCE_MS) else row
        }
        val candidate = checkNotNull(plan(rows))
        assertEquals(2, candidate.checkpoint.coveredSegmentIds.size)
        assertEquals("s", candidate.checkpoint.sessionId)
        assertEquals(10, candidate.checkpoint.coveredMessageCount)
        assertEquals(rows[9].id.toString(), candidate.checkpoint.coveredThroughMessageId)
    }

    @Test
    fun burstQueueMergesInOrderWithinWindowAndBypassesWorkCommands() {
        var now = 0L
        val queue = BotCasualSegments.BotCasualBurstQueue { now }
        val first = BotCasualSegments.BotCasualBurst.Key("a", "s")
        val other = BotCasualSegments.BotCasualBurst.Key("b", "t")
        val start = queue.admit(first, "第一句", emptyList())
        assertEquals(BotCasualSegments.BotCasualBurstQueue.Admission.Start(2_500L), start)
        now = 1_000L
        assertEquals(BotCasualSegments.BotCasualBurstQueue.Admission.Joined, queue.admit(first, "第二句", emptyList()))
        now = 2_000L
        assertEquals(BotCasualSegments.BotCasualBurstQueue.Admission.Joined, queue.admit(first, "第三句", emptyList()))
        // 另一助手不受影响，也不带走原批。
        assertEquals(
            BotCasualSegments.BotCasualBurstQueue.Admission.Start(2_500L),
            queue.admit(other, "另一助手", emptyList()),
        )
        assertEquals("第一句\n第二句\n第三句", queue.collect(first))
        assertNull(queue.collect(first))
        // 第 4 秒已过窗口，新一轮开批。
        now = 4_000L
        assertEquals(
            BotCasualSegments.BotCasualBurstQueue.Admission.Start(2_500L),
            queue.admit(first, "第四秒", emptyList()),
        )
        // 工作指令直接绕过并清空待发批。
        assertEquals(BotCasualSegments.BotCasualBurstQueue.Admission.Bypassed, queue.admit(first, "暂停任务", emptyList()))
        // 绕过时未回复的短句仍可取回，与指令一并发送，不丢句。
        assertEquals("第四秒", queue.collect(first))
        assertNull(queue.collect(first))
    }

    @Test
    fun burstRemainingDoesNotResetWindowOnJoinedMessages() {
        var now = 0L
        val queue = BotCasualSegments.BotCasualBurstQueue { now }
        val key = BotCasualSegments.BotCasualBurst.Key("a", "s")
        assertEquals(BotCasualSegments.BotCasualBurstQueue.Admission.Start(2_500L), queue.admit(key, "一", emptyList()))
        now = 1_500L
        assertEquals(BotCasualSegments.BotCasualBurstQueue.Admission.Joined, queue.admit(key, "二", emptyList()))
        assertEquals(1_000L, queue.remainingMs(key))
        now = 3_000L
        assertEquals(0L, queue.remainingMs(key))
        // 超时后再发是新的一轮，不会带走旧批。
        assertEquals(BotCasualSegments.BotCasualBurstQueue.Admission.Start(2_500L), queue.admit(key, "四", emptyList()))
        assertEquals("四", queue.collect(key))
        assertNull(queue.collect(key))
    }

    @Test
    fun burstBypassCoversStopApprovalAndWorkCommands() {
        assertTrue(BotCasualSegments.BotCasualBurst.bypasses("暂停任务", emptyList()))
        assertTrue(BotCasualSegments.BotCasualBurst.bypasses("确认", emptyList()))
        assertTrue(BotCasualSegments.BotCasualBurst.bypasses("帮我整理一下报告", emptyList()))
        assertFalse(BotCasualSegments.BotCasualBurst.bypasses("窗外的云很好看", emptyList()))
    }

    @Test
    fun extractiveSummaryCarriesRecoverableTimeRange() {
        val rows = history(10)
        val candidate = checkNotNull(plan(rows))
        val range = BotCasualSegments.timeRange(
            BotConversationRecoveryContract.splitConversationSegments(
                "a", "s",
                rows.dropLast(1).map {
                    RecoverableChatMessage(it.id.toString(), "a", "s", it.role.name, it.content, it.createdAt)
                },
            ),
        )
        assertTrue(range.startsWith("Time range: "))
        assertTrue(range.contains(rows.first().id.toString()))
        assertTrue(candidate.checkpoint.summaryText.contains("Time range: "))
    }

    @Test
    fun twentyOneEntriesAndTwoHourGapRollLikeTheTwentyBoundary() {
        assertEquals(21, history(10).size)
        assertNotNull(plan(history(10)))
        assertEquals(2, plan(history(2, 120))?.older?.size)
        assertNull(plan(history(2, 54)))
    }

    @Test
    fun historyActionUsesIdentityEvenWithIdenticalWording() {
        for (rows in listOf(history(2, 56), history(10))) {
            val transcript = rows.map { message ->
                val role = if (message.role == MessageRole.USER) Role.USER else Role.BOT
                PublishedMessage(message.id.toString(), role, "Identical wording", message.createdAt, message.seq)
            }
            val timeline = BotCasualTimeline(transcript) { false }
            val key = timeline.earlierQuestions[transcript.last().messageId]
            assertEquals(transcript.first().messageId, key)
            assertEquals(0, timeline.positions[key])
        }
    }
}
