package io.zer0.ai.core

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class CompletedUtilityTest {
    @Test
    fun onlyAFinishedUtilityResponseCanBeSaved() = runBlocking {
        val part = ChatStreamEvent.ContentDelta("partial")
        val preview = mutableListOf<String>()
        val text = flowOf(part, ChatStreamEvent.Done(), part).collectCompletedText { preview.add(it) }
        assertEquals("partial", text.text)
        assertEquals(listOf("partial"), preview)
        val endings = listOf(
            ChatStreamEvent.Error("failed"),
            ChatStreamEvent.StreamInterrupted("cut off"),
            ChatStreamEvent.Done("length"),
            ChatStreamEvent.Done("MAX_TOKENS"),
            ChatStreamEvent.Done("safety"),
            ChatStreamEvent.Done("incomplete"),
        )
        for (end in endings) {
            val result = runCatching { flowOf(part, end, ChatStreamEvent.Done("stop")).collectCompletedText() }
            assertTrue(result.exceptionOrNull() is ProviderException)
        }
        assertTrue(runCatching { flowOf(part).collectCompletedText() }.exceptionOrNull() is ProviderException)
        for (end in listOf("end_turn", "STOP", "stop_sequence", "completed")) {
            assertEquals("partial", flowOf(part, ChatStreamEvent.Done(end)).collectCompletedText().text)
        }
    }

    @Test
    fun leavingAProbeStopsTheBlockingCall() = runBlocking {
        val started = CompletableDeferred<AbortSignal>()
        val stopped = CountDownLatch(1)
        val provider = object : Provider {
            override val id = "test"
            override val displayName = "test"
            override fun streamChat(request: ChatRequest) = emptyFlow<ChatStreamEvent>()
            override suspend fun completeText(request: ChatRequest): ChatCompletion {
                request.abortSignal.addAbortListener(stopped::countDown).use {
                    started.complete(request.abortSignal)
                    check(stopped.await(8, TimeUnit.SECONDS))
                    return ChatCompletion("unused")
                }
            }
        }
        val probe = async { provider.healthCheck(Model(id = "fixture", providerId = provider.id)) }
        val signal = withTimeout(4_000) { started.await() }
        assertFalse(signal.aborted)
        withTimeout(3_000) { probe.cancelAndJoin() }
        assertTrue(signal.aborted)
        assertEquals(0L, stopped.count)
        assertEquals(0, signal.listenerCount)
    }
}
