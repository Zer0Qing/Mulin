package io.zer0.muse.tools

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.zer0.muse.data.subagent.SubagentThreadStore
import java.util.Collections
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SubagentTaskTurnTest {

    @Test
    fun `queued replies run in acceptance order`() = runBlocking {
        val deferredStore = DeferredResultStore()
        val store = mockk<SubagentThreadStore>(relaxed = true)
        val executor = mockk<SkillExecutor>()
        val threadId = "thread-order"
        val firstStarted = CompletableDeferred<Unit>()
        val releaseFirst = CompletableDeferred<Unit>()
        val secondStarted = CompletableDeferred<Unit>()
        val releaseSecond = CompletableDeferred<Unit>()
        val events = Collections.synchronizedList(mutableListOf<String>())

        coEvery { store.getThread(threadId) } returns SubagentThreadStore.ThreadEntry(
            threadId = threadId,
            assistantId = "assistant-a",
            parentSessionId = "session-a",
            createdAt = 1L,
        )
        coEvery { store.runSerialized<Any>(any(), any()) } coAnswers {
            secondArg<suspend () -> Any>()()
        }
        coEvery { executor.delegateAgent(any()) } coAnswers {
            val request = firstArg<DelegationContract.DelegationRequest>()
            when (request.task) {
                "first" -> {
                    events += "first-start"
                    firstStarted.complete(Unit)
                    releaseFirst.await()
                    events += "first-end"
                }
                "second" -> {
                    events += "second-start"
                    secondStarted.complete(Unit)
                    releaseSecond.await()
                    events += "second-end"
                }
            }
            DelegationContract.DelegationResult(
                requestId = request.requestId,
                success = true,
                resultText = request.task,
            )
        }

        val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val firstTaskId = taskIdFrom(submitReply(threadId, "first", executor, store, deferredStore, appScope))
            withTimeout(5_000) { firstStarted.await() }

            val secondTaskId = taskIdFrom(submitReply(threadId, "second", executor, store, deferredStore, appScope))
            val startedBeforeFirstFinished = withTimeoutOrNull(250) { secondStarted.await() }
            assertFalse("A queued reply started before the active turn finished", startedBeforeFirstFinished != null)

            releaseFirst.complete(Unit)
            withTimeout(5_000) { secondStarted.await() }
            assertEquals(listOf("first-start", "first-end", "second-start"), events.toList())

            releaseSecond.complete(Unit)
            waitForCompleted(firstTaskId)
            waitForCompleted(secondTaskId)
        } finally {
            releaseFirst.complete(Unit)
            releaseSecond.complete(Unit)
            appScope.cancel()
        }
    }

    @Test
    fun `closing a thread leaves its running task active until cancelled separately`() = runBlocking {
        val deferredStore = DeferredResultStore()
        val store = mockk<SubagentThreadStore>(relaxed = true)
        val executor = mockk<SkillExecutor>()
        val threadId = "thread-close-running"
        val childStarted = CompletableDeferred<Unit>()
        val childCancelled = CompletableDeferred<Unit>()
        val childGate = CompletableDeferred<Unit>()

        coEvery { store.getThread(threadId) } returns SubagentThreadStore.ThreadEntry(
            threadId = threadId,
            assistantId = "assistant-a",
            parentSessionId = "session-a",
            createdAt = 1L,
        )
        coEvery { store.close(threadId) } returns true
        coEvery { store.runSerialized<Any>(any(), any()) } coAnswers {
            secondArg<suspend () -> Any>()()
        }
        coEvery { executor.delegateAgent(any()) } coAnswers {
            val request = firstArg<DelegationContract.DelegationRequest>()
            childStarted.complete(Unit)
            try {
                childGate.await()
            } catch (cancelled: CancellationException) {
                childCancelled.complete(Unit)
                throw cancelled
            }
            DelegationContract.DelegationResult(
                requestId = request.requestId,
                success = true,
                resultText = "late result",
            )
        }

        val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val taskId = taskIdFrom(submitReply(threadId, "keep running", executor, store, deferredStore, appScope))
            withTimeout(5_000) { childStarted.await() }

            val response = SubagentTool.execute(
                args = mapOf("action" to "close", "thread_id" to threadId),
                skillExecutor = executor,
                subagentThreadStore = store,
                deferredResultStore = deferredStore,
                appScope = appScope,
                hostSessionId = "session-a",
            )

            assertTrue(response.contains("closed for new replies"))
            assertTrue(response.contains("not stopped"))
            delay(100)
            assertFalse(childCancelled.isCompleted)

            SubagentTool.execute(
                args = mapOf("action" to "cancel", "task_id" to taskId),
                skillExecutor = executor,
                subagentThreadStore = store,
                deferredResultStore = deferredStore,
                appScope = appScope,
                hostSessionId = "session-a",
            )
            withTimeout(5_000) { childCancelled.await() }
        } finally {
            childGate.complete(Unit)
            appScope.cancel()
        }
    }

    @Test
    fun `another conversation cannot append to or close a thread`() = runBlocking {
        val deferredStore = DeferredResultStore()
        val store = mockk<SubagentThreadStore>(relaxed = true)
        val executor = mockk<SkillExecutor>()
        val threadId = "thread-private"
        coEvery { store.getThread(threadId) } returns SubagentThreadStore.ThreadEntry(
            threadId = threadId,
            assistantId = "assistant-a",
            parentSessionId = "session-a",
            createdAt = 1L,
        )

        val reply = SubagentTool.execute(
            args = mapOf("action" to "reply", "thread_id" to threadId, "task" to "intrude"),
            skillExecutor = executor,
            subagentThreadStore = store,
            deferredResultStore = deferredStore,
            appScope = this,
            hostSessionId = "session-b",
        )
        val close = SubagentTool.execute(
            args = mapOf("action" to "close", "thread_id" to threadId),
            skillExecutor = executor,
            subagentThreadStore = store,
            deferredResultStore = deferredStore,
            appScope = this,
            hostSessionId = "session-b",
        )

        assertTrue(reply.startsWith("Error:"))
        assertTrue(close.startsWith("Error:"))
        coVerify(exactly = 0) { executor.delegateAgent(any()) }
        coVerify(exactly = 0) { store.close(threadId) }
    }

    @Test
    fun `reply cannot switch its thread to another assistant`() = runBlocking {
        val deferredStore = DeferredResultStore()
        val store = mockk<SubagentThreadStore>(relaxed = true)
        val executor = mockk<SkillExecutor>()
        val threadId = "thread-assistant-bound"
        coEvery { store.getThread(threadId) } returns SubagentThreadStore.ThreadEntry(
            threadId = threadId,
            assistantId = "assistant-a",
            parentSessionId = "session-a",
            createdAt = 1L,
        )

        val response = SubagentTool.execute(
            args = mapOf(
                "action" to "reply",
                "thread_id" to threadId,
                "agent_id" to "assistant-b",
                "task" to "switch target",
            ),
            skillExecutor = executor,
            subagentThreadStore = store,
            deferredResultStore = deferredStore,
            appScope = this,
            hostSessionId = "session-a",
        )

        assertTrue(response.contains("belongs to another assistant"))
        coVerify(exactly = 0) { executor.delegateAgent(any()) }
    }

    private suspend fun submitReply(
        threadId: String,
        task: String,
        executor: SkillExecutor,
        store: SubagentThreadStore,
        deferredStore: DeferredResultStore,
        appScope: CoroutineScope,
    ): String = SubagentTool.execute(
        args = mapOf("action" to "reply", "thread_id" to threadId, "task" to task),
        skillExecutor = executor,
        subagentThreadStore = store,
        deferredResultStore = deferredStore,
        appScope = appScope,
        hostSessionId = "session-a",
    )

    private suspend fun waitForCompleted(taskId: String) {
        withTimeout(5_000) {
            while (SubagentTool.getTask(taskId)?.status != "completed") {
                delay(10)
            }
        }
    }

    private fun taskIdFrom(response: String): String {
        val match = Regex("taskId=([^,]+)").find(response)
        return match?.groupValues?.get(1) ?: error("No taskId in response: $response")
    }
}
