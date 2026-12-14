package io.zer0.ai.core

import io.zer0.common.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class ConversationContextFailureStaticFixTest {
    @Test
    fun permissionProbeFailureClosesTheWriteGateForTheTurn() = runBlocking(Logger.mutedContext()) {
        var probeFails = false
        val authorization = ConversationContextAuthorization(
            permissionIsCurrent = {
                if (probeFails) throw IllegalStateException("synthetic permission failure")
                true
            },
            verifySources = { true },
        )
        val authorizeWrite = authorization.prepareWrite(AbortSignal())
        authorizeWrite()

        probeFails = true
        assertThrows(ConversationContextChangedException::class.java) { authorizeWrite() }
        probeFails = false
        assertThrows(ConversationContextChangedException::class.java) { authorizeWrite() }
        assertFalse(authorization.isCurrent())
    }

    @Test
    fun sourceProbeFailureRejectsTheTurnWithoutRetryingTheProof() = runBlocking(Logger.mutedContext()) {
        var proofs = 0
        val authorization = ConversationContextAuthorization(permissionIsCurrent = { true }) {
            proofs++
            throw IOException("synthetic source failure")
        }

        repeat(2) {
            val failure = runCatching { authorization.prepareWrite(AbortSignal()) }.exceptionOrNull()
            assertTrue(failure is ConversationContextChangedException)
        }
        assertFalse(authorization.isCurrent())
        assertEquals(1, proofs)
    }

    @Test
    fun sourceProbeCancellationPropagatesWithoutRevokingPermission() = runBlocking {
        val cancelled = CancellationException("synthetic source cancellation")
        var cancelProof = true
        val authorization = ConversationContextAuthorization(permissionIsCurrent = { true }) {
            if (cancelProof) throw cancelled
            true
        }

        val failure = runCatching { authorization.prepareWrite(AbortSignal()) }.exceptionOrNull()
        assertSame(cancelled, failure)
        assertTrue(authorization.isCurrent())
        cancelProof = false
        val authorizeWrite = authorization.prepareWrite(AbortSignal())
        authorizeWrite()
    }
}
