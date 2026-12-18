package io.zer0.muse.transformer

import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StructuredContextCheckpointContractTest {

    private fun sampleCheckpoint(
        checkpointId: String = "cp-1",
        sessionId: String = "session-a",
        branchPathIds: List<String> = listOf("m1", "m2", "m3"),
        coveredFromSeq: Long = 1L,
        coveredToSeq: Long = 12L,
        status: CheckpointStatus = CheckpointStatus.ACTIVE,
        failureReason: String? = null,
        revokedSources: Set<String> = emptySet(),
    ): TaskContextCheckpoint = TaskContextCheckpoint(
        checkpointId = checkpointId,
        sessionId = sessionId,
        branchPathIds = branchPathIds,
        coveredFromSeq = coveredFromSeq,
        coveredToSeq = coveredToSeq,
        goals = listOf(
            CheckpointFact(
                id = "goal-1",
                text = "Implement structured context checkpoints",
                sourceMessageIds = listOf("m1"),
            ),
            CheckpointFact(
                id = "goal-secret",
                text = "Read private config file",
                sourceMessageIds = listOf("m2"),
                sourceFiles = setOf("secrets/api.env"),
            ),
        ),
        decisions = listOf(
            CheckpointFact(
                id = "dec-1",
                text = "Keep raw messages inspectable after compression",
                sourceMessageIds = listOf("m3"),
                sourceFiles = setOf("docs/design.md"),
            ),
        ),
        unfinishedItems = listOf(
            CheckpointFact(
                id = "todo-1",
                text = "Wire UI compression banner",
                sourceMessageIds = listOf("m3"),
            ),
        ),
        verifiedOutputs = listOf(
            VerifiedStepOutput(
                stepId = "step-parse-schema",
                summary = "Parsed schema cleanly",
                outputDigest = "sha256:aaa",
                sourceMessageId = "m2",
                sourceFiles = setOf("docs/design.md"),
            ),
            VerifiedStepOutput(
                stepId = "step-read-secret",
                summary = "Loaded secret file",
                outputDigest = "sha256:bbb",
                sourceMessageId = "m2",
                sourceFiles = setOf("secrets/api.env"),
            ),
        ),
        fileVersions = mapOf(
            "docs/design.md" to "v1",
            "secrets/api.env" to "v2",
        ),
        revokedSources = revokedSources,
        status = status,
        failureReason = failureReason,
        updatedAtMs = 1_700_000_000_000L,
    )

    @Test
    fun `switching to a sibling retry branch never leaks facts or files from another branch`() {
        val branchACheckpoint = sampleCheckpoint(
            checkpointId = "cp-branch-a",
            branchPathIds = listOf("m1", "m2-a", "m3-a"),
        )

        val selection = StructuredContextCheckpointContract.selectCheckpointForBranch(
            sessionId = "session-a",
            activeBranchPathIds = listOf("m1", "m2-b", "m3-b"),
            candidates = listOf(branchACheckpoint),
        )

        check(selection is BranchCheckpointSelection.FallbackToRaw)
        assertEquals(CheckpointFallbackReason.NO_MATCHING_BRANCH_CHECKPOINT, selection.reason)
        assertFalse(StructuredContextCheckpointContract.shouldSkipVerifiedStep(selection, "step-parse-schema"))
    }

    @Test
    fun `active branch continuation selects latest prefix-matching checkpoint`() {
        val older = sampleCheckpoint(
            checkpointId = "cp-old",
            branchPathIds = listOf("m1", "m2"),
            coveredFromSeq = 1L,
            coveredToSeq = 6L,
        )
        val newer = sampleCheckpoint(
            checkpointId = "cp-new",
            branchPathIds = listOf("m1", "m2", "m3"),
            coveredFromSeq = 1L,
            coveredToSeq = 14L,
        )
        val sibling = sampleCheckpoint(
            checkpointId = "cp-sibling",
            branchPathIds = listOf("m1", "m2-retry"),
            coveredFromSeq = 1L,
            coveredToSeq = 20L,
        )

        val selection = StructuredContextCheckpointContract.selectCheckpointForBranch(
            sessionId = "session-a",
            activeBranchPathIds = listOf("m1", "m2", "m3", "m4"),
            candidates = listOf(older, newer, sibling),
        )

        check(selection is BranchCheckpointSelection.Selected)
        assertEquals("cp-new", selection.checkpoint.checkpointId)
        assertTrue(selection.checkpoint.coversSequence(14L))
        assertFalse(selection.checkpoint.coversSequence(15L))
        assertEquals(setOf("m1", "m2", "m3"), selection.checkpoint.traceableSourceMessageIds())
    }

    @Test
    fun `revoked file permissions are dropped immediately across facts verified outputs and fileVersions`() {
        val checkpoint = sampleCheckpoint()

        val selection = StructuredContextCheckpointContract.selectCheckpointForBranch(
            sessionId = "session-a",
            activeBranchPathIds = listOf("m1", "m2", "m3", "m4"),
            candidates = listOf(checkpoint),
            activeRevokedSources = setOf("secrets\\API.ENV"),
        )

        check(selection is BranchCheckpointSelection.Selected)
        assertFalse("secrets/api.env" in selection.checkpoint.fileVersions)
        assertEquals(mapOf("docs/design.md" to "v1"), selection.checkpoint.fileVersions)
        assertFalse(selection.checkpoint.goals.any { it.id == "goal-secret" })
        assertTrue(selection.checkpoint.goals.any { it.id == "goal-1" })
        assertFalse("step-read-secret" in selection.skippedVerifiedStepIds)
        assertTrue("step-read-secret" in selection.invalidatedVerifiedStepIds)
        assertTrue("step-parse-schema" in selection.skippedVerifiedStepIds)
        assertTrue(selection.strippedRevokedSources.isNotEmpty())
    }

    @Test
    fun `already verified steps are skipped unless a referenced file version changed`() {
        val checkpoint = sampleCheckpoint()

        val unchanged = StructuredContextCheckpointContract.selectCheckpointForBranch(
            sessionId = "session-a",
            activeBranchPathIds = listOf("m1", "m2", "m3", "m4"),
            candidates = listOf(checkpoint),
            currentFileVersions = mapOf("docs/design.md" to "v1", "secrets/api.env" to "v2"),
        )
        assertEquals(
            listOf("step-new"),
            StructuredContextCheckpointContract.filterPendingSteps(
                unchanged,
                listOf("step-parse-schema", "step-read-secret", "step-new"),
            ),
        )

        val drifted = StructuredContextCheckpointContract.selectCheckpointForBranch(
            sessionId = "session-a",
            activeBranchPathIds = listOf("m1", "m2", "m3", "m4"),
            candidates = listOf(checkpoint),
            currentFileVersions = mapOf("docs/design.md" to "v99"),
        )
        assertFalse(StructuredContextCheckpointContract.shouldSkipVerifiedStep(drifted, "step-parse-schema"))
        assertTrue(StructuredContextCheckpointContract.shouldSkipVerifiedStep(drifted, "step-read-secret"))
        assertEquals(
            listOf("step-parse-schema", "step-new"),
            StructuredContextCheckpointContract.filterPendingSteps(
                drifted,
                listOf("step-parse-schema", "step-read-secret", "step-new"),
            ),
        )
    }

    @Test
    fun `failed checkpoint falls back to raw messages and reports honest status copy`() {
        val failedCheckpoint = sampleCheckpoint(
            status = CheckpointStatus.FAILED_FALLBACK_TO_RAW,
            failureReason = "摘要模型请求超时",
        )

        val selection = StructuredContextCheckpointContract.selectCheckpointForBranch(
            sessionId = "session-a",
            activeBranchPathIds = listOf("m1", "m2", "m3"),
            candidates = listOf(failedCheckpoint),
        )

        assertTrue(selection is BranchCheckpointSelection.FallbackToRaw)
        val status = StructuredContextCheckpointContract.buildCompressionStatus(
            selection = selection,
            contextWindowTokens = 16_000,
            usedTokens = 9_500,
        )

        assertEquals(ContextWindowStage.FALLBACK_TO_RAW, status.stage)
        assertEquals(6_500, status.remainingTokens)
        assertNull(status.activeCheckpointId)
        assertTrue(status.canViewRawHistory)
        assertEquals("摘要模型请求超时", status.failureReason)
        assertTrue(status.detail.contains("摘要模型请求超时"))
        assertFalse(StructuredContextCheckpointContract.containsMisleadingContextPromise(status.headline))
        assertFalse(StructuredContextCheckpointContract.containsMisleadingContextPromise(status.detail))
    }

    @Test
    fun `compression status reports covered range remaining budget and never promises infinite context`() {
        val activeSelection = StructuredContextCheckpointContract.selectCheckpointForBranch(
            sessionId = "session-a",
            activeBranchPathIds = listOf("m1", "m2", "m3", "m4"),
            candidates = listOf(sampleCheckpoint(coveredFromSeq = 1L, coveredToSeq = 18L)),
        )
        val activeStatus = StructuredContextCheckpointContract.buildCompressionStatus(
            selection = activeSelection,
            contextWindowTokens = 32_000,
            usedTokens = 12_000,
        )
        assertEquals(ContextWindowStage.COMPRESSED_ACTIVE, activeStatus.stage)
        assertEquals(1L, activeStatus.coveredFromSeq)
        assertEquals(18L, activeStatus.coveredToSeq)
        assertEquals(20_000, activeStatus.remainingTokens)
        assertTrue(activeStatus.canViewRawHistory)
        assertNotNull(activeStatus.activeCheckpointId)

        val smallWindowStatus = StructuredContextCheckpointContract.buildCompressionStatus(
            selection = activeSelection,
            contextWindowTokens = 4_000,
            usedTokens = 6_200,
        )
        assertEquals(ContextWindowStage.WINDOW_TOO_SMALL, smallWindowStatus.stage)
        assertEquals(0, smallWindowStatus.remainingTokens)
        assertTrue(smallWindowStatus.canViewRawHistory)

        val normalStatus = StructuredContextCheckpointContract.buildCompressionStatus(
            selection = BranchCheckpointSelection.FallbackToRaw(CheckpointFallbackReason.NO_MATCHING_BRANCH_CHECKPOINT),
            contextWindowTokens = 16_000,
            usedTokens = 2_000,
        )
        assertEquals(ContextWindowStage.NORMAL, normalStatus.stage)
        assertEquals(14_000, normalStatus.remainingTokens)

        listOf(activeStatus, smallWindowStatus, normalStatus).forEach { snapshot ->
            assertFalse(StructuredContextCheckpointContract.containsMisleadingContextPromise(snapshot.headline))
            assertFalse(StructuredContextCheckpointContract.containsMisleadingContextPromise(snapshot.detail))
        }
    }

    @Test
    fun `session mismatch and memory citation revocation are enforced strictly`() {
        val selection = StructuredContextCheckpointContract.selectCheckpointForBranch(
            sessionId = "session-b",
            activeBranchPathIds = listOf("m1", "m2", "m3"),
            candidates = listOf(sampleCheckpoint(sessionId = "session-a")),
        )
        check(selection is BranchCheckpointSelection.FallbackToRaw)
        assertEquals(
            CheckpointFallbackReason.SESSION_MISMATCH,
            selection.reason,
        )

        val visibleCitations = StructuredContextCheckpointContract.filterVisibleMemoryCitations(
            injectedMemoryIds = setOf("mem-1", "mem-2"),
            candidateMemoryIds = listOf("mem-1", "mem-2", "mem-3"),
            revokedMemoryIds = setOf("mem-2"),
        )
        assertEquals(listOf("mem-1"), visibleCitations)
    }

    @Test
    fun `pre-compression extension hook rejects unauthorized timeout or over-budget advice safely`() {
        val unauthorized = StructuredContextCheckpointContract.evaluatePreCompressionHook(
            advice = PreCompressionExtensionAdvice("ext-1", setOf("m1"), listOf("note"), 100, authorized = false),
            hardTokenBudget = 500,
        )
        assertEquals(CompressionHookRejectionReason.UNAUTHORIZED, unauthorized.rejectedReason)
        assertTrue(unauthorized.acceptedKeepMessageIds.isEmpty())
        assertTrue(unauthorized.mainPathContinues)

        val timedOut = StructuredContextCheckpointContract.evaluatePreCompressionHook(
            advice = PreCompressionExtensionAdvice("ext-1", setOf("m1"), listOf("note"), 100, authorized = true),
            hardTokenBudget = 500,
            timedOut = true,
        )
        assertEquals(CompressionHookRejectionReason.TIMED_OUT, timedOut.rejectedReason)
        assertTrue(timedOut.mainPathContinues)

        val overBudget = StructuredContextCheckpointContract.evaluatePreCompressionHook(
            advice = PreCompressionExtensionAdvice("ext-1", setOf("m1"), listOf("note"), 900, authorized = true),
            hardTokenBudget = 500,
        )
        assertEquals(CompressionHookRejectionReason.EXCEEDS_HARD_BUDGET, overBudget.rejectedReason)
        assertTrue(overBudget.acceptedNotes.isEmpty())
        assertTrue(overBudget.mainPathContinues)

        val accepted = StructuredContextCheckpointContract.evaluatePreCompressionHook(
            advice = PreCompressionExtensionAdvice("ext-1", setOf("m1"), listOf("keep checklist"), 200, authorized = true),
            hardTokenBudget = 500,
        )
        assertNull(accepted.rejectedReason)
        assertEquals(setOf("m1"), accepted.acceptedKeepMessageIds)
        assertEquals(listOf("keep checklist"), accepted.acceptedNotes)
    }

    @Test
    fun `key constraints retain goals prohibitions unresolved versions and references with source ids`() {
        val message = UIMessage(
            role = MessageRole.USER,
            content = listOf(
                "目标：修复压缩链路",
                "禁止项：不要改聊天主屏",
                "未解决问题：升级到 v2.9.0 交付版本待验证？",
                "引用：docs/plans/2026-12-18-hana-mulin/plan.md 和 https://example.com/spec",
            ).joinToString("\n"),
        )

        val constraints = StructuredContextCheckpointContract.extractKeyConstraints(listOf(message))

        assertTrue(constraints.any { it.kind == KeyConstraintKind.GOAL && it.text.contains("修复压缩链路") })
        assertTrue(constraints.any { it.kind == KeyConstraintKind.PROHIBITION && it.text.contains("不要改聊天主屏") })
        assertTrue(constraints.any { it.kind == KeyConstraintKind.UNRESOLVED && it.text.contains("待验证") })
        assertTrue(constraints.any { it.kind == KeyConstraintKind.VERSION && it.text.contains("v2.9.0") })
        assertTrue(constraints.any { it.kind == KeyConstraintKind.REFERENCE && it.text.contains("plan.md") })
        assertTrue(constraints.all { it.sourceMessageIds == listOf(message.id.toString()) })
    }

    @Test
    fun `key constraint section is appended fixed and skips facts already in summary`() {
        val message = UIMessage(
            role = MessageRole.USER,
            content = "目标：保留目标\n禁止项：不得覆盖旧摘要\n引用：docs/reference/plan.md",
        )

        val section = StructuredContextCheckpointContract.buildKeyConstraintsSection(
            messages = listOf(message),
            existingSummary = "已有摘要：目标：保留目标",
        )

        assertTrue(section.contains("### 关键约束（固定保留）"))
        assertTrue(section.contains("禁止项"))
        assertTrue(section.contains("引用"))
        assertFalse("摘要里已有的目标不重复追加", section.contains("目标：保留目标"))
    }

    @Test
    fun `interruption at each compression stage keeps successful summary and raw history visible`() {
        val existingSummary = "### 关键约束\n- 用户目标：保留旧摘要"

        CompressionCommitStage.entries.forEach { stage ->
            val snapshot = StructuredContextCheckpointContract.resolveCompressionCommit(
                existingValidSummary = existingSummary,
                generatedSummary = "新生成的摘要",
                interruptedAt = stage,
            )
            assertNull(snapshot.committedSummary)
            assertEquals(existingSummary, snapshot.retainedSummary)
            assertEquals(stage, snapshot.interruptedStage)
            assertTrue(snapshot.rawHistoryVisible)
        }

        val committed = StructuredContextCheckpointContract.resolveCompressionCommit(
            existingValidSummary = existingSummary,
            generatedSummary = "新生成的摘要",
        )
        assertEquals("新生成的摘要", committed.committedSummary)
        assertEquals(existingSummary, committed.retainedSummary)
        assertNull(committed.interruptedStage)
        assertTrue(committed.rawHistoryVisible)
    }
}
