package io.zer0.muse.data.provider

import io.zer0.ai.core.ChatRequest
import io.zer0.ai.core.ChatStreamEvent
import io.zer0.ai.core.Model
import io.zer0.ai.core.Provider
import io.zer0.ai.core.ProviderConfig
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProviderStreamProbeTest {
    @Test
    fun visibleTextAndExplicitTerminalVerifyExactlyOneRequest() = runTest {
        val fixture = Fixture(flowOf(ChatStreamEvent.ContentDelta("OK"), ChatStreamEvent.Done("stop")))
        assertEquals(ProviderStreamProbeResult.Verified, fixture.probe.checkModelStream(config, model))
        val request = fixture.requests.single()
        assertEquals(model.id, request.model.id)
        assertEquals(config.id, request.model.providerId)
        assertTrue(request.singleAttempt)
        assertTrue(request.abortSignal.aborted)
        assertNull(request.tools)
        assertEquals(listOf(config), fixture.destinations)
    }

    @Test
    fun missingTerminalReasoningOnlyAndAbnormalTerminationDoNotVerify() = runTest {
        val text = ChatStreamEvent.ContentDelta("partial")
        for (events in listOf(
            listOf(text),
            listOf(text, ChatStreamEvent.Done("length")),
            listOf(text, ChatStreamEvent.FallbackNotice("fallback"), ChatStreamEvent.Done("stop")),
            listOf(text, ChatStreamEvent.StreamInterrupted("disconnected")),
        )) {
            val fixture = Fixture(flowOf(*events.toTypedArray()))
            assertEquals(ProviderStreamProbeResult.Unconfirmed, fixture.probe.checkModelStream(config, model))
            assertEquals(1, fixture.requests.size)
        }
        val reasoning = Fixture(flowOf(ChatStreamEvent.ReasoningDelta("thinking"), ChatStreamEvent.Done("stop")))
        assertEquals(
            ProviderStreamProbeResult.Failed(ProviderProbeFailure.NO_VISIBLE_REPLY),
            reasoning.probe.checkModelStream(config, model),
        )
    }

    @Test
    fun rateLimitDoesNotChangeRouteOrTryAgain() = runTest {
        val limited = Fixture(flowOf(ChatStreamEvent.Error("HTTP 429")))
        assertEquals(
            ProviderStreamProbeResult.Failed(ProviderProbeFailure.RATE_LIMIT),
            limited.probe.checkModelStream(config, model),
        )
        assertEquals(1, limited.requests.size)
        assertEquals(listOf(config), limited.destinations)
    }

    @Test
    fun cancellationClosesTheOnlyRequestAndDisabledStreamingDoesNotStartOne() = runTest {
        val started = CompletableDeferred<Unit>()
        val fixture = Fixture(
            flow {
                started.complete(Unit)
                awaitCancellation()
            },
        )
        val job = launch { fixture.probe.checkModelStream(config, model) }
        started.await()
        job.cancelAndJoin()
        assertTrue(fixture.requests.single().abortSignal.aborted)

        fixture.probe.checkModelStream(config, model.copy(supportsStreaming = false))
        assertEquals(1, fixture.requests.size)
    }

    @Test
    fun inlineThinkingAndPostTerminalTextAreNotVisibleReplies() = runTest {
        val cases = listOf(
            listOf(ChatStreamEvent.ContentDelta("<thi"), ChatStreamEvent.ContentDelta("nk>thought</think>"), ChatStreamEvent.Done()),
            listOf(ChatStreamEvent.Done(), ChatStreamEvent.ContentDelta("late body")),
        )
        for (events in cases) {
            val fixture = Fixture(flowOf(*events.toTypedArray()))
            assertEquals(ProviderStreamProbeResult.Failed(ProviderProbeFailure.NO_VISIBLE_REPLY), fixture.probe.checkModelStream(config, model))
            assertEquals(1, fixture.requests.size)
        }
    }

    private class Fixture(private val events: Flow<ChatStreamEvent>) {
        val requests = mutableListOf<ChatRequest>()
        val destinations = mutableListOf<ProviderConfig>()
        val probe = ProviderConnectionProbe { requested ->
            destinations += requested
            object : Provider {
                override val id = requested.id
                override val displayName = requested.displayName

                override fun streamChat(request: ChatRequest): Flow<ChatStreamEvent> {
                    requests += request
                    return events
                }
            }
        }
    }

    private companion object {
        val model = Model(id = "fixture-chat", providerId = "fixture")
        val config = ProviderConfig(
            id = "fixture",
            displayName = "Fixture",
            baseUrl = "https://example.test",
            models = listOf(model),
        )
    }
}
