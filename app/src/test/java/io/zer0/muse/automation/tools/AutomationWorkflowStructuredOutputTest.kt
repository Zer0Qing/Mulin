package io.zer0.muse.automation.tools

import android.content.Context
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.zer0.common.AppJson
import io.zer0.muse.automation.core.AutomationManager
import io.zer0.muse.tools.DEVICE_WORKFLOW_TOOL
import io.zer0.muse.tools.ToolExecutionContext
import io.zer0.muse.tools.ToolOutcome
import io.zer0.muse.tools.ToolRegistry
import io.zer0.muse.tools.WorkflowJournal
import io.zer0.muse.tools.script.SkillEngineResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class AutomationWorkflowStructuredOutputTest {
    @Test
    fun registeredWorkflowBindsVerifiedReturnValueAndWritesOnce() = fixture {
        response = { SkillEngineResult.Success(VALID, listOf(PRIVATE)) }
        val returned = start(withBinding = true)
        assertFalse(returned.content, returned.isError)
        assertTrue(returned.content.contains(VALID))
        assertFalse(returned.content.contains(PRIVATE))
        coVerify(exactly = 1) { manager.inputText(VALID) }
        assertFalse(resume().isError)
        assertEquals(1, calls)
        assertEquals(2, completions)
        coVerify(exactly = 1) { manager.inputText(any()) }
    }

    @Test
    fun malformedAndNonObjectResponsesStopBeforeAnyDownstreamWrite() = fixture {
        for (output in listOf("", "{\"leak\":\"$PRIVATE\"", "[]", "null", "{\"status\":unquoted}")) {
            response = { SkillEngineResult.Success(output, listOf(PRIVATE)) }
            assertRejected(start())
        }
        assertEquals(5, calls)
    }

    @Test
    fun missingRequiredFieldAndExplicitNullHaveDifferentDiagnostics() = fixture {
        response = { SkillEngineResult.Success("""{"items":[]}""", emptyList()) }
        val missing = start()
        assertRejected(missing)
        assertTrue(missing.content.contains("缺少必填字段"))
        response = { SkillEngineResult.Success("""{"status":null,"items":[]}""", emptyList()) }
        val explicitNull = start()
        assertRejected(explicitNull)
        assertTrue(explicitNull.content.contains("值为 null"))
        assertEquals(2, calls)
    }

    @Test
    fun rejectsWrongTypeNestedFieldsAndExtraKeys() = fixture {
        for (output in listOf(
            """{"status":true,"items":[]}""",
            """{"status":"other","items":[]}""",
            """{"status":"ready","items":[{"count":"2"}]}""",
            """{"status":"ready","items":[{}]}""",
            """{"status":"ready","items":[null]}""",
            """{"status":"ready","items":[{"count":2,"$PRIVATE":"$PRIVATE"}]}""",
            """{"status":"ready","items":[],"$PRIVATE":"$PRIVATE"}""",
        )) {
            response = { SkillEngineResult.Success(output, listOf(PRIVATE)) }
            assertRejected(start())
        }
        assertEquals(7, calls)
    }

    @Test
    fun rejectedResultCanBeReplacedWithValidJsonWithoutReplayingScript() = fixture {
        response = { SkillEngineResult.Success(PRIVATE, listOf(PRIVATE)) }
        assertRejected(start(withBinding = true))
        val reopened = DeviceWorkflowRecovery(journal)
        val pause = reopened.observePending().first().single()
        assertFalse(pause.outcomeUnknown)
        assertFalse(reopened.settle(pause, DeviceWorkflowResolution.RETRY))
        assertFalse(reopened.settle(pause, DeviceWorkflowResolution.SKIP))
        assertFalse(reopened.settle(pause, DeviceWorkflowResolution.SUPPLY_TEXT, """{"status":null}"""))
        assertRejected(resume())
        assertTrue(reopened.settle(pause, DeviceWorkflowResolution.SUPPLY_TEXT, VALID))
        assertFalse(journal.pathOf(checkNotNull(runId)).readText().contains(VALID))
        assertFalse(resume().isError)
        assertEquals(1, calls)
        assertEquals(1, completions)
        coVerify(exactly = 1) { manager.inputText(VALID) }
    }

    @Test
    fun explicitRetryFlagDoesNotReplayRejectedResultOnDirectWorkflowEntry() = fixture {
        response = { SkillEngineResult.Success("null", emptyList()) }
        val steps = AutomationWorkflowParser.parse(plan(withBinding = false)).getOrThrow()
        val direct = AutomationWorkflow(manager, journal, nodeScriptExecutor = { _, _ -> calls++; response() })
        assertRejected(direct.run(steps, "direct"))
        assertRejected(direct.run(steps, "direct", retryUnknown = true))
        assertEquals(1, calls)
    }

    @Test
    fun scriptExceptionsAndEngineErrorsKeepUnknownEffectAndSafeDiagnostics() = fixture {
        response = { error(PRIVATE) }
        val thrown = start()
        assertRejected(thrown)
        assertTrue(thrown.resultUnconfirmed)
        assertTrue(resume().isError)
        response = { SkillEngineResult.Error(PRIVATE, listOf(PRIVATE)) }
        val engineError = start()
        assertRejected(engineError)
        assertTrue(engineError.resultUnconfirmed)
        assertEquals(2, calls)
    }

    @Test
    fun cancellationAndRevocationKeepLaterWritesBlocked() = fixture {
        response = { throw CancellationException("synthetic cancellation") }
        val cancellation = runCatching { start() }.exceptionOrNull()
        assertTrue(cancellation is CancellationException)
        assertTrue(resume().isError)
        response = { allowed = false; SkillEngineResult.Success(VALID, emptyList()) }
        assertTrue(start().isError)
        assertEquals(2, calls)
        assertEquals(0, completions)
        coVerify(exactly = 0) { manager.inputText(any()) }
    }

    @Test
    fun legacyConfigurationsStillForwardScalarResultsAndResume() = fixture {
        response = { SkillEngineResult.Success("\"old text\"", emptyList()) }
        assertFalse(start(withBinding = true, schema = null).isError)
        assertFalse(resume().isError)
        assertEquals(1, calls)
        coVerify(exactly = 1) { manager.inputText("old text") }
    }

    @Test
    fun legacyCheckpointWithOriginalStepKeyStillResumes() = fixture {
        val oldStepJson = """{"action":"input_text","text":"old checkpoint","exact":false,"maxSwipes":0,"durationMs":400}"""
        val key = journal.computeKey(oldStepJson, "automation_workflow:0")
        val oldResult = """{"index":0,"action":"input_text","success":true,"message":"previously executed"}"""
        journal.recordRequired("legacy-bytes", 0, key, oldResult, "done", WorkflowJournal.NODE_KIND_TOOL_ONLY)
        val step = AutomationWorkflowStep(action = "input_text", text = "old checkpoint")
        val outcome = AutomationWorkflow(manager, journal).run(listOf(step), "legacy-bytes")
        assertFalse(outcome.content, outcome.isError)
        coVerify(exactly = 0) { manager.inputText(any()) }
    }

    @Test
    fun doneCheckpointWithoutVerifiedStructuredResultCannotReleaseDownstream() = fixture {
        val steps = AutomationWorkflowParser.parse(plan(withBinding = false)).getOrThrow()
        val key = journal.computeKey(
            AppJson.encodeToString(AutomationWorkflowStep.serializer(), steps.first()),
            "automation_workflow:0",
        )
        val oldResult = """{"index":0,"action":"node_script","success":true,"message":"previously executed"}"""
        journal.recordRequired("unverified-cache", 0, key, oldResult, "done", WorkflowJournal.NODE_KIND_SENSITIVE_TOOL)
        val direct = AutomationWorkflow(manager, journal, nodeScriptExecutor = { _, _ -> calls++; response() })
        assertRejected(direct.run(steps, "unverified-cache", retryUnknown = true))
        assertEquals(0, calls)
    }

    @Test
    fun rejectsInvalidDeclarationsBeforeScriptOrWrites() = fixture {
        for (schema in listOf("null", "[]", """{"type":"array"}""", """{"type":"object","minProperties":1}""",
            """{"type":"object","required":["missing"]}""", """{"type":"object","additionalProperties":"false"}""")) {
            assertRejected(start(schema = schema))
        }
        assertEquals(0, calls)
    }

    private fun fixture(test: suspend Fixture.() -> Unit) = runBlocking {
        val directory = Files.createTempDirectory("workflow-structured").toFile()
        try {
            Fixture(directory).test()
        } finally {
            directory.deleteRecursively()
        }
    }

    private class Fixture(directory: File) {
        val manager = mockk<AutomationManager>()
        val journal = WorkflowJournal(directory, AutomationWorkflowResumeTest.TestWorkflowResultCipher())
        var calls = 0
        var completions = 0
        var runId: String? = null
        var allowed = true
        var response: () -> SkillEngineResult = { error("unexpected executor call") }
        private val context = ToolExecutionContext(
            scope = "synthetic",
            spaceId = "synthetic-space",
            sessionId = "synthetic-session",
            onDeviceWorkflowStarted = { runId = it },
            onDeviceWorkflowCompleted = { completions++ },
            mayExecute = { allowed },
        )
        private val androidContext = mockk<Context>()
        private val registry = ToolRegistry(androidContext)

        init {
            every { androidContext.applicationContext } returns androidContext
            every { androidContext.filesDir } returns directory
            coEvery { manager.inputText(any()) } returns true
            AutomationTools(manager, journal, nodeScriptExecutor = { _, _, _ -> calls++; response() }).register(registry)
        }

        suspend fun start(withBinding: Boolean = false, schema: String? = SCHEMA) =
            registry.execute(DEVICE_WORKFLOW_TOOL, mapOf("steps" to plan(withBinding, schema)), context)

        suspend fun resume() =
            registry.execute(DEVICE_WORKFLOW_TOOL, mapOf("run_id" to checkNotNull(runId)), context)

        fun assertRejected(outcome: ToolOutcome) {
            assertTrue(outcome.content, outcome.isError)
            assertFalse(outcome.content.contains(PRIVATE))
            assertFalse(outcome.details.toString().contains(PRIVATE))
            assertEquals(0, completions)
            coVerify(exactly = 0) { manager.inputText(any()) }
        }
    }

    companion object {
        private const val PRIVATE = "synthetic-private-sentinel"
        private const val VALID = """{"status":"ready","items":[{"count":2}]}"""
        private const val SCHEMA = """
            {"type":"object","additionalProperties":false,"required":["status","items"],"properties":{
              "status":{"type":"string","enum":["ready"]},
              "items":{"type":"array","items":{"type":"object","additionalProperties":false,
                "properties":{"count":{"type":"number"}},"required":["count"]}}
            }}
        """
        private fun plan(withBinding: Boolean, schema: String? = SCHEMA): String {
            val declaration = schema?.let { ""","outputSchema":$it""" }.orEmpty()
            val input = if (withBinding) """"textFrom":1""" else """"text":"downstream write""""
            return """[{"action":"node_script","code":"synthetic return"$declaration},{"action":"input_text",$input}]"""
        }
    }
}
