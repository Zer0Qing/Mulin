package io.zer0.muse.automation.tools

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.zer0.common.AppJson
import io.zer0.muse.automation.core.AutomationManager
import io.zer0.muse.data.SecureKeyCipher
import io.zer0.muse.tools.WorkflowJournal
import io.zer0.muse.tools.script.SkillEngineResult
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

class DeviceWorkflowProtectedResultTest {
    @Test
    fun damagedManualResultCanOnlyBeReplacedByValidResult() = fixture {
        response = "null"
        assertTrue(start("manual").isError)
        val original = pause("manual")
        assertTrue(recovery.settle(original, DeviceWorkflowResolution.SUPPLY_TEXT, VALID))
        alter("manual") { it.copy(result = it.result.dropLast(9)) }
        reopen()
        val waiting = pause("manual")
        response = VALID
        val retryAccepted = recovery.settle(waiting, DeviceWorkflowResolution.RETRY)
        val directOutcome = direct("manual")
        assertEquals("手动重试后原动作次数", 1, scriptCalls)
        coVerify(exactly = 0) { manager.inputText(any()) }
        assertFalse(retryAccepted)
        assertTrue(directOutcome.isError)
        assertFalse(waiting.outcomeUnknown)
        assertFalse(recovery.settle(waiting, DeviceWorkflowResolution.SKIP))
        assertFalse(recovery.settle(waiting, DeviceWorkflowResolution.SUPPLY_TEXT, """{"secret":false}"""))
        assertEquals(waiting, pause("manual"))
        assertTrue(recovery.settle(waiting, DeviceWorkflowResolution.SUPPLY_TEXT, VALID))
        val resumed = resume("manual")
        assertFalse(resumed.content, resumed.isError)
        assertFalse(resumed.content.contains(SECRET))
        assertFalse(resumed.details.toString().contains(SECRET))
        assertEquals(1, scriptCalls)
        coVerify(exactly = 1) { manager.inputText(VALID) }
    }

    @Test
    fun spentApprovalCannotReplaceRejectedResultAfterReopen() = fixture {
        throwBeforeReturn = true
        assertTrue(start("spent").isError)
        val unknown = pause("spent")
        assertTrue(unknown.outcomeUnknown)
        assertTrue(recovery.settle(unknown, DeviceWorkflowResolution.RETRY))
        val permit = entries("spent").last()
        throwBeforeReturn = false
        response = "null"
        reopen()
        assertTrue(resume("spent").isError)
        assertEquals(2, scriptCalls)
        val rejected = pause("spent")
        assertFalse(rejected.outcomeUnknown)
        appendRaw("spent", permit)
        appendRaw("spent", permit.copy(checkpointId = "unrecognized-approval"))
        reopen()
        response = VALID
        val automatic = resume("spent")
        assertEquals("old approval must not dispatch after rejection", 2, scriptCalls)
        assertTrue(automatic.isError)
        assertTrue(direct("spent").isError)
        assertEquals(rejected, pause("spent"))
        assertFalse(recovery.settle(rejected, DeviceWorkflowResolution.RETRY))
        assertFalse(recovery.settle(rejected, DeviceWorkflowResolution.SKIP))
        assertFalse(recovery.settle(rejected, DeviceWorkflowResolution.SUPPLY_TEXT, "{}"))
        coVerify(exactly = 0) { manager.inputText(any()) }
        assertTrue(recovery.settle(rejected, DeviceWorkflowResolution.SUPPLY_TEXT, VALID))
        assertFalse(resume("spent").isError)
        assertEquals(2, scriptCalls)
        coVerify(exactly = 1) { manager.inputText(VALID) }
    }

    @Test
    fun spentApprovalCannotAuthorizeAnotherAttemptAfterItAlsoFailsUnknown() = fixture {
        throwBeforeReturn = true
        assertTrue(start("used-once").isError)
        assertTrue(recovery.settle(pause("used-once"), DeviceWorkflowResolution.RETRY))
        val permit = entries("used-once").last()
        reopen()
        assertTrue(resume("used-once").isError)
        assertEquals(2, scriptCalls)
        appendRaw("used-once", permit)
        reopen()
        throwBeforeReturn = false
        assertTrue(resume("used-once").isError)
        assertEquals(2, scriptCalls)
        coVerify(exactly = 0) { manager.inputText(any()) }
        assertTrue(recovery.settle(pause("used-once"), DeviceWorkflowResolution.RETRY))
        assertFalse(resume("used-once").isError)
        assertEquals(3, scriptCalls)
        coVerify(exactly = 1) { manager.inputText(VALID) }
    }

    @Test
    fun mixedApprovalForIdenticalPlanDoesNotMakeAnotherRunReady() = fixture {
        throwBeforeReturn = true
        assertTrue(start("owner-run-a").isError)
        val pauseA = pause("owner-run-a")
        assertTrue(recovery.settle(pauseA, DeviceWorkflowResolution.RETRY))
        val permitA = entries("owner-run-a").last()
        assertTrue(start("owner-run-b").isError)
        val pauseB = pause("owner-run-b")
        assertEquals(entries("owner-run-a").first().key, entries("owner-run-b").first().key)
        appendRaw("owner-run-b", permitA)
        reopen()
        throwBeforeReturn = false
        assertEquals(DeviceWorkflowCheckpointState.Pending(pauseB), recovery.checkpoint("owner-run-b"))
        assertFalse(recovery.settle(pauseA.copy(runId = "owner-run-b"), DeviceWorkflowResolution.RETRY))
        assertTrue(resume("owner-run-b").isError)
        assertTrue(direct("owner-run-b").isError)
        assertEquals(2, scriptCalls)
        coVerify(exactly = 0) { manager.inputText(any()) }
        assertTrue(recovery.settle(pause("owner-run-b"), DeviceWorkflowResolution.RETRY))
        assertFalse(resume("owner-run-b").isError)
        assertEquals(3, scriptCalls)
        coVerify(exactly = 1) { manager.inputText(VALID) }
        assertEquals(DeviceWorkflowCheckpointState.Ready, recovery.checkpoint("owner-run-a"))
    }

    @Test
    fun detachedPermitCannotTurnMissingPendingRecordIntoFreshDispatch() = fixture {
        throwBeforeReturn = true
        assertTrue(start("detached").isError)
        assertTrue(recovery.settle(pause("detached"), DeviceWorkflowResolution.RETRY))
        writeRaw("detached", listOf(entries("detached").last()))
        reopen()
        throwBeforeReturn = false
        assertEquals(DeviceWorkflowCheckpointState.Unavailable, recovery.checkpoint("detached"))
        assertTrue(resume("detached").isError)
        assertTrue(direct("detached").isError)
        assertEquals(1, scriptCalls)
        coVerify(exactly = 0) { manager.inputText(any()) }
    }

    @Test
    fun reorderedAndDuplicatedPermitRemainsPendingAndCanBeReplacedByUser() = fixture {
        throwBeforeReturn = true
        assertTrue(start("reordered").isError)
        val waiting = pause("reordered")
        assertTrue(recovery.settle(waiting, DeviceWorkflowResolution.RETRY))
        val history = entries("reordered")
        val permit = history.last()
        writeRaw("reordered", listOf(permit) + history)
        reopen()
        throwBeforeReturn = false
        assertEquals(DeviceWorkflowCheckpointState.Pending(waiting), recovery.checkpoint("reordered"))
        assertTrue(resume("reordered").isError)
        assertEquals(1, scriptCalls)
        coVerify(exactly = 0) { manager.inputText(any()) }
        assertTrue(recovery.settle(waiting, DeviceWorkflowResolution.RETRY))
        assertFalse(resume("reordered").isError)
        assertEquals(2, scriptCalls)
        coVerify(exactly = 1) { manager.inputText(VALID) }
    }

    @Test
    fun truncatedPermitCiphertextAndLegacyPlaintextLeaveTheOriginalDecisionPending() = fixture {
        throwBeforeReturn = true
        assertTrue(start("truncated").isError)
        val waiting = pause("truncated")
        assertTrue(recovery.settle(waiting, DeviceWorkflowResolution.RETRY))
        val permit = entries("truncated").last()
        alter("truncated") { it.copy(result = it.result.dropLast(10)) }
        appendRaw("truncated", permit.copy(
            nodeKind = WorkflowJournal.NODE_KIND_TOOL_ONLY, result = "", checkpointId = "legacy-permit",
        ))
        reopen()
        throwBeforeReturn = false
        assertEquals(DeviceWorkflowCheckpointState.Pending(waiting), recovery.checkpoint("truncated"))
        assertTrue(resume("truncated").isError)
        assertTrue(direct("truncated").isError)
        assertEquals(1, scriptCalls)
        coVerify(exactly = 0) { manager.inputText(any()) }
        assertTrue(recovery.settle(waiting, DeviceWorkflowResolution.RETRY))
        assertFalse(resume("truncated").isError)
        assertEquals(2, scriptCalls)
        coVerify(exactly = 1) { manager.inputText(VALID) }
    }

    @Test
    fun permitCannotFollowDifferentPendingCheckpointEvenWithinSameRunAndNode() = fixture {
        throwBeforeReturn = true
        assertTrue(start("different-pending").isError)
        assertTrue(recovery.settle(pause("different-pending"), DeviceWorkflowResolution.RETRY))
        val history = entries("different-pending")
        val pending = history[history.lastIndex - 1].copy(checkpointId = "replacement-pending")
        writeRaw("different-pending", history.dropLast(2) + pending + history.last())
        reopen()
        throwBeforeReturn = false
        val waiting = pauseOrNull("different-pending")
        assertEquals("replacement-pending", waiting?.checkpointId)
        assertTrue(resume("different-pending").isError)
        assertEquals(1, scriptCalls)
        coVerify(exactly = 0) { manager.inputText(any()) }
        assertTrue(recovery.settle(checkNotNull(waiting), DeviceWorkflowResolution.RETRY))
        assertFalse(resume("different-pending").isError)
        assertEquals(2, scriptCalls)
        coVerify(exactly = 1) { manager.inputText(VALID) }
    }

    @Test
    fun permitCannotBeRelabeledToAuthorizeAnotherNodeOfSameRun() = fixture {
        val multi = listOf(steps.first(), steps.first(), steps.last().copy(textFrom = 2))
        throwBeforeReturn = true
        assertTrue(start("different-node", multi).isError)
        assertTrue(recovery.settle(pause("different-node"), DeviceWorkflowResolution.RETRY))
        val permit = entries("different-node").last()
        throwBeforeReturn = false
        failOnCall = 3
        assertTrue(resume("different-node").isError)
        val waiting = pause("different-node")
        val pending = entries("different-node").last()
        assertEquals(1, pending.nodeSeq)
        appendRaw("different-node", permit.copy(
            nodeSeq = pending.nodeSeq, key = pending.key, checkpointId = "relabeled-permit",
        ))
        reopen()
        assertEquals(DeviceWorkflowCheckpointState.Pending(waiting), recovery.checkpoint("different-node"))
        assertTrue(resume("different-node").isError)
        assertEquals(3, scriptCalls)
        coVerify(exactly = 0) { manager.inputText(any()) }
        assertTrue(recovery.settle(waiting, DeviceWorkflowResolution.RETRY))
        assertFalse(resume("different-node").isError)
        assertEquals(4, scriptCalls)
        coVerify(exactly = 1) { manager.inputText(VALID) }
    }

    @Test
    fun partialJsonPermitLineFailsClosedAfterReopen() = fixture {
        throwBeforeReturn = true
        assertTrue(start("partial-line").isError)
        assertTrue(recovery.settle(pause("partial-line"), DeviceWorkflowResolution.RETRY))
        val log = journal.pathOf("partial-line")
        log.writeText(log.readText().dropLast(8))
        reopen()
        throwBeforeReturn = false
        assertEquals(DeviceWorkflowCheckpointState.Unavailable, recovery.checkpoint("partial-line"))
        assertTrue(resume("partial-line").isError)
        assertTrue(direct("partial-line").isError)
        assertEquals(1, scriptCalls)
        coVerify(exactly = 0) { manager.inputText(any()) }
    }

    @Test
    fun validPermitSurvivesRestartAndRequiresOriginalOwnerAndCurrentExecutionAuthorization() = fixture {
        throwBeforeReturn = true
        assertTrue(start("authorized").isError)
        val waiting = pause("authorized")
        assertTrue(recovery.settle(waiting, DeviceWorkflowResolution.RETRY))
        val permit = entries("authorized").last()
        appendRaw("authorized", permit)
        reopen()
        throwBeforeReturn = false
        assertEquals(DeviceWorkflowCheckpointState.Ready, recovery.checkpoint("authorized"))
        assertFalse(recovery.settle(waiting, DeviceWorkflowResolution.RETRY))
        assertTrue(workflow.runManaged(null, "authorized", "different-owner", true, recovery) {}.isError)
        assertTrue(direct("authorized").isError)
        allowed = false
        assertTrue(resume("authorized").isError)
        assertEquals(1, scriptCalls)
        coVerify(exactly = 0) { manager.inputText(any()) }
        allowed = true
        assertFalse(resume("authorized").isError)
        appendRaw("authorized", permit)
        reopen()
        assertFalse(resume("authorized").isError)
        assertEquals(2, scriptCalls)
        coVerify(exactly = 1) { manager.inputText(VALID) }
    }

    @Test
    fun wrongKeyWithReadablePlanCannotAuthorizeRetryOrWrite() = fixture {
        stopAfterScript = true
        assertTrue(start("wrong-key").isError)
        reopen(ResultCipher(resultSeed = 71))
        val waiting = pause("wrong-key")
        assertFalse(waiting.outcomeUnknown)
        assertFalse(recovery.settle(waiting, DeviceWorkflowResolution.RETRY))
        assertFalse(recovery.settle(waiting, DeviceWorkflowResolution.SKIP))
        assertTrue(resume("wrong-key").isError)
        assertTrue(direct("wrong-key").isError)
        assertEquals(1, scriptCalls)
        coVerify(exactly = 0) { manager.inputText(any()) }
        assertTrue(recovery.settle(waiting, DeviceWorkflowResolution.SUPPLY_TEXT, VALID))
        assertFalse(resume("wrong-key").isError)
        coVerify(exactly = 1) { manager.inputText(VALID) }
        assertEquals(1, scriptCalls)
    }

    @Test
    fun plaintextEnvelopeFromPassThroughCipherCannotAuthorizeWrite() = fixture {
        stopAfterScript = true
        assertTrue(start("plaintext").isError)
        val stored = entries("plaintext").last()
        val plain = checkNotNull(cipher.decryptOrNull(stored.result))
        alter("plaintext") { it.copy(result = plain) }
        reopen()
        assertTrue(resume("plaintext").isError)
        assertTrue(direct("plaintext").isError)
        assertFalse(recovery.settle(pause("plaintext"), DeviceWorkflowResolution.RETRY))
        assertEquals(1, scriptCalls)
        coVerify(exactly = 0) { manager.inputText(any()) }
    }

    @Test
    fun oldSensitivePlaintextCannotSatisfyStructuredDeclaration() = fixture {
        stopAfterScript = true
        assertTrue(start("old-kind").isError)
        val forged = AppJson.encodeToString(
            AutomationWorkflowStepResult.serializer(),
            AutomationWorkflowStepResult(0, "node_script", true, "old plaintext", structuredOutput = AppJson.parseToJsonElement(VALID) as JsonObject),
        )
        alter("old-kind") { it.copy(result = forged, nodeKind = WorkflowJournal.NODE_KIND_SENSITIVE_TOOL) }
        reopen()
        assertTrue(resume("old-kind").isError)
        assertTrue(direct("old-kind").isError)
        assertFalse(recovery.settle(pause("old-kind"), DeviceWorkflowResolution.SKIP))
        assertEquals(1, scriptCalls)
        coVerify(exactly = 0) { manager.inputText(any()) }
    }

    @Test
    fun authenticCiphertextFromDifferentRunCannotSatisfyCheckpoint() = fixture {
        stopAfterScript = true
        assertTrue(start("swap-a").isError)
        allowed = true
        assertTrue(start("swap-b").isError)
        val another = entries("swap-b").last()
        alter("swap-a") { it.copy(result = another.result, checkpointId = another.checkpointId) }
        reopen()
        assertTrue(resume("swap-a").isError)
        assertTrue(direct("swap-a").isError)
        assertFalse(recovery.settle(pause("swap-a"), DeviceWorkflowResolution.RETRY))
        assertEquals(2, scriptCalls)
        coVerify(exactly = 0) { manager.inputText(any()) }
    }

    @Test
    fun sameRunCiphertextFromSupersededCheckpointCannotSatisfyNewRecord() = fixture {
        stopAfterScript = true
        assertTrue(start("old-record").isError)
        val previous = entries("old-record").last()
        alter("old-record", append = true) { it.copy(result = previous.result, checkpointId = "new-checkpoint") }
        reopen()
        assertTrue(resume("old-record").isError)
        assertTrue(direct("old-record").isError)
        assertFalse(recovery.settle(pause("old-record"), DeviceWorkflowResolution.RETRY))
        assertEquals(1, scriptCalls)
        coVerify(exactly = 0) { manager.inputText(any()) }
    }

    @Test
    fun recoveredEarlierResultDoesNotReplayCompletedDownstreamWrites() = fixture {
        val delivered = start("suffix")
        assertFalse(delivered.content, delivered.isError)
        assertTrue(delivered.content.contains(SECRET))
        assertFalse(delivered.details.toString().contains(SECRET))
        assertFalse(journal.pathOf("suffix").readText().contains(SECRET))
        alter("suffix", sequence = 0) { it.copy(result = "invalid-ciphertext") }
        reopen()
        val blocked = resume("suffix")
        assertTrue(blocked.isError)
        assertFalse(blocked.content.contains(SECRET))
        assertTrue(recovery.settle(pause("suffix"), DeviceWorkflowResolution.SUPPLY_TEXT, VALID))
        val resumed = resume("suffix")
        assertFalse(resumed.content, resumed.isError)
        assertFalse(resumed.content.contains(SECRET))
        assertEquals(1, scriptCalls)
        coVerify(exactly = 1) { manager.inputText(VALID) }
    }

    @Test
    fun failedDownstreamReceivesValueButFailureReceiptDoesNotExposeIt() = fixture {
        coEvery { manager.inputText(any()) } throws IllegalStateException(SECRET)
        val failed = start("failed-consumer")
        assertTrue(failed.isError)
        assertFalse(failed.content.contains(SECRET))
        assertFalse(failed.details.toString().contains(SECRET))
        assertFalse(journal.pathOf("failed-consumer").readText().contains(SECRET))
        assertEquals(1, scriptCalls)
        coVerify(exactly = 1) { manager.inputText(VALID) }
    }

    @Test
    fun damagedLegacyManualResultAlsoRequiresSupplyInsteadOfRetry() = fixture {
        val legacySteps = listOf(AutomationWorkflowStep(action = "input_text", text = "original"))
        coEvery { manager.inputText("original") } returns false
        assertTrue(start("legacy", legacySteps).isError)
        assertTrue(recovery.settle(pause("legacy"), DeviceWorkflowResolution.SUPPLY_TEXT, "legacy-value"))
        alter("legacy") { it.copy(result = it.result.dropLast(9)) }
        reopen()
        val waiting = pause("legacy")
        assertFalse(recovery.settle(waiting, DeviceWorkflowResolution.RETRY))
        assertFalse(recovery.settle(waiting, DeviceWorkflowResolution.SKIP))
        assertTrue(workflow.run(legacySteps, "legacy", retryUnknown = true).isError)
        assertTrue(recovery.settle(waiting, DeviceWorkflowResolution.SUPPLY_TEXT, "repaired"))
        assertFalse(resume("legacy").isError)
        coVerify(exactly = 1) { manager.inputText("original") }
    }

    @Test
    fun oldUnstructuredPlaintextRemainsUsable() = fixture {
        val step = AutomationWorkflowStep(action = "node_script", code = "synthetic")
        val key = journal.computeKey(AppJson.encodeToString(AutomationWorkflowStep.serializer(), step), "automation_workflow:0")
        val legacy = WorkflowJournal.Entry(0, key,
            """{"index":0,"action":"node_script","success":true,"message":"old","outputText":"legacy text"}""",
            "done", WorkflowJournal.NODE_KIND_SENSITIVE_TOOL, 1, "legacy-checkpoint")
        journal.pathOf("legacy-plain").writeText(AppJson.encodeToString(WorkflowJournal.Entry.serializer(), legacy) + "\n")
        val outcome = workflow.run(listOf(step, AutomationWorkflowStep(action = "input_text", textFrom = 1)), "legacy-plain")
        assertFalse(outcome.content, outcome.isError)
        assertEquals(0, scriptCalls)
        coVerify(exactly = 1) { manager.inputText("legacy text") }
    }

    private fun fixture(test: suspend Fixture.() -> Unit) = runBlocking {
        val directory = Files.createTempDirectory("protected-device-result").toFile()
        try {
            Fixture(directory).test()
        } finally {
            directory.deleteRecursively()
        }
    }

    private class Fixture(private val directory: File) {
        var cipher = ResultCipher()
        var journal = WorkflowJournal(directory, cipher)
        var recovery = DeviceWorkflowRecovery(journal)
        val manager = mockk<AutomationManager>()
        var scriptCalls = 0
        var response = VALID
        var stopAfterScript = false
        var throwBeforeReturn = false
        var failOnCall: Int? = null
        var allowed = true
        var workflow = newWorkflow()
        val steps = AutomationWorkflowParser.parse(PLAN).getOrThrow()

        init {
            coEvery { manager.inputText(any()) } returns true
        }

        private fun newWorkflow() = AutomationWorkflow(manager, journal, nodeScriptExecutor = { _, _ ->
            scriptCalls++
            check(!throwBeforeReturn && scriptCalls != failOnCall) { "synthetic unknown effect" }
            if (stopAfterScript) allowed = false
            SkillEngineResult.Success(response, listOf(SECRET))
        })

        fun reopen(newCipher: ResultCipher = cipher) {
            cipher = newCipher
            journal = WorkflowJournal(directory, cipher)
            recovery = DeviceWorkflowRecovery(journal)
            workflow = newWorkflow()
            allowed = true
            stopAfterScript = false
        }

        suspend fun start(run: String, plan: List<AutomationWorkflowStep> = steps) =
            workflow.runManaged(plan, run, "synthetic-owner", false, recovery, mayExecute = { allowed }) {}

        suspend fun resume(run: String) =
            workflow.runManaged(null, run, "synthetic-owner", true, recovery, mayExecute = { allowed }) {}

        suspend fun direct(run: String) = workflow.run(steps, run, retryUnknown = true)

        suspend fun pauseOrNull(run: String) = recovery.observePending().first().singleOrNull { it.runId == run }

        suspend fun pause(run: String) = checkNotNull(pauseOrNull(run))

        fun entries(run: String) = journal.pathOf(run).readLines().map {
            AppJson.decodeFromString(WorkflowJournal.Entry.serializer(), it)
        }

        fun writeRaw(run: String, records: List<WorkflowJournal.Entry>) {
            journal.pathOf(run).writeText(records.joinToString(separator = "\n", postfix = "\n") {
                AppJson.encodeToString(WorkflowJournal.Entry.serializer(), it)
            })
        }

        fun appendRaw(run: String, entry: WorkflowJournal.Entry) {
            journal.pathOf(run).appendText(AppJson.encodeToString(WorkflowJournal.Entry.serializer(), entry) + "\n")
        }

        fun alter(run: String, sequence: Int? = null, append: Boolean = false, change: (WorkflowJournal.Entry) -> WorkflowJournal.Entry) {
            val records = entries(run).toMutableList()
            val index = if (sequence == null) records.lastIndex else records.indexOfLast { it.nodeSeq == sequence }
            val changed = change(records[index])
            if (append) records += changed else records[index] = changed
            writeRaw(run, records)
        }
    }

    private class ResultCipher(private val resultSeed: Byte = 41) : SecureKeyCipher {
        override suspend fun encrypt(plain: String): String {
            val purpose = if (plain.startsWith("[")) 'p' else 'r'
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key(purpose))
            return "test_$purpose:" + Base64.getEncoder().encodeToString(cipher.iv + cipher.doFinal(plain.toByteArray()))
        }

        override suspend fun decrypt(stored: String): String = decryptOrNull(stored).orEmpty()

        override suspend fun decryptOrNull(stored: String): String? {
            if (!stored.startsWith("test_")) return stored
            return runCatching {
                val ciphertext = Base64.getDecoder().decode(stored.substringAfter(':'))
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, key(stored[5]), GCMParameterSpec(128, ciphertext.copyOfRange(0, 12)))
                cipher.doFinal(ciphertext.copyOfRange(12, ciphertext.size)).decodeToString()
            }.getOrNull()
        }

        private fun key(purpose: Char) = SecretKeySpec(ByteArray(16) { if (purpose == 'p') 13 else resultSeed }, "AES")
    }

    companion object {
        private const val SECRET = "synthetic-private-payload"
        private const val VALID = """{"secret":"$SECRET"}"""
        private const val PLAN = """
            [{"action":"node_script","code":"synthetic","outputSchema":{
                "type":"object","required":["secret"],"properties":{"secret":{"type":"string"}}
            }},{"action":"input_text","textFrom":1}]
        """
    }
}
