package io.zer0.muse.data.agentbot

import io.mockk.mockk
import io.zer0.ai.core.ChatStreamEvent
import io.zer0.muse.transformer.InternalMarkupSanitizer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class AgentStreamTimingTest {
    @Test
    fun toolDeltaFreezesBeforeDoneAndToolWaitIsExcludedFromTheNextSegment() = runBlocking {
        val fixture = Fixture()
        val first = flow {
            emit(ChatStreamEvent.ReasoningDelta("核对来源", isPublicSummary = true))
            assertEquals(1_000L, fixture.drafts.last().reasoningStartedAtMs)
            fixture.now = 1_700L
            emit(ChatStreamEvent.ToolCallDelta(0, "tool-1", AgentStreamCoordinator.TOOL_MISSION_STATUS, "{}"))
            fixture.assertFrozen(700L)
            emit(ChatStreamEvent.Done("tool_calls"))
            assertEquals(2, fixture.drafts.size)
        }
        val second = flow {
            assertEquals(6_700L, fixture.now)
            fixture.assertFrozen(700L)
            emit(ChatStreamEvent.ContentDelta("已找到来源。"))
            fixture.now = 6_800L
            emit(ChatStreamEvent.ReasoningDelta("核对发布日期", isPublicSummary = true))
            val draft = fixture.drafts.last()
            assertTrue(draft.text.isNotBlank())
            assertTrue(draft.isThinkingActive)
            assertEquals(6_100L, draft.reasoningStartedAtMs)
            fixture.now = 7_100L
            emit(ChatStreamEvent.ContentDelta("发布日期已经核对。"))
            fixture.assertFrozen(1_000L)
            emit(ChatStreamEvent.Done("stop"))
        }

        val outcome = fixture.run(first, second) { _, status ->
            if (status == StepExecutionStatus.RUNNING) {
                fixture.assertFrozen(700L)
                fixture.now += 5_000L
            }
        }
        assertEquals(1_000L, outcome.reasoningDurationMs)
    }

    @Test
    fun terminalAndFallbackEventsFreezeWithNoPendingCharacters() = runBlocking {
        val endings = listOf(
            ChatStreamEvent.Done("stop"),
            ChatStreamEvent.ImageDelta("AA=="),
            ChatStreamEvent.Error("planned error"),
            ChatStreamEvent.StreamInterrupted("planned interruption"),
            ChatStreamEvent.FallbackNotice("planned fallback"),
        )
        for (ending in endings) {
            val fixture = Fixture()
            fixture.run(
                flow {
                    emit(ChatStreamEvent.ReasoningDelta("核对请求", isPublicSummary = true))
                    assertEquals(1, fixture.drafts.size)
                    fixture.now = 1_500L
                    emit(ending)
                    fixture.assertFrozen(500L)
                    fixture.now = 8_000L
                },
            )
            fixture.assertFrozen(500L)
            assertEquals(2, fixture.drafts.size)
        }
    }

    @Test
    fun flowCompletionAndThrownErrorFreezeWithoutDone() = runBlocking {
        for (throws in listOf(false, true)) {
            val fixture = Fixture()
            val outcome = fixture.run(
                flow {
                    emit(ChatStreamEvent.ReasoningDelta("核对请求", isPublicSummary = true))
                    fixture.now = 1_250L
                    if (throws) throw IllegalStateException("planned upstream failure")
                },
            )
            fixture.assertFrozen(250L)
            assertEquals(250L, outcome.reasoningDurationMs)
            assertEquals(2, fixture.drafts.size)
        }
    }

    @Test
    fun blankReasoningStaysUntimedAndWhitespaceContentKeepsItsExistingBoundary() = runBlocking {
        val fixture = Fixture()
        val outcome = fixture.run(
            flow {
                emit(ChatStreamEvent.ReasoningDelta(""))
                emit(ChatStreamEvent.ReasoningDelta(" \n "))
                assertTrue(fixture.drafts.none { it.isThinkingActive || it.reasoningDurationMs != null })
                fixture.now = 2_000L
                emit(ChatStreamEvent.ReasoningDelta("核对请求", isPublicSummary = true))
                emit(ChatStreamEvent.ContentDelta(" "))
                fixture.assertFrozen(0L)
                fixture.now = 9_000L
                emit(ChatStreamEvent.Done("stop"))
            },
        )
        assertEquals(0L, outcome.reasoningDurationMs)
    }

    @Test
    fun cancellationDoesNotEmitAnotherDraftBeforeOrAfterAFreeze() = runBlocking {
        for (closeInStream in listOf(false, true)) {
            val fixture = Fixture()
            val ready = CompletableDeferred<Unit>()
            val job = launch {
                fixture.run(
                    flow {
                        emit(ChatStreamEvent.ContentDelta("部分正文。"))
                        emit(ChatStreamEvent.ReasoningDelta("核对请求", isPublicSummary = true))
                        fixture.now = 1_700L
                        if (closeInStream) emit(ChatStreamEvent.ToolCallDelta(index = 0))
                        ready.complete(Unit)
                        awaitCancellation()
                    },
                )
            }
            ready.await()
            val beforeCancel = fixture.drafts.toList()
            if (closeInStream) fixture.assertFrozen(700L) else assertTrue(beforeCancel.last().isThinkingActive)
            fixture.now = 20_000L
            job.cancelAndJoin()
            assertEquals(beforeCancel, fixture.drafts)
        }
    }

    @Test
    fun filteredOnlyReasoningAndReplayMetadataDoNotReachTheVisibleClock() = runBlocking {
        val fixture = Fixture()
        val outcome = fixture.run(
            flow {
                emit(
                    ChatStreamEvent.ReasoningDelta(
                        "<analysis>internal sample</analysis>",
                        signature = "example-signature",
                        encryptedContent = "example-ciphertext",
                        isPublicSummary = true,
                    ),
                )
                fixture.now = 1_900L
                emit(ChatStreamEvent.ToolCallDelta(index = 0))
                emit(ChatStreamEvent.Done("stop"))
            },
        )
        assertTrue(fixture.drafts.isNotEmpty())
        for (draft in fixture.drafts) {
            assertFalse(draft.isThinkingActive)
            assertNull(draft.reasoningStartedAtMs)
            assertNull(draft.reasoningDurationMs)
            assertTrue(InternalMarkupSanitizer.stripForDisplay(draft.reasoning).isBlank())
            assertTrue(draft.text.isBlank())
            assertFalse(draft.reasoning.contains("example-signature"))
            assertFalse(draft.reasoning.contains("example-ciphertext"))
        }
        assertNull(outcome.reasoningDurationMs)
    }

    @Test
    fun onlyPublicSummaryIsExposedAndASnapshotHasNoObservedDuration() = runBlocking {
        val fixture = Fixture()
        val outcome = fixture.run(flow {
            emit(ChatStreamEvent.ReasoningDelta("private chain", signature = "private-signature"))
            fixture.now += 5_000L
            emit(ChatStreamEvent.ReasoningDelta("<analysis>private block</analysis>公开摘要", isPublicSummary = true, isSnapshot = true))
            emit(ChatStreamEvent.ContentDelta("已核对。"))
            emit(ChatStreamEvent.Done("stop"))
        })
        assertTrue(fixture.drafts.any { it.reasoning == "公开摘要" })
        assertTrue(fixture.drafts.none { it.reasoning.contains("private") || it.isThinkingActive })
        assertEquals("公开摘要", BotReasoningSummary.read(outcome.reasoningReceiptJson))
        assertNull(outcome.reasoningDurationMs)
    }

    private class Fixture {
        var now = 1_000L
        val drafts = mutableListOf<AgentStreamCoordinator.StreamingDraft>()

        fun assertFrozen(duration: Long) {
            val draft = drafts.last()
            assertFalse(draft.isThinkingActive)
            assertNull(draft.reasoningStartedAtMs)
            assertEquals(duration, draft.reasoningDurationMs)
        }

        suspend fun run(
            vararg responses: Flow<ChatStreamEvent>,
            onToolStep: ((String, String) -> Unit)? = null,
        ): AgentStreamCoordinator.TurnOutcome {
            val rounds = responses.iterator()
            val coordinator = AgentStreamCoordinator(
                streamingClient = { _, _, _, _, _ -> rounds.next() },
                publication = mockk(relaxed = true),
                governor = BotResourceGovernor(),
                dependencies = AgentStreamCoordinatorDependencies(reasoningElapsedRealtime = { now }),
            )
            return coordinator.runStreamingTurn(
                identity = AgentTurnIdentity("timing-bot", "timing-session", "timing-request", 1),
                systemPrompt = "",
                history = emptyList(),
                userText = "请核对发布日期。",
                currentRequestRevision = { 1L },
                onDraft = { drafts.add(it) },
                onToolStep = onToolStep,
            )
        }
    }
}
