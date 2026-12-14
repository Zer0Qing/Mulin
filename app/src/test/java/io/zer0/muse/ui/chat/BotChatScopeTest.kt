package io.zer0.muse.ui.chat

import io.zer0.muse.R
import io.zer0.muse.data.subagent.SubagentThreadStore.ThreadEntry
import io.zer0.muse.schedule.awaitCommitteeStage
import io.zer0.muse.tools.DeferredResultStore
import io.zer0.muse.tools.DeferredResultStore.DeferredTask
import io.zer0.muse.tools.DeferredResultStore.TaskStatus
import io.zer0.muse.tools.DelegationOrigin
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BotChatScopeTest {
    private val threads = listOf(ThreadEntry("thread", "helper", "a", 1L), ThreadEntry("other", "helper", "b", 2L))
    private val committee = DeferredTask("committee", "a", null, null, "topic", TaskStatus.PENDING)

    @Test
    fun unchangedSnapshotsFollowSessionAndVisibleBranchWithoutCountingTheSameThreadTwice() {
        val anchored = committee.copy(
            taskId = "one",
            threadId = "thread",
            origin = DelegationOrigin(DelegationOrigin.Surface.CHAT, "a", "owner", "turn", "anchor", "run"),
        )
        val tasks = listOf(committee, anchored, anchored.copy(taskId = "two"))
        val first = SubagentActivity.scoped("a", threads, tasks, setOf("anchor"))
        assertEquals(3, first.count)
        assertTrue(first.unpairedThreads.isEmpty())
        assertEquals(listOf("committee", "one", "two"), first.pending.map { it.taskId })
        val second = SubagentActivity.scoped("b", threads, tasks)
        assertTrue(second.pending.isEmpty())
        assertEquals("other", second.unpairedThreads.single().threadId)
        assertTrue(SubagentActivity.scoped(null, threads, tasks).isEmpty)
        assertTrue(SubagentActivity.scoped("", threads, tasks).isEmpty)
        assertEquals(1, SubagentActivity.scoped("a", threads, tasks, emptySet()).count)
        assertEquals(2, SubagentActivity.scoped("a", threads, listOf(committee)).count)
        assertEquals(first, SubagentActivity.scoped("a", threads, tasks, setOf("anchor")))
    }

    @Test
    fun cancellingEitherCommitteeStageStopsOnlyItsProducerAndSkipsTheNextStage() = runTest {
        for (cancelSummary in listOf(false, true)) {
            val store = DeferredResultStore(null)
            store.defer("committee", "a", null, null, "topic")
            val round = Job()
            val summary = Job()
            val unrelated = Job()
            val started = CompletableDeferred<Unit>()
            var summaryCount = 0
            val producer = launch(start = CoroutineStart.LAZY) {
                if (awaitCommitteeStage(5000L) {
                        if (!cancelSummary) started.complete(Unit)
                        round
                    }
                ) {
                    summaryCount++
                    awaitCommitteeStage(5000L) {
                        started.complete(Unit)
                        summary
                    }
                }
            }
            store.attachJob("committee", producer)
            producer.start()
            if (cancelSummary) round.complete()
            started.await()
            store.abort("committee")
            producer.join()
            assertTrue(producer.isCancelled)
            assertTrue(if (cancelSummary) summary.isCancelled else round.isCancelled)
            assertEquals(if (cancelSummary) 1 else 0, summaryCount)
            assertTrue(unrelated.isActive)
            assertEquals(TaskStatus.ABORTED, store.tasks.value["committee"]?.status)
            assertTrue(store.pendingCompletions("a").isEmpty())
            summary.cancel()
            unrelated.cancel()
        }
    }

    @Test
    fun committeeTimeoutCancelsTheRunningStage() = runTest {
        val job = Job()
        assertFalse(awaitCommitteeStage(10L) { job })
        assertTrue(job.isCancelled)
        assertFalse(awaitCommitteeStage(10L) { null })
    }

    @Test
    fun delegationRejectsDrawingStreamingAndAnUnavailableComposer() {
        val chat = ChatUiState().copy(currentSessionId = "a")
        assertNull(delegationProblem(chat, "a"))
        assertEquals(R.string.bot_exit_draw_first, delegationProblem(chat.copy(isDrawMode = true), "a"))
        assertEquals(R.string.bot_chat_busy, delegationProblem(chat.copy(isStreaming = true), "a"))
        assertEquals(R.string.bot_chat_busy, delegationProblem(chat, null))
        assertEquals(R.string.bot_chat_busy, delegationProblem(chat.copy(isSwitchingSession = true), "a"))
    }

    @Test
    fun annotationRequiresSuccessfulStorageIncludingAfterASupersededWrite() = runTest {
        assertFalse(composerWriteSucceeded(null))
        assertFalse(composerWriteSucceeded(CompletableDeferred(false)))
        assertFalse(composerWriteSucceeded(CompletableDeferred<Boolean>().also { it.cancel() }))
        assertTrue(composerWriteSucceeded(CompletableDeferred(true)))
    }
}
