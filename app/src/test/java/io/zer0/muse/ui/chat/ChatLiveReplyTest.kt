package io.zer0.muse.ui.chat

import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.muse.data.session.ChatCheckpointBody
import io.zer0.muse.data.session.CheckpointOwner
import io.zer0.muse.data.session.MessageMarkers
import io.zer0.muse.data.session.chatCheckpointOwner
import io.zer0.muse.schedule.ChatGenerationManager
import io.zer0.muse.session.ConversationSessionManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ChatLiveReplyTest {
    private val question = UIMessage(role = MessageRole.USER, content = "A")
    private val reply = UIMessage(role = MessageRole.ASSISTANT, content = "", parentGroupId = question.id.toString())
    private fun projection() = ChatLiveReply(
        "generation", 1, question.id, reply, ChatStreamState(isStreaming = true, isWaitingFirstToken = true),
    )

    @Test
    fun anUnrelatedHeartbeatCannotClearPendingOrReopenStoppedAndFinishedGenerations() {
        val live = projection()
        assertTrue(observedChatStreaming(null, null, 1, acceptingSend = true, current = true))
        assertFalse(observedChatStreaming(null, null, 1, acceptingSend = false, current = true))
        assertTrue(observedChatStreaming("generation", live, 1, acceptingSend = false, current = false))
        assertFalse(observedChatStreaming("generation", live, 2, acceptingSend = false, current = true))
        live.requestEnd("generation", ChatEndRequest.INTERJECT)
        assertFalse(observedChatStreaming("generation", live, 1, acceptingSend = false, current = false))
        val completed = projection()
        completed.updateStream { ChatStreamState() }
        assertFalse(observedChatStreaming("generation", completed, 1, acceptingSend = false, current = false))
    }

    @Test
    fun delayedStreamSurvivesReleaseAndReattachWithoutResubmission() = runTest {
        val owner = ConversationSessionManager(backgroundScope)
        val manager = ChatGenerationManager(backgroundScope, owner)
        val live = projection()
        var requests = 0
        var saved = listOf(question)
        owner.acquire("A")
        val job = manager.launchGeneration("A", reply.id.toString(), "title", "generation") {
            flow {
                requests++
                delay(6_000)
                emit("first")
                delay(31_000)
                emit("first" + "x".repeat(50_000))
            }.collect { body ->
                live.publish(reply.id, body)
                live.updateStream { it.copy(isWaitingFirstToken = false) }
            }
            saved = live.merge(saved)
        }
        runCurrent()
        owner.release("A")
        owner.acquire("B")
        val b = listOf(question.copy(id = kotlin.uuid.Uuid.random(), content = "B"))
        advanceTimeBy(7_000)
        assertEquals(b, live.merge(b))
        owner.release("B")
        owner.acquire("A")
        assertTrue(job.isActive && manager.isStreaming("A"))
        assertFalse(live.stream.isWaitingFirstToken)
        assertEquals("first", live.merge(saved).last().content)
        owner.release("A")
        advanceTimeBy(32_000)
        assertFalse(manager.isStreaming("A"))
        assertEquals(50_005, saved.last().content.length)
        assertEquals(1, requests)
    }

    @Test
    fun stopOneSessionWhileAnotherWaitsForExplicitApproval() = runTest {
        val owner = ConversationSessionManager(backgroundScope)
        val manager = ChatGenerationManager(backgroundScope, owner)
        val gate = CompletableDeferred<Unit>()
        var tools = 0
        owner.acquire("A")
        val a = manager.launchGeneration("A", "r1", "title") { gate.await(); tools++ }
        val b = manager.launchGeneration("B", "r2", "title") { gate.await(); tools++ }
        runCurrent()
        owner.release("A")
        manager.stop("B")
        advanceTimeBy(90_000)
        assertTrue(a.isActive && b.isCancelled)
        assertEquals(0, tools)
        gate.complete(Unit)
        runCurrent()
        assertEquals(1, tools)
        assertFalse(manager.isStreaming("A"))
    }

    @Test
    fun interjectionKeepsOnlyTheOriginalTurnAndItsExistingProcess() {
        for (body in listOf("partial", "")) {
            val live = projection()
            live.publish(reply.id, body, "reasoning")
            assertFalse(live.requestEnd("older", ChatEndRequest.INTERJECT))
            assertNull(live.endRequest)
            assertTrue(live.requestEnd("generation", ChatEndRequest.INTERJECT))
            live.publish(reply.id, "late")
            assertFalse(live.requestEnd("generation", ChatEndRequest.STOP))
            val restored = live.merge(listOf(question, reply.copy(favorite = true, imageBase64List = listOf("photo")))).last()
            assertEquals(body, restored.content)
            assertEquals("reasoning", restored.reasoning)
            assertTrue(restored.favorite)
            assertEquals(listOf("photo"), restored.imageBase64List)
            assertNull(MessageMarkers.continuationPrefix(restored.content))
        }
    }

    @Test
    fun stopAndInterjectionAreClassifiedBeforeTheNextDraftIsAccepted() {
        val prior = MessageMarkers.markRestartInterrupted("""{"elapsed":42}""", uncertainTool = true, pendingCallId = "old")
        val partial = reply.copy(content = "before", reasoningReceiptJson = prior)
        val interject = projection()
        assertTrue(interject.requestEnd("generation", ChatEndRequest.INTERJECT))
        assertNull(interject.settledPartial(null))
        val kept = requireNotNull(interject.settledPartial(partial))
        assertEquals("before", kept.content)
        assertEquals("""{"elapsed":42}""", kept.reasoningReceiptJson)
        assertNull(MessageMarkers.restartInterruption(kept.reasoningReceiptJson))
        val stop = projection()
        assertTrue(stop.requestEnd("generation", ChatEndRequest.STOP))
        val stopped = requireNotNull(stop.settledPartial(partial))
        assertEquals("before", MessageMarkers.continuationPrefix(stopped.content))
        assertNull(MessageMarkers.restartInterruption(stopped.reasoningReceiptJson))
    }

    @Test
    fun checkpointRoundTripPreservesSpaceAndDistinguishesLegacyBlankFromNewBlank() {
        for (body in listOf("", "a:b\nline", "x".repeat(50_000))) {
            val checkpoint = ChatCheckpointBody("assistant", "space:1", body, "run")
            val raw = checkpoint.encode("room", "question", "reply", 7)
            assertEquals(checkpoint, ChatCheckpointBody.read(raw, "room", "question", "reply", 7))
            assertTrue(runCatching { ChatCheckpointBody.read(raw, "room", "question", "reply", 8) }.isFailure)
            assertTrue(runCatching { ChatCheckpointBody.read(raw, "other", "question", "reply", 7) }.isFailure)
            assertTrue(runCatching { ChatCheckpointBody.read(raw, "room", "other", "reply", 7) }.isFailure)
            assertTrue(runCatching { ChatCheckpointBody.read(raw, "room", "question", "other", 7) }.isFailure)
            assertNull(ChatCheckpointBody.read(body, "room", "question", "reply", 7))
        }
    }

    @Test
    fun assistantRoomOwnershipComesFromTheWriterAndCannotCrossToAnExternalEngine() {
        val managed = ChatCheckpointBody("assistant", "space", "", "run", agentSession = true)
        val restored = ChatCheckpointBody.read(managed.encode("A", "q", "r", 5), "A", "q", "r", 5)
        assertEquals(CheckpointOwner.CHAT, chatCheckpointOwner(restored, "assistant", true, false))
        assertEquals(CheckpointOwner.OTHER_ENGINE, chatCheckpointOwner(null, "assistant", true, false))
        assertEquals(CheckpointOwner.OTHER_ENGINE, chatCheckpointOwner(null, "assistant", false, true))
        assertEquals(CheckpointOwner.MISMATCH, chatCheckpointOwner(restored, "other", true, false))
        assertEquals(CheckpointOwner.MISMATCH, chatCheckpointOwner(restored, "assistant", true, true))
        assertEquals(CheckpointOwner.MISMATCH, chatCheckpointOwner(restored, "assistant", false, false))
    }

    @Test
    fun restoringTheOtherQuestionVariantCannotAttachAnOlderReply() {
        val other = question.copy(id = kotlin.uuid.Uuid.random(), content = "B")
        val live = projection()
        live.publish(reply.id, "A only")
        assertEquals(listOf(other), live.merge(listOf(other)))
        assertEquals("A only", live.merge(listOf(question)).last().content)
        val legacy = MessageMarkers.markRestartInterrupted(null, uncertainTool = false)
        assertNull(MessageMarkers.restartInterruption(legacy)?.assistantId)
        assertNull(MessageMarkers.restartInterruption(legacy)?.questionId)
        val receipt = MessageMarkers.markRestartInterrupted(
            legacy, uncertainTool = false, spaceId = "space", assistantId = "assistant", questionId = question.id.toString(),
        )
        val origin = requireNotNull(MessageMarkers.restartInterruption(receipt))
        assertEquals(question.id.toString(), origin.questionId)
        assertEquals("assistant", origin.assistantId)
    }

    @Test
    fun staleHeartbeatCannotStopTheNextTurn() = runTest {
        val manager = ChatGenerationManager(backgroundScope, ConversationSessionManager(backgroundScope))
        val gate = CompletableDeferred<Unit>()
        manager.launchGeneration("A", "old", "title") { gate.await() }
        val stale = manager.activeGenerations.value.getValue("A").copy(heartbeatNanos = System.nanoTime() - 60_000_000_000)
        val replacement = manager.launchGeneration("A", "new", "title") { gate.await() }
        runCurrent()
        manager.stopIfStale(stale, 1_000)
        assertTrue(replacement.isActive)
        gate.complete(Unit)
        runCurrent()
    }

    @Test
    fun genuineFailureRetainsPartialBodyAndLeavesNoBusyOwner() = runTest {
        val manager = ChatGenerationManager(backgroundScope, ConversationSessionManager(backgroundScope))
        val live = projection()
        var confirmed = ""
        manager.launchGeneration("A", "reply", "title") {
            try {
                flow<String> {
                    emit("saved")
                    delay(500)
                    throw java.io.IOException("synthetic")
                }.collect { live.publish(reply.id, it) }
            } catch (_: java.io.IOException) {
                confirmed = MessageMarkers.markInterrupted(live.merge(listOf(question)).last().content)
            }
        }
        advanceTimeBy(501)
        assertEquals("saved", MessageMarkers.continuationPrefix(confirmed))
        assertFalse(manager.isStreaming("A"))
    }
}
