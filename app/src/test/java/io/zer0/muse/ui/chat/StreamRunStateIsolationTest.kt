package io.zer0.muse.ui.chat

import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.uuid.Uuid

class StreamRunStateIsolationTest {
    @Test
    fun `switching during the ownership read keeps the run branch and attachment ids`() = runTest {
        val a = UIMessage(role = MessageRole.USER, content = "A input")
        val b = UIMessage(role = MessageRole.USER, content = "B private input")
        val displayed = mutableListOf(a)
        val attachments = mutableSetOf("A-document")
        val run = StreamRunState("A", Uuid.random(), false, ChatUiState(), displayed, "A-space", attachmentDocIds = attachments)
        val reading = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        val prepared = async {
            run.verifiedBranchHistory { sessionId, ids ->
                reading.complete(Unit)
                resume.await()
                assertEquals("A", sessionId)
                assertEquals(setOf(a.id.toString()), ids)
                ids
            }
        }
        reading.await()
        displayed.clear()
        displayed.add(b)
        attachments.clear()
        attachments.add("B-document")
        resume.complete(Unit)
        assertEquals(listOf(a), prepared.await())
        assertEquals(setOf("A-document"), run.sessionAttachments)
        assertEquals("A-space", run.spaceId)
        assertEquals("A", run.generationIdentity.sessionId)
    }

    @Test
    fun `a candidate branch with an unowned message cannot reach the provider`() = runTest {
        val foreign = UIMessage(role = MessageRole.USER, content = "foreign")
        val run = StreamRunState("A", Uuid.random(), false, ChatUiState(), listOf(foreign), "A-space")
        val rejected = runCatching { run.verifiedBranchHistory { _, _ -> emptySet() } }.exceptionOrNull()
        assertTrue(rejected is IllegalStateException)
    }

    @Test
    fun `a prior stopped placeholder does not poison the next request`() = runTest {
        val first = UIMessage(role = MessageRole.USER, content = "first question")
        val empty = UIMessage(role = MessageRole.ASSISTANT, content = " ", parentGroupId = first.id.toString())
        val second = UIMessage(role = MessageRole.USER, content = "new question")
        val run = StreamRunState("A", Uuid.random(), false, ChatUiState(), listOf(first, empty, second), "A-space")

        val history = run.verifiedBranchHistory { _, ids ->
            assertEquals(setOf(first.id.toString(), second.id.toString()), ids)
            ids
        }

        assertEquals(listOf(first, second), history)
    }
}
