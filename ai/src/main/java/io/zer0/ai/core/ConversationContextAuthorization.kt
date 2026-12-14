package io.zer0.ai.core

import io.zer0.common.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** Authorization for one turn that incorporates a persisted conversation summary. */
class ConversationContextAuthorization(
    private val permissionIsCurrent: () -> Boolean,
    private val verifySources: suspend () -> Boolean,
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<ConversationContextAuthorization>

    private val rejected = AtomicBoolean(false)

    fun isCurrent(): Boolean {
        if (rejected.get()) return false
        val current = try {
            permissionIsCurrent()
        } catch (error: Exception) {
            Logger.w(TAG, "Could not verify conversation context permission (${error.javaClass.name})")
            false
        }
        if (!current) rejected.set(true)
        return !rejected.get()
    }

    internal suspend fun prepareWrite(signal: AbortSignal): () -> Unit {
        val job = currentCoroutineContext().job
        job.ensureActive()
        if (signal.aborted) throw CancellationException("Chat request cancelled")
        if (!isCurrent()) throw ConversationContextChangedException()
        val sourcesAreCurrent = try {
            verifySources()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Logger.w(TAG, "Could not verify conversation context sources (${error.javaClass.name})")
            false
        }
        job.ensureActive()
        if (signal.aborted) throw CancellationException("Chat request cancelled")
        if (!sourcesAreCurrent) rejected.set(true)
        if (!isCurrent()) throw ConversationContextChangedException()
        return {
            // The transport invokes this on its own thread, including every repeated body write.
            if (!job.isActive || signal.aborted) throw InterruptedIOException("Chat request cancelled")
            if (!isCurrent()) throw ConversationContextChangedException()
        }
    }
}

class ConversationContextChangedException : IOException("Memory changed during this reply. Try again.")

private const val TAG = "ConversationContextAuthorization"
