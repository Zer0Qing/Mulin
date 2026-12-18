package io.zer0.ai.decorator

import io.zer0.ai.core.ChatCompletion
import io.zer0.ai.core.ChatRequest
import io.zer0.ai.core.ChatStreamEvent
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.Model
import io.zer0.ai.core.Provider
import io.zer0.ai.core.UIMessage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GroupMemoryDispatchGateTest {
    @Test
    fun streamAndCompletionCheckAfterWaitingAndReleaseTheRejectedPermit() = runTest {
        val provider = HeldProvider()
        val decorator = RateLimitDecorator(provider, requestLimitPerMinute = 0, maxConcurrentRequests = 1)
        val request = ChatRequest(
            messages = listOf(UIMessage(role = MessageRole.SYSTEM, content = "Synthetic memory")),
            model = Model("test", providerId = provider.id),
        )
        val current = async { decorator.streamChat(request).first() }
        provider.started.await()

        var authorized = true
        var checks = 0
        val check: suspend () -> Unit = {
            checks++
            if (!authorized) throw Revoked()
        }
        val queuedStream = async {
            try {
                decorator.streamChat(request, beforeDispatch = check).first()
                false
            } catch (expected: Revoked) {
                true
            }
        }
        val queuedCompletion = async {
            try {
                decorator.completeText(request, beforeDispatch = check)
                false
            } catch (expected: Revoked) {
                true
            }
        }
        yield()
        assertEquals(0, checks)
        assertFalse(queuedStream.isCompleted)
        assertFalse(queuedCompletion.isCompleted)

        authorized = false
        provider.release.complete(Unit)
        current.await()
        assertTrue(queuedStream.await())
        assertTrue(queuedCompletion.await())
        assertEquals(2, checks)
        assertEquals(1, provider.streamCalls)
        assertEquals(0, provider.completionCalls)
        assertEquals("ok", decorator.completeText(request).text)
        assertEquals(1, provider.completionCalls)
    }

    private class Revoked : IllegalStateException("Fixture authorization was revoked")

    private class HeldProvider : Provider {
        override val id = "fixture"
        override val displayName = "Fixture"
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var streamCalls = 0
        var completionCalls = 0

        override fun streamChat(request: ChatRequest) = flow {
            streamCalls++
            started.complete(Unit)
            release.await()
            emit(ChatStreamEvent.Done("stop"))
        }

        override suspend fun completeText(request: ChatRequest): ChatCompletion {
            completionCalls++
            return ChatCompletion(text = "ok")
        }
    }
}
