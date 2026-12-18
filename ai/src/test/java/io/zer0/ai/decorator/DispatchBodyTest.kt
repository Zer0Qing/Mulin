package io.zer0.ai.decorator

import io.zer0.ai.core.ChatCompletion
import io.zer0.ai.core.ChatRequest
import io.zer0.ai.core.ChatStreamEvent
import io.zer0.ai.core.Model
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.ProviderHttpSupport
import io.zer0.ai.core.ProviderRequestPolicy
import io.zer0.ai.core.retryDelayMillis
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DispatchBodyTest {
    private class LocalTransport(val write: suspend (RequestBody) -> Unit) :
        ProviderHttpSupport(ProviderConfig("offline", "Offline")) {
        override val id = "offline"
        override val displayName = id
        override fun streamChat(request: ChatRequest) = emptyFlow<ChatStreamEvent>()
        override suspend fun completeText(request: ChatRequest): ChatCompletion {
            write(generationBody(request, "fixture".toRequestBody()))
            return ChatCompletion(text = "done")
        }
    }

    private fun request() = ChatRequest(emptyList(), Model("fixture", providerId = "offline"))

    @Test fun secondWriteDenialIsNotRetryableAndDoesNotRepeatAdmission() = runBlocking {
        var valid = true
        var admits = 0
        var checks = 0
        val gate = CheckedDispatch(admit = { admits++ }) {
            checks++
            check(valid)
        }
        val buffer = Buffer()
        val local = LocalTransport { body ->
            body.writeTo(buffer)
            valid = false
            val failure = checkNotNull(runCatching { body.writeTo(buffer) }.exceptionOrNull())
            assertNull(ProviderRequestPolicy(retryCount = 2).retryDelayMillis(failure, 0))
            assertTrue(failure is IllegalStateException)
        }
        RateLimitDecorator(local, 0, 1).completeText(request(), gate)
        assertEquals(1, admits)
        assertEquals(3, checks)
        assertEquals("fixture", buffer.readUtf8())
    }

    @Test fun retryRechecksButDoesNotReadmit() = runBlocking {
        var admits = 0
        var checks = 0
        val gate = CheckedDispatch(admit = { admits++ }) { checks++ }
        val buffer = Buffer()
        val queue = RateLimitDecorator(LocalTransport { it.writeTo(buffer) }, 0, 1)
        val one = request()
        repeat(2) { queue.completeText(one, gate) }
        assertEquals(4, checks)
        assertEquals(1, admits)
        assertEquals("fixturefixture", buffer.readUtf8())
    }

    @Test fun abortCancelsSlowBodyCheckAndReleasesPermit() = slowCheck(false)
    @Test fun ownerCancellationStopsSlowBodyCheckAndReleasesPermit() = slowCheck(true)

    private fun slowCheck(cancelOwner: Boolean) = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val stopped = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Boolean>()
        val bytes = Buffer()
        val req = request()
        var checks = 0
        val gate = CheckedDispatch {
            if (++checks > 1) {
                entered.complete(Unit)
                try {
                    release.await()
                } finally {
                    stopped.complete(Unit)
                }
            }
        }
        val queue = RateLimitDecorator(LocalTransport { body ->
            try {
                body.writeTo(bytes)
            } catch (failure: Exception) {
                cancelled.complete(failure is CancellationException)
                throw failure
            }
        }, 0, 1)
        val job = async(Dispatchers.IO) { runCatching { queue.completeText(req, gate) } }
        withTimeout(5000) { entered.await() }
        if (cancelOwner) job.cancel() else req.abortSignal.abort()
        val prompt = withTimeoutOrNull(1500) { stopped.await(); true }
        release.complete(Unit)
        withTimeout(5000) { job.join() }
        assertEquals(true, prompt)
        assertTrue(withTimeout(2000) { cancelled.await() })
        assertEquals(0L, bytes.size)
        assertEquals(0, req.abortSignal.listenerCount)
        withTimeout(3000) { queue.completeText(request()) }
        assertEquals("fixture", bytes.readUtf8())
    }

    @Test fun normalConversationHasNoSharedAuthorizationOrReplayCheck() = runBlocking {
        val bytes = Buffer()
        var calls = 0
        val queue = RateLimitDecorator(LocalTransport { it.writeTo(bytes); it.writeTo(bytes) }, 0, 1)
        queue.completeText(request()) { calls++ }
        assertEquals(1, calls)
        assertEquals("fixturefixture", bytes.readUtf8())
    }

    @Test fun abortDuringQueueDoesNotWaitForTheOtherChatOrCancelIt() = runBlocking {
        val occupied = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val stopped = CompletableDeferred<Unit>()
        val bytes = Buffer()
        val queue = RateLimitDecorator(LocalTransport {
            occupied.complete(Unit)
            release.await()
            it.writeTo(bytes)
        }, 0, 1)
        val hold = async { queue.completeText(request()) }
        occupied.await()
        val pending = request()
        val job = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            try {
                queue.completeText(pending, CheckedDispatch { })
            } finally {
                stopped.complete(Unit)
            }
        }
        pending.abortSignal.abort()
        val immediate = withTimeoutOrNull(1500) { stopped.await(); true }
        release.complete(Unit)
        assertEquals("done", hold.await().text)
        job.join()
        assertEquals(true, immediate)
        assertTrue(job.isCancelled)
        assertEquals("fixture", bytes.readUtf8())
        assertEquals(0, pending.abortSignal.listenerCount)
    }
    @Test fun internalTimeoutSettlesAsNonRetryableFailureAndReleasesPermit() = runBlocking {
        val bytes = Buffer()
        val req = request()
        var checks = 0
        val queue = RateLimitDecorator(LocalTransport { it.writeTo(bytes) }, 0, 1)
        val failure = runCatching {
            queue.completeText(req, CheckedDispatch {
                if (++checks > 1) kotlinx.coroutines.awaitCancellation()
            })
        }.exceptionOrNull()
        assertTrue(failure is IllegalStateException && failure !is CancellationException)
        assertNull(ProviderRequestPolicy(retryCount = 2).retryDelayMillis(checkNotNull(failure), 0))
        assertEquals(0L, bytes.size)
        assertEquals(0, req.abortSignal.listenerCount)
        assertTrue(!req.abortSignal.aborted)
        assertEquals("done", withTimeout(2000) { queue.completeText(request()) }.text)
    }

    @Test fun finalStopPermitRunsAfterSlowVerificationOnEveryWrite() = runBlocking {
        val bytes = Buffer()
        var checks = 0
        var admits = 0
        var running = true
        val gate = CheckedDispatch(admit = { admits++ }, beforeWrite = { check(running) }) {
            if (++checks == 3) running = false
        }
        val local = LocalTransport { body ->
            body.writeTo(bytes)
            assertTrue(runCatching { body.writeTo(bytes) }.exceptionOrNull() is IllegalStateException)
        }
        RateLimitDecorator(local, 0, 1).completeText(request(), gate)
        assertEquals("fixture", bytes.readUtf8())
        assertEquals(1, admits)
        assertEquals(3, checks)
    }
}
