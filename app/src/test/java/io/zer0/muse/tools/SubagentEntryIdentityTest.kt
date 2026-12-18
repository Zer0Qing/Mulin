package io.zer0.muse.tools

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import io.zer0.memory.experience.ExperienceRepository
import io.zer0.memory.runtime.MemoryUseCases
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.subagent.SubagentThreadStore
import io.zer0.muse.notification.MuseNotificationManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class SubagentEntryIdentityTest {

    @Test
    fun `registered subagent_run forwards the current session and assistant`() = runBlocking {
        val context: Context = ApplicationProvider.getApplicationContext()
        val runner = mockk<SubagentRunner>()
        val captured = slot<SubagentRunner.Params>()
        coEvery { runner.run(capture(captured)) } returns SubagentRunner.Result(
            success = true,
            summary = "done",
        )
        val registry = buildRegistry(context, runner)

        val result = registry.execute(
            "subagent_run",
            mapOf("task" to "continue"),
            ToolExecutionContext(
                scope = "assistant-a",
                spaceId = "space-a",
                assistantId = "assistant-a",
                sessionId = "session-a",
            ),
        )

        assertTrue(result.content.contains("<subagent_result"))
        assertEquals("session-a", captured.captured.parentSessionId)
        assertEquals("assistant-a", captured.captured.assistantId)
    }

    @Test
    fun `registered close without session identity is rejected before touching a thread`() = runBlocking {
        val context: Context = ApplicationProvider.getApplicationContext()
        val store = mockk<SubagentThreadStore>(relaxed = true)
        val registry = buildRegistry(context, mockk(relaxed = true), store)

        val result = registry.execute(
            "subagent_close",
            mapOf("thread_id" to "thread-a"),
            ToolExecutionContext(scope = "main", spaceId = "space-a"),
        )

        assertTrue(result.content.contains("session identity is required"))
        coVerify(exactly = 0) { store.getThread(any()) }
        coVerify(exactly = 0) { store.close(any()) }
    }

    @Test
    fun `registered subagent_run cannot resume a thread without session identity`() = runBlocking {
        val context: Context = ApplicationProvider.getApplicationContext()
        val store = mockk<SubagentThreadStore>()
        val registry = buildRegistry(context, buildRunner(store), store)

        val result = registry.execute(
            "subagent_run",
            mapOf("task" to "resume", "thread_id" to "thread-old"),
            ToolExecutionContext(
                scope = "main",
                spaceId = "space-a",
                assistantId = "assistant-a",
            ),
        )

        assertTrue(result.content.contains("缺少父会话或助手身份"))
        coVerify(exactly = 0) { store.getOrCreate(any(), any(), any(), any(), any()) }
        coVerify(exactly = 0) { store.sessionPathOf(any()) }
    }

    @Test
    fun `registered close scopes by session and keeps stop as a separate action`() = runBlocking {
        val context: Context = ApplicationProvider.getApplicationContext()
        val store = mockk<SubagentThreadStore>(relaxed = true)
        coEvery { store.getThread("thread-a") } returns SubagentThreadStore.ThreadEntry(
            threadId = "thread-a",
            assistantId = "assistant-a",
            parentSessionId = "session-a",
            createdAt = 1L,
        )
        coEvery { store.close("thread-a") } returns true
        val deferred = mockk<DeferredResultStore>(relaxed = true)
        val registry = buildRegistry(context, mockk(relaxed = true), store, deferred)

        val crossSession = registry.execute(
            "subagent_close",
            mapOf("thread_id" to "thread-a"),
            ToolExecutionContext(
                scope = "assistant-a",
                spaceId = "space-a",
                assistantId = "assistant-a",
                sessionId = "session-b",
            ),
        )
        assertTrue(crossSession.content.contains("not found"))
        coVerify(exactly = 0) { store.close("thread-a") }

        val sameSession = registry.execute(
            "subagent_close",
            mapOf("thread_id" to "thread-a"),
            ToolExecutionContext(
                scope = "assistant-a",
                spaceId = "space-a",
                assistantId = "assistant-a",
                sessionId = "session-a",
            ),
        )
        assertTrue(sameSession.content.contains("closed for new replies"))
        assertTrue(sameSession.content.contains("Running work is not stopped"))
        coVerify(exactly = 1) { store.close("thread-a") }
        verify(exactly = 0) { deferred.abort(any()) }
    }

    @Test
    fun `continuation forwards complete host identity to the thread store`() = runBlocking {
        val store = mockk<SubagentThreadStore>()
        val parentSessionId = slot<String>()
        val assistantId = slot<String>()
        coEvery {
            store.getOrCreate(any(), capture(parentSessionId), capture(assistantId), any(), any())
        } throws IllegalStateException("stop after identity capture")
        val runner = buildRunner(store)

        val result = runner.run(
            SubagentRunner.Params(
                task = "continue",
                threadId = "thread-a",
                toolExecutionContext = ToolExecutionContext(
                    scope = "assistant-a",
                    spaceId = "space-a",
                    assistantId = "assistant-a",
                    sessionId = "session-a",
                ),
            ),
        )

        assertFalse(result.success)
        assertEquals("session-a", parentSessionId.captured)
        assertEquals("assistant-a", assistantId.captured)
    }

    @Test
    fun `task-linked continuation forwards complete host identity`() = runBlocking {
        val store = mockk<SubagentThreadStore>()
        val parentSessionId = slot<String>()
        val assistantId = slot<String>()
        coEvery {
            store.getOrCreateForDelegation(
                any(), capture(parentSessionId), capture(assistantId),
                any(), any(), any(), any(), any(), any(), any(),
            )
        } throws IllegalStateException("stop after identity capture")
        val runner = buildRunner(store)

        val result = runner.run(
            SubagentRunner.Params(
                task = "continue",
                threadId = "thread-a",
                parentTaskId = "task-a",
                parentRunId = "run-a",
                toolExecutionContext = ToolExecutionContext(
                    scope = "assistant-a",
                    spaceId = "space-a",
                    assistantId = "assistant-a",
                    sessionId = "session-a",
                ),
            ),
        )

        assertFalse(result.success)
        assertEquals("session-a", parentSessionId.captured)
        assertEquals("assistant-a", assistantId.captured)
    }

    @Test
    fun `legacy caller can still start a new thread without an identity`() = runBlocking {
        val store = mockk<SubagentThreadStore>()
        val parentSessionId = slot<String>()
        val assistantId = slot<String>()
        coEvery {
            store.getOrCreate(any(), capture(parentSessionId), capture(assistantId), any(), any())
        } throws IllegalStateException("stop after identity capture")
        val runner = buildRunner(store)

        runner.run(SubagentRunner.Params(task = "legacy new task"))

        assertEquals("subagent_run", parentSessionId.captured)
        assertEquals("passive_subagent", assistantId.captured)
    }

    @Test
    fun `missing identity cannot resume an old thread`() = runBlocking {
        val store = mockk<SubagentThreadStore>()
        val runner = buildRunner(store)

        val result = runner.run(
            SubagentRunner.Params(task = "resume", threadId = "thread-old"),
        )
        val placeholderResult = runner.run(
            SubagentRunner.Params(
                task = "resume",
                threadId = "thread-old",
                parentSessionId = "subagent_run",
                assistantId = "passive_subagent",
            ),
        )

        assertFalse(result.success)
        assertFalse(placeholderResult.success)
        assertTrue(result.error.orEmpty().contains("缺少父会话或助手身份"))
        assertTrue(placeholderResult.error.orEmpty().contains("缺少父会话或助手身份"))
        coVerify(exactly = 0) { store.getOrCreate(any(), any(), any(), any(), any()) }
        coVerify(exactly = 0) {
            store.getOrCreateForDelegation(any(), any(), any(), any(), any(), any(), any(), any(), any(), any())
        }
        coVerify(exactly = 0) { store.sessionPathOf(any()) }
    }

    @Test
    fun `conflicting explicit and host identity blocks continuation`() = runBlocking {
        val store = mockk<SubagentThreadStore>()
        val runner = buildRunner(store)

        val result = runner.run(
            SubagentRunner.Params(
                task = "resume",
                threadId = "thread-old",
                parentSessionId = "session-forged",
                toolExecutionContext = ToolExecutionContext(
                    scope = "assistant-a",
                    spaceId = "space-a",
                    assistantId = "assistant-a",
                    sessionId = "session-host",
                ),
            ),
        )

        assertFalse(result.success)
        assertTrue(result.error.orEmpty().contains("不一致"))
        coVerify(exactly = 0) { store.getOrCreate(any(), any(), any(), any(), any()) }
    }

    @Test
    fun `closed thread rejection is returned instead of starting the model`() = runBlocking {
        val store = mockk<SubagentThreadStore>()
        coEvery { store.getOrCreate(any(), any(), any(), any(), any()) } throws IllegalStateException(
            "Thread thread-a is closed.",
        )
        val runner = buildRunner(store)

        val result = runner.run(
            SubagentRunner.Params(
                task = "resume",
                threadId = "thread-a",
                toolExecutionContext = ToolExecutionContext(
                    scope = "assistant-a",
                    spaceId = "space-a",
                    assistantId = "assistant-a",
                    sessionId = "session-a",
                ),
            ),
        )

        assertFalse(result.success)
        assertTrue(result.error.orEmpty().contains("closed"))
    }

    @Test
    fun `same assistant in another conversation is forwarded with its own session identity`() = runBlocking {
        val store = mockk<SubagentThreadStore>()
        val parentSessionIds = mutableListOf<String>()
        coEvery {
            store.getOrCreate(any(), any(), any(), any(), any())
        } coAnswers {
            parentSessionIds += secondArg<String>()
            throw IllegalStateException("stop after identity capture")
        }
        val runner = buildRunner(store)

        listOf("session-a", "session-b").forEach { sessionId ->
            runner.run(
                SubagentRunner.Params(
                    task = "resume",
                    threadId = "thread-$sessionId",
                    toolExecutionContext = ToolExecutionContext(
                        scope = "assistant-a",
                        spaceId = "space-a",
                        assistantId = "assistant-a",
                        sessionId = sessionId,
                    ),
                ),
            )
        }

        assertEquals(listOf("session-a", "session-b"), parentSessionIds)
    }

    private fun buildRunner(store: SubagentThreadStore): SubagentRunner = SubagentRunner(
        chatService = mockk(relaxed = true),
        toolRegistry = mockk(relaxed = true),
        threadStore = store,
        concurrencyLimiter = mockk(relaxed = true),
        toolConfigStore = mockk(relaxed = true),
        toolApprovalRouter = ToolApprovalRouter(),
    )

    private fun buildRegistry(
        context: Context,
        runner: SubagentRunner,
        store: SubagentThreadStore = mockk(relaxed = true),
        deferred: DeferredResultStore = mockk(relaxed = true),
    ): ToolRegistry {
        val registry = ToolRegistry(context)
        val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            AgentToolsRegistrar(
                toolRegistry = registry,
                experienceRepository = mockk<ExperienceRepository>(relaxed = true),
                memoryUseCases = mockk<MemoryUseCases>(relaxed = true),
                settings = mockk<SettingsRepository>(relaxed = true),
                notificationManager = mockk<MuseNotificationManager>(relaxed = true),
                context = context,
                skillExecutor = mockk<SkillExecutor>(relaxed = true),
                subagentThreadStore = store,
                deferredResultStore = deferred,
                appScope = appScope,
                subagentRunner = runner,
                assistantRepository = mockk<AssistantRepository>(relaxed = true),
            )
        } finally {
            appScope.cancel()
        }
        return registry
    }
}
