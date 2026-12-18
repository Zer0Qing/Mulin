package io.zer0.muse.backup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RestorePreviewAndMigrationContractTest {

    private fun buildSyntheticManifest(
        archiveDigest: String = "sha256_archive_001",
    ): BackupRestoreManifest = BackupRestoreManifest(
        archiveId = "arc_2026_12",
        archiveDigest = archiveDigest,
        schemaVersion = 4,
        sourceDeviceId = "dev_source",
        targetAssistantId = "asst_main",
        includedCategories = setOf(
            RestoreItemCategory.CONVERSATIONS,
            RestoreItemCategory.MEMORY_FACTS,
            RestoreItemCategory.AUTOMATIONS,
        ),
        excludedCategories = setOf(RestoreItemCategory.SETTINGS),
        items = listOf(
            BackupManifestItem(
                itemId = "item_add",
                category = RestoreItemCategory.CONVERSATIONS,
                displayName = "新会话记录",
                contentDigest = "d_new",
                schemaVersion = 4,
            ),
            BackupManifestItem(
                itemId = "item_same",
                category = RestoreItemCategory.MEMORY_FACTS,
                displayName = "未变化事实",
                contentDigest = "d_same",
                schemaVersion = 4,
            ),
            BackupManifestItem(
                itemId = "item_replace",
                category = RestoreItemCategory.MEMORY_FACTS,
                displayName = "已更新事实",
                contentDigest = "d_v2",
                schemaVersion = 4,
            ),
            BackupManifestItem(
                itemId = "item_disable_skill",
                category = RestoreItemCategory.AUTOMATIONS,
                displayName = "日报任务",
                contentDigest = "d_auto_1",
                schemaVersion = 4,
                requiredSkillIds = setOf("skill_missing_pdf"),
            ),
            BackupManifestItem(
                itemId = "item_disable_perm",
                category = RestoreItemCategory.AUTOMATIONS,
                displayName = "工作区巡检任务",
                contentDigest = "d_auto_2",
                schemaVersion = 4,
                requiredFileScopeIds = setOf("scope_revoked_dir"),
            ),
            BackupManifestItem(
                itemId = "item_corrupt",
                category = RestoreItemCategory.CONVERSATIONS,
                displayName = "损坏记录",
                contentDigest = "d_bad",
                schemaVersion = 4,
                payloadValid = false,
            ),
            BackupManifestItem(
                itemId = "item_future_schema",
                category = RestoreItemCategory.MEMORY_FACTS,
                displayName = "未来格式记录",
                contentDigest = "d_v99",
                schemaVersion = 99,
            ),
            BackupManifestItem(
                itemId = "item_wrong_assistant",
                category = RestoreItemCategory.MEMORY_FACTS,
                displayName = "跨助手记录",
                contentDigest = "d_other",
                schemaVersion = 4,
                targetAssistantId = "asst_other",
            ),
        ),
    )

    private fun buildLocalSnapshot(
        previouslyImportedDigests: Set<String> = emptySet(),
    ): LocalRestoreSnapshot = LocalRestoreSnapshot(
        localItemsById = mapOf(
            "item_same" to LocalExistingItem("item_same", RestoreItemCategory.MEMORY_FACTS, "d_same"),
            "item_replace" to LocalExistingItem("item_replace", RestoreItemCategory.MEMORY_FACTS, "d_v1"),
            "item_disable_perm" to LocalExistingItem("item_disable_perm", RestoreItemCategory.AUTOMATIONS, "d_old"),
        ),
        availableSkillIds = setOf("skill_search"),
        grantedFileScopeIds = setOf("scope_active"),
        minSupportedSchemaVersion = 1,
        maxSupportedSchemaVersion = 5,
        activeTargetAssistantId = "asst_main",
        previouslyImportedArchiveDigests = previouslyImportedDigests,
        rulesRevision = "rev_1",
    )

    private fun buildSafetyReceipt(verified: Boolean = true): LocalSafetyArchiveReceipt = LocalSafetyArchiveReceipt(
        archivePath = "/data/user/0/io.zer0.muse/files/backup/pre-restore-1700000000.tar.gz",
        createdAtMillis = 1_700_000_000_000L,
        retentionPolicy = SafetyArchiveRetentionPolicy.KeepForDays(14),
        archiveDigest = "sha256_local_safety_001",
        verifiedReadable = verified,
    )

    @Test
    fun buildRestorePreviewClassifiesAllFiveDecisionsAccurately() {
        val manifest = buildSyntheticManifest()
        val local = buildLocalSnapshot()

        val preview = RestorePreviewAndMigrationContract.buildRestorePreview(
            manifest = manifest,
            localState = local,
            conflictPolicy = RestoreConflictPolicy.REPLACE_EXISTING,
        )

        val byId = preview.entries.associateBy { it.item.itemId }
        assertEquals(RestoreDecisionKind.ADD, byId["item_add"]?.decision?.kind)
        assertEquals(RestoreDecisionKind.KEEP_CURRENT, byId["item_same"]?.decision?.kind)
        assertEquals(RestoreDecisionKind.REPLACE, byId["item_replace"]?.decision?.kind)
        assertTrue(byId["item_replace"]?.willOverwriteLocal == true)

        val skillDisabled = byId["item_disable_skill"]?.decision
        check(skillDisabled is RestoreItemDecision.DisableFirst) { "Expected DisableFirst, got $skillDisabled" }
        assertEquals(DisableFirstReason.MISSING_SKILL_DEPENDENCY, skillDisabled.reason)

        val permDisabled = byId["item_disable_perm"]?.decision
        check(permDisabled is RestoreItemDecision.DisableFirst) { "Expected DisableFirst, got $permDisabled" }
        assertEquals(DisableFirstReason.REVOKED_FILE_PERMISSION, permDisabled.reason)
        assertTrue(byId["item_disable_perm"]?.willOverwriteLocal == true)

        val corruptDecision = byId["item_corrupt"]?.decision
        check(corruptDecision is RestoreItemDecision.Unimportable) { "Expected Unimportable, got $corruptDecision" }
        assertEquals(UnimportableReason.CORRUPTED_PAYLOAD, corruptDecision.reason)

        val futureDecision = byId["item_future_schema"]?.decision
        check(futureDecision is RestoreItemDecision.Unimportable) { "Expected Unimportable, got $futureDecision" }
        assertEquals(UnimportableReason.UNSUPPORTED_SCHEMA_VERSION, futureDecision.reason)

        val mismatchDecision = byId["item_wrong_assistant"]?.decision
        check(mismatchDecision is RestoreItemDecision.Unimportable) { "Expected Unimportable, got $mismatchDecision" }
        assertEquals(UnimportableReason.TARGET_ASSISTANT_MISMATCH, mismatchDecision.reason)

        assertEquals(1, preview.counts.addCount)
        assertEquals(1, preview.counts.keepCurrentCount)
        assertEquals(1, preview.counts.replaceCount)
        assertEquals(2, preview.counts.disableFirstCount)
        assertEquals(3, preview.counts.unimportableCount)
        assertEquals(8, preview.counts.totalCount)
        assertEquals(setOf(RestoreItemCategory.SETTINGS), preview.excludedCategories)
        assertFalse(preview.isDuplicateSourceImport)
    }

    @Test
    fun buildRestorePreviewRespectsKeepCurrentConflictPolicy() {
        val manifest = buildSyntheticManifest()
        val local = buildLocalSnapshot()

        val preview = RestorePreviewAndMigrationContract.buildRestorePreview(
            manifest = manifest,
            localState = local,
            conflictPolicy = RestoreConflictPolicy.KEEP_CURRENT,
        )

        val byId = preview.entries.associateBy { it.item.itemId }
        assertEquals(RestoreDecisionKind.KEEP_CURRENT, byId["item_replace"]?.decision?.kind)
        assertEquals(RestoreDecisionKind.KEEP_CURRENT, byId["item_disable_perm"]?.decision?.kind)
        assertEquals(0, preview.counts.replaceCount)
        assertEquals(3, preview.counts.keepCurrentCount)
    }

    @Test
    fun verifyRestoreCommitPreconditionsEnforcesDigestTargetRulesCancelAndDuplicateConfirmation() {
        val manifest = buildSyntheticManifest(archiveDigest = "sha256_dup_001")
        val local = buildLocalSnapshot(previouslyImportedDigests = setOf("sha256_dup_001"))
        val preview = RestorePreviewAndMigrationContract.buildRestorePreview(
            manifest = manifest,
            localState = local,
            conflictPolicy = RestoreConflictPolicy.REPLACE_EXISTING,
        )
        assertTrue(preview.requiresDuplicateConfirmation)

        val cancelled = RestorePreviewAndMigrationContract.verifyRestoreCommitPreconditions(
            preview = preview,
            currentArchiveDigest = preview.archiveDigest,
            currentTargetRuleFingerprint = preview.targetRuleFingerprint,
            userDecision = RestoreCommitUserDecision.CANCEL,
        )
        check(cancelled is RestorePreconditionResult.Cancelled) { "Expected Cancelled, got $cancelled" }
        assertEquals(0, cancelled.writesPerformed)

        val digestMismatch = RestorePreviewAndMigrationContract.verifyRestoreCommitPreconditions(
            preview = preview,
            currentArchiveDigest = "sha256_tampered",
            currentTargetRuleFingerprint = preview.targetRuleFingerprint,
            userDecision = RestoreCommitUserDecision.CONFIRM_DUPLICATE_REIMPORT,
        )
        check(digestMismatch is RestorePreconditionResult.Blocked) { "Expected Blocked, got $digestMismatch" }
        assertEquals(RestorePreconditionFailure.ARCHIVE_DIGEST_MISMATCH, digestMismatch.reason)

        val driftedFingerprint = RestorePreviewAndMigrationContract.computeTargetRuleFingerprint(
            localState = local.copy(activeTargetAssistantId = "asst_changed"),
            conflictPolicy = RestoreConflictPolicy.REPLACE_EXISTING,
        )
        val ruleDrift = RestorePreviewAndMigrationContract.verifyRestoreCommitPreconditions(
            preview = preview,
            currentArchiveDigest = preview.archiveDigest,
            currentTargetRuleFingerprint = driftedFingerprint,
            userDecision = RestoreCommitUserDecision.CONFIRM_DUPLICATE_REIMPORT,
        )
        check(ruleDrift is RestorePreconditionResult.Blocked) { "Expected Blocked, got $ruleDrift" }
        assertEquals(RestorePreconditionFailure.TARGET_RULE_DRIFT, ruleDrift.reason)

        val needsDupConfirm = RestorePreviewAndMigrationContract.verifyRestoreCommitPreconditions(
            preview = preview,
            currentArchiveDigest = preview.archiveDigest,
            currentTargetRuleFingerprint = preview.targetRuleFingerprint,
            userDecision = RestoreCommitUserDecision.CONFIRM,
        )
        assertTrue(needsDupConfirm is RestorePreconditionResult.RequiresDuplicateConfirmation)

        val ready = RestorePreviewAndMigrationContract.verifyRestoreCommitPreconditions(
            preview = preview,
            currentArchiveDigest = preview.archiveDigest,
            currentTargetRuleFingerprint = preview.targetRuleFingerprint,
            userDecision = RestoreCommitUserDecision.CONFIRM_DUPLICATE_REIMPORT,
        )
        check(ready is RestorePreconditionResult.ReadyToCommit) { "Expected ReadyToCommit, got $ready" }
        assertEquals(
            listOf("item_add", "item_replace", "item_disable_skill", "item_disable_perm"),
            ready.plannedWriteItemIds,
        )
    }

    @Test
    fun stagedRestoreRejectsUnverifiedSafetyArchiveBeforeAnyWrite() {
        val manifest = buildSyntheticManifest()
        val local = buildLocalSnapshot()
        val preview = RestorePreviewAndMigrationContract.buildRestorePreview(
            manifest = manifest,
            localState = local,
            conflictPolicy = RestoreConflictPolicy.REPLACE_EXISTING,
        )
        val ready = RestorePreviewAndMigrationContract.verifyRestoreCommitPreconditions(
            preview = preview,
            currentArchiveDigest = preview.archiveDigest,
            currentTargetRuleFingerprint = preview.targetRuleFingerprint,
            userDecision = RestoreCommitUserDecision.CONFIRM,
        )
        check(ready is RestorePreconditionResult.ReadyToCommit) { "Expected ReadyToCommit, got $ready" }

        val rejected = RestorePreviewAndMigrationContract.startStagedRestore(
            restoreId = "restore_1",
            precondition = ready,
            preview = preview,
            safetyArchiveReceipt = buildSafetyReceipt(verified = false),
        )
        check(rejected is StagedRestoreStartResult.Rejected) { "Expected Rejected, got $rejected" }
        assertEquals(StagedRestoreStartRejectReason.SAFETY_ARCHIVE_UNVERIFIED, rejected.reason)
    }

    @Test
    fun stagedRestoreSupportsPartialFailureResumeAndReportsExactCountsWithSafetyReceipt() {
        val manifest = buildSyntheticManifest()
        val local = buildLocalSnapshot()
        val preview = RestorePreviewAndMigrationContract.buildRestorePreview(
            manifest = manifest,
            localState = local,
            conflictPolicy = RestoreConflictPolicy.REPLACE_EXISTING,
        )
        val ready = RestorePreviewAndMigrationContract.verifyRestoreCommitPreconditions(
            preview = preview,
            currentArchiveDigest = preview.archiveDigest,
            currentTargetRuleFingerprint = preview.targetRuleFingerprint,
            userDecision = RestoreCommitUserDecision.CONFIRM,
        )
        check(ready is RestorePreconditionResult.ReadyToCommit) { "Expected ReadyToCommit, got $ready" }
        val receipt = buildSafetyReceipt(verified = true)

        val started = RestorePreviewAndMigrationContract.startStagedRestore(
            restoreId = "restore_partial_resume",
            precondition = ready,
            preview = preview,
            safetyArchiveReceipt = receipt,
        )
        check(started is StagedRestoreStartResult.Started) { "Expected Started, got $started" }

        var session = started.session
        assertEquals(StagedRestorePhase.READY, session.phase)
        assertEquals(4, session.pendingItemIds().size)

        // 提交 1 个普通项和 1 个停用优先项
        session = session.markItemCommitted("item_add")
        session = session.markItemCommitted("item_disable_skill")
        // 幂等重放不重复计数
        session = session.markItemCommitted("item_add")

        // 模拟写入 item_replace 时磁盘满发生部分失败
        session = session.recordPartialFailure("item_replace", "磁盘空间不足")
        val pausedSummary = session.summary()
        assertEquals(StagedRestorePhase.PAUSED_PARTIAL_FAILURE, pausedSummary.phase)
        assertEquals(1, pausedSummary.committedCount)
        assertEquals(1, pausedSummary.disabledCount)
        assertEquals(1, pausedSummary.pendingCount)
        assertEquals(4, pausedSummary.skippedCount)
        assertEquals(1, pausedSummary.failedCount)
        assertTrue(pausedSummary.originalDataPreserved)
        assertEquals(receipt, pausedSummary.safetyArchiveReceipt)
        assertEquals("磁盘空间不足", pausedSummary.failureReason)
        assertEquals(listOf("item_replace"), session.failedItemIds())

        // 续跑：仅将失败项重新放回待处理，已提交项不重复写入
        session = session.prepareResume()
        assertEquals(StagedRestorePhase.IN_PROGRESS, session.phase)
        assertNull(session.failureReason)
        assertEquals(listOf("item_replace", "item_disable_perm"), session.pendingItemIds())

        session = session.markItemCommitted("item_replace")
        session = session.markItemCommitted("item_disable_perm")
        val finalSummary = session.summary()
        assertEquals(StagedRestorePhase.COMPLETED, finalSummary.phase)
        assertEquals(2, finalSummary.committedCount)
        assertEquals(2, finalSummary.disabledCount)
        assertEquals(0, finalSummary.pendingCount)
        assertEquals(4, finalSummary.skippedCount)
        assertEquals(0, finalSummary.failedCount)
        assertTrue(finalSummary.originalDataPreserved)
    }

    @Test
    fun stagedRestoreSupportsRollbackAndPreCommitCancellation() {
        val manifest = buildSyntheticManifest()
        val local = buildLocalSnapshot()
        val preview = RestorePreviewAndMigrationContract.buildRestorePreview(
            manifest = manifest,
            localState = local,
            conflictPolicy = RestoreConflictPolicy.REPLACE_EXISTING,
        )
        val ready = RestorePreviewAndMigrationContract.verifyRestoreCommitPreconditions(
            preview = preview,
            currentArchiveDigest = preview.archiveDigest,
            currentTargetRuleFingerprint = preview.targetRuleFingerprint,
            userDecision = RestoreCommitUserDecision.CONFIRM,
        )
        check(ready is RestorePreconditionResult.ReadyToCommit) { "Expected ReadyToCommit, got $ready" }

        val started = RestorePreviewAndMigrationContract.startStagedRestore(
            restoreId = "restore_cancel_rollback",
            precondition = ready,
            preview = preview,
            safetyArchiveReceipt = buildSafetyReceipt(verified = true),
        )
        check(started is StagedRestoreStartResult.Started) { "Expected Started, got $started" }

        val cancelled = started.session.cancelBeforeCommit()
        assertEquals(StagedRestorePhase.CANCELLED, cancelled.phase)
        assertTrue(cancelled.summary().originalDataPreserved)

        val partial = started.session
            .markItemCommitted("item_add")
            .recordPartialFailure("item_replace", "连接中断")
        val rolledBack = partial.rollbackToSafetyArchive()
        assertEquals(StagedRestorePhase.ROLLED_BACK, rolledBack.phase)
        assertTrue(rolledBack.summary().originalDataPreserved)
        assertNull(rolledBack.failureReason)
    }
}
