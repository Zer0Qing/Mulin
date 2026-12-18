package io.zer0.muse.tools

import android.content.Context
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.zer0.ai.ChatService
import io.zer0.ai.core.ChatCompletion
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.ToolCall
import io.zer0.ai.core.UIMessage
import io.zer0.ai.core.UtilityPurpose
import io.zer0.muse.automation.core.AutomationManager
import io.zer0.muse.automation.tools.AutomationTools
import io.zer0.muse.automation.tools.AutomationWorkflowResumeTest
import io.zer0.muse.data.subagent.SubagentThreadStore
import io.zer0.muse.tools.script.SkillEngineResult
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class WorkflowAuthorizedDeliveryTest {
    @Test
    fun registeredWorkflowKeepsFullDeliveryAndUsesOnlyStatusForProgressAndRecovery() = runBlocking {
        exercise(structured = true)
    }

    @Test
    fun oldWorkflowKeepsItsExistingProgressAndTranscript() = runBlocking {
        exercise(structured = false)
    }

    private suspend fun exercise(structured: Boolean) {
        val directory = Files.createTempDirectory("workflow-delivery").toFile()
        try {
            val journal = WorkflowJournal(directory, AutomationWorkflowResumeTest.TestWorkflowResultCipher())
            val context = mockk<Context>()
            every { context.applicationContext } returns context
            every { context.filesDir } returns directory
            val registry = ToolRegistry(context)
            val payload = if (structured) """{"data":"$FIRST${"x".repeat(350)}$LAST"}""" else "\"$FIRST\""
            var calls = 0
            AutomationTools(mockk<AutomationManager>(), journal, nodeScriptExecutor = { _, _, _ ->
                calls++
                SkillEngineResult.Success(payload, emptyList())
            }).register(registry)
            val callback = mutableListOf<String>()
            val stored = mutableListOf<UIMessage>()
            val threads = mockk<SubagentThreadStore>(relaxed = true)
            coEvery { threads.getOrCreate(any(), any(), any(), any(), any()) } returns ("synthetic-thread" to true)
            coEvery { threads.runSerialized<Any>(any(), any()) } coAnswers { secondArg<suspend () -> Any>()() }
            every { threads.sessionPathOf(any()) } returns directory.resolve("synthetic-thread").path
            coEvery { threads.appendMessages(any(), any(), any()) } coAnswers {
                stored.addAll(secondArg<List<UIMessage>>())
                io.zer0.common.Result.Success(Unit)
            }
            val limiter = mockk<AgentConcurrencyLimiter>()
            coEvery { limiter.run<Any>(any()) } coAnswers { firstArg<suspend () -> Any>()() }
            coEvery { limiter.accountTokens(any()) } returns Unit
            val policies = mockk<ToolConfigStore>()
            coEvery { policies.getConfiguredPolicy(any()) } returns null
            val schema = if (structured) ""","outputSchema":{"type":"object","properties":{"data":{"type":"string"}}}""" else ""
            val args = """{"steps":[{"action":"node_script","code":"synthetic"$schema}]}"""
            val model = mockk<ChatService>()
            var request = 0
            coEvery {
                model.completeText(any(), any(), any(), any(), any(), any(), any(), any(), utilityPurpose = UtilityPurpose.AGENT_BACKGROUND)
            } coAnswers {
                if (request++ == 0) {
                    ChatCompletion("", toolCalls = listOf(ToolCall("workflow-call", DEVICE_WORKFLOW_TOOL, args)))
                } else {
                    val returned = firstArg<List<UIMessage>>().single { it.role == MessageRole.TOOL }.content
                    assertTrue("The authorized model must receive the beginning of the result", returned.contains(FIRST))
                    if (structured) assertTrue("The authorized model must receive the entire result", returned.contains(payload))
                    ChatCompletion("Synthetic final answer")
                }
            }
            var checkpoints = 0
            val runner = SubagentRunner(model, registry, threads, limiter, policies, ToolApprovalRouter())
            val result = runner.run(SubagentRunner.Params(
                task = "Run automation workflow",
                access = "full",
                unrestrictedAgentMode = true,
                persistSession = true,
                onToolStarted = { _, _ -> "synthetic-step" },
                onToolOutput = { _, _, summary, _ -> callback += summary },
                onApprovalRequired = { _, _, _, _, _ -> SubagentRunner.ApprovalRequestResult.Approved("synthetic-approval") },
                toolExecutionContext = ToolExecutionContext(
                    scope = "main", spaceId = "synthetic-space", sessionId = "synthetic-session",
                    onDeviceWorkflowStarted = {},
                    onDeviceWorkflowCompleted = { checkpoints++ },
                ),
            ))
            assertTrue(result.error.orEmpty(), result.success)
            assertEquals("Synthetic final answer", result.summary)
            assertEquals(1, calls)
            assertEquals(1, checkpoints)
            val status = callback.single()
            val progress = result.progressEntries.single().result
            val transcript = stored.single { it.role == MessageRole.TOOL }.content
            if (structured) {
                for (copy in listOf(status, progress, transcript)) {
                    assertFalse("Status contains the start of the result", copy.contains(FIRST))
                    assertFalse("Status contains the end of the result", copy.contains(LAST))
                    assertTrue(copy.contains("工作流完成"))
                }
                assertEquals(status, progress)
                assertEquals(status, transcript)
            } else {
                assertTrue(status.contains(FIRST))
                assertTrue(progress.contains(FIRST))
                assertTrue(transcript.contains(FIRST))
            }
        } finally {
            directory.deleteRecursively()
        }
    }

    companion object {
        private const val FIRST = "synthetic-first-marker"
        private const val LAST = "synthetic-last-marker"
    }
}
