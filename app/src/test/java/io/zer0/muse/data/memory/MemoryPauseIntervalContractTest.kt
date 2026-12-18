package io.zer0.muse.data.memory

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MemoryPauseIntervalContractTest {

    private val json = Json { encodeDefaults = true }

    @Test
    fun `multi-interval pause resume pause ledger blocks only paused windows across restarts`() {
        val assistant = MemoryPauseScope.Assistant("assistant-a")
        val session = MemoryPauseScope.Session("session-1")
        val initialLedger = MemoryPauseLedger()
            .pause(assistant, atMs = 1_000L)
            .pause(assistant, atMs = 1_500L) // 重复暂停不缩窄起点
            .resume(assistant, atMs = 2_000L)
            .pause(session, atMs = 3_000L)
            .resume(session, atMs = 4_000L)
            .pause(assistant, atMs = 5_000L) // 开放区间：跨重启仍有效

        val serialized = json.encodeToString(MemoryPauseLedger.serializer(), initialLedger)
        val restored = json.decodeFromString(MemoryPauseLedger.serializer(), serialized)
        val scopes = setOf(assistant, MemoryPauseScope.Space("space-1"), session)

        assertTrue(restored.evaluateRecording(999L, scopes, legacyHistoryKnown = true).allowed)
        assertEquals(
            MemoryRecordingOutcome.PAUSED_IN_INTERVAL,
            restored.evaluateRecording(1_000L, scopes, legacyHistoryKnown = true).outcome,
        )
        assertEquals(
            MemoryRecordingOutcome.PAUSED_IN_INTERVAL,
            restored.evaluateRecording(1_999L, scopes, legacyHistoryKnown = true).outcome,
        )
        assertTrue(restored.evaluateRecording(2_000L, scopes, legacyHistoryKnown = true).allowed)
        assertEquals(
            MemoryRecordingOutcome.PAUSED_IN_INTERVAL,
            restored.evaluateRecording(3_500L, scopes, legacyHistoryKnown = true).outcome,
        )
        assertTrue(restored.evaluateRecording(4_000L, scopes, legacyHistoryKnown = true).allowed)
        assertEquals(
            MemoryRecordingOutcome.PAUSED_IN_INTERVAL,
            restored.evaluateRecording(9_999L, scopes, legacyHistoryKnown = true).outcome,
        )
    }

    @Test
    fun `global pause blocks all consumers even when caller omits global scope`() {
        val intervals = listOf(
            MemoryPauseInterval(scope = MemoryPauseScope.Global, startMs = 10_000L, endMs = 20_000L),
        )
        val scopes = setOf(
            MemoryPauseScope.Assistant("assistant-a"),
            MemoryPauseScope.Space("default"),
            MemoryPauseScope.Session("session-a"),
        )

        MemoryRecordingConsumer.entries.forEach { consumer ->
            val decision = shouldRecordMessage(
                consumer = consumer,
                timestampMs = 15_000L,
                scopes = scopes,
                intervals = intervals,
                legacyHistoryKnown = true,
            )
            assertFalse("Consumer $consumer must be blocked during global pause", decision.allowed)
            assertEquals(MemoryRecordingOutcome.PAUSED_IN_INTERVAL, decision.outcome)
            assertEquals(MemoryPauseScope.Global, decision.blockingInterval?.scope)
        }
    }

    @Test
    fun `legacy message with unknown pause history is conservatively blocked`() {
        val scopes = setOf(
            MemoryPauseScope.Assistant("assistant-a"),
            MemoryPauseScope.Session("legacy-session"),
        )

        MemoryRecordingConsumer.entries.forEach { consumer ->
            val decision = shouldRecordMessage(
                consumer = consumer,
                timestampMs = 1_700_000_000_000L,
                scopes = scopes,
                intervals = emptyList(),
                legacyHistoryKnown = false,
            )
            assertFalse("Consumer $consumer must not backfill unknown legacy history", decision.allowed)
            assertEquals(MemoryRecordingOutcome.UNKNOWN_HISTORY_BLOCKED, decision.outcome)
            assertNull(decision.blockingInterval)
        }
    }

    @Test
    fun `negative timestamp returns invalid timestamp and unrelated scopes stay unaffected`() {
        val intervals = listOf(
            MemoryPauseInterval(scope = MemoryPauseScope.Assistant("assistant-a"), startMs = 1_000L, endMs = null),
            MemoryPauseInterval(scope = MemoryPauseScope.Space("space-private"), startMs = 1_000L, endMs = null),
        )
        val invalid = shouldRecordMessage(
            timestampMs = -1L,
            scopes = setOf(MemoryPauseScope.Assistant("assistant-b")),
            intervals = intervals,
            legacyHistoryKnown = true,
        )
        assertFalse(invalid.allowed)
        assertEquals(MemoryRecordingOutcome.INVALID_TIMESTAMP, invalid.outcome)

        val assistantB = shouldRecordMessage(
            timestampMs = 2_000L,
            scopes = setOf(
                MemoryPauseScope.Assistant("assistant-b"),
                MemoryPauseScope.Space("default"),
                MemoryPauseScope.Session("session-b"),
            ),
            intervals = intervals,
            legacyHistoryKnown = true,
        )
        assertTrue(assistantB.allowed)
        assertEquals(MemoryRecordingOutcome.ALLOWED, assistantB.outcome)
    }

    @Test
    fun `overlapping intervals pick highest scope priority deterministically`() {
        val assistant = MemoryPauseScope.Assistant("assistant-a")
        val space = MemoryPauseScope.Space("space-a")
        val session = MemoryPauseScope.Session("session-a")
        val intervals = listOf(
            MemoryPauseInterval(scope = session, startMs = 100L, endMs = 500L),
            MemoryPauseInterval(scope = space, startMs = 150L, endMs = 500L),
            MemoryPauseInterval(scope = assistant, startMs = 200L, endMs = 500L),
        )

        val decision = shouldRecordMessage(
            timestampMs = 250L,
            scopes = setOf(assistant, space, session),
            intervals = intervals,
            legacyHistoryKnown = true,
        )
        assertFalse(decision.allowed)
        assertEquals(assistant, decision.blockingInterval?.scope)
    }

    @Test
    fun `contribution boundary separates reading old memory from recording new memory`() {
        val session = MemoryPauseScope.Session("session-paused")
        val ledger = MemoryPauseLedger().pause(session, atMs = 500L)

        val boundary = resolveMemoryContributionBoundary(
            existingMemoryReadable = true,
            nowMs = 800L,
            scopes = setOf(MemoryPauseScope.Assistant("default"), session),
            intervals = ledger.intervals,
        )

        assertTrue(boundary.canReadExistingMemory)
        assertFalse(boundary.canRecordNewMemory)
        assertEquals(MemoryRecordingOutcome.PAUSED_IN_INTERVAL, boundary.blockingOutcome)
    }

    @Test
    fun `separate boundary receipts preserve distinct guarantees for pause clear delete and device revocation`() {
        val pauseReceipt = buildPauseOnlyReceipt(
            scope = MemoryPauseScope.Assistant("assistant-a"),
            pausedAtMs = 1_000L,
        )
        assertTrue(pauseReceipt.existingMemoriesReadable)
        assertFalse(pauseReceipt.newMessagesRecorded)
        assertTrue(pauseReceipt.rawChatsPreserved)
        assertFalse(pauseReceipt.derivedRecordsDeleted)

        val clearReceipt = buildClearDerivedRecordsReceipt(
            scope = MemoryPauseScope.Assistant("assistant-a"),
            clearedAtMs = 2_000L,
            clearedCategories = setOf(DerivedMemoryCategory.FACTS, DerivedMemoryCategory.SUMMARIES),
            pendingCategories = setOf(DerivedMemoryCategory.MEMORY_GRAPH),
        )
        assertTrue(clearReceipt.rawChatsPreserved)
        assertTrue(clearReceipt.legacyAutoBackfillBlocked)
        assertTrue(clearReceipt.externalBackupsUnaffected)
        assertTrue(clearReceipt.backupRestoreWarningRequired)
        assertFalse(clearReceipt.isComplete)

        val deleteReceipt = buildPermanentChatDeleteReceipt(
            sessionIds = setOf("s-1", "s-2", " "),
            deletedAtMs = 3_000L,
            completedDerivedCleanup = setOf(DerivedMemoryCategory.FACTS, DerivedMemoryCategory.CHECKPOINTS),
            pendingCleanupItems = listOf(
                PendingCleanupItem(
                    category = DerivedMemoryCategory.SUMMARIES,
                    targetId = "s-2",
                    reason = "db busy",
                ),
            ),
            tombstonesWrittenCount = 4,
            unaffectedExternalBackups = listOf("backup-2026-12-01.zip"),
        )
        assertEquals(setOf("s-1", "s-2"), deleteReceipt.sessionIds)
        assertTrue(deleteReceipt.rawChatsDeleted)
        assertFalse(deleteReceipt.isComplete)
        assertEquals(4, deleteReceipt.tombstonesWrittenCount)
        assertEquals(listOf("backup-2026-12-01.zip"), deleteReceipt.unaffectedExternalBackups)

        val revokeReceipt = buildPairedDeviceRevocationReceipt(
            deviceId = "desktop-node-1",
            revokedAtMs = 4_000L,
            remoteCacheClearStatus = RemoteCacheClearStatus.PENDING,
        )
        assertTrue(revokeReceipt.futureAccessBlocked)
        assertTrue(revokeReceipt.alreadyDownloadedCopiesSeparate)
        assertEquals(RemoteCacheClearStatus.PENDING, revokeReceipt.remoteCacheClearStatus)
        assertTrue(revokeReceipt.localHistoryPreserved)
    }

    @Test
    fun `archive auto delete is disabled by default and previews protected vs eligible sessions`() {
        val dayMs = 86_400_000L
        val nowMs = 100L * dayMs
        val defaultPolicy = ArchiveAutoDeletePolicy()
        assertFalse("Archive auto-delete must default to disabled", defaultPolicy.enabled)

        val candidates = listOf(
            ArchiveSessionCandidate(
                sessionId = "active-chat",
                assistantId = "default",
                archivedAtMs = null,
            ),
            ArchiveSessionCandidate(
                sessionId = "recent-archived",
                assistantId = "default",
                archivedAtMs = nowMs - 10L * dayMs,
            ),
            ArchiveSessionCandidate(
                sessionId = "pinned-archived",
                assistantId = "default",
                archivedAtMs = nowMs - 60L * dayMs,
                isPinned = true,
            ),
            ArchiveSessionCandidate(
                sessionId = "linked-archived",
                assistantId = "default",
                archivedAtMs = nowMs - 60L * dayMs,
                hasActiveLink = true,
            ),
            ArchiveSessionCandidate(
                sessionId = "eligible-old-archived",
                assistantId = "default",
                archivedAtMs = nowMs - 45L * dayMs,
            ),
        )

        val dryRun = previewArchiveAutoDelete(candidates, defaultPolicy, nowMs)
        assertFalse(dryRun.policyEnabled)
        assertFalse(dryRun.willExecuteAutomatically)
        assertEquals(listOf("eligible-old-archived"), dryRun.eligibleForDeletion.map { it.sessionId })
        assertTrue(selectSessionsToAutoDelete(candidates, defaultPolicy, nowMs).isEmpty())

        val protectedById = dryRun.protectedSessions.associate { it.session.sessionId to it.reason }
        assertEquals(ArchiveProtectionReason.NOT_ARCHIVED, protectedById["active-chat"])
        assertEquals(ArchiveProtectionReason.WITHIN_RETENTION_WINDOW, protectedById["recent-archived"])
        assertEquals(ArchiveProtectionReason.PINNED, protectedById["pinned-archived"])
        assertEquals(ArchiveProtectionReason.ACTIVE_LINKED, protectedById["linked-archived"])

        val enabledPolicy = defaultPolicy.copy(enabled = true)
        val executed = selectSessionsToAutoDelete(candidates, enabledPolicy, nowMs)
        assertEquals(listOf("eligible-old-archived"), executed.map { it.sessionId })
        assertNotNull(previewArchiveAutoDelete(candidates, enabledPolicy, nowMs).takeIf { it.willExecuteAutomatically })
    }

    @Test
    fun `storage cleanup preview keeps message bodies and actively referenced files untouched`() {
        val entries = listOf(
            StorageCleanupEntry("msg-1", StorageArtifactCategory.MESSAGE_BODY, sizeBytes = 4_000L),
            StorageCleanupEntry("tool-ref", StorageArtifactCategory.TOOL_PROCESS, sizeBytes = 2_000L, isReferencedByActiveContent = true),
            StorageCleanupEntry("tool-free", StorageArtifactCategory.TOOL_PROCESS, sizeBytes = 3_000L, isReferencedByActiveContent = false),
            StorageCleanupEntry("tmp-ref", StorageArtifactCategory.TEMP_ARTIFACT, sizeBytes = 1_500L, isReferencedByActiveContent = true),
            StorageCleanupEntry("tmp-free", StorageArtifactCategory.TEMP_ARTIFACT, sizeBytes = 5_000L, isReferencedByActiveContent = false),
        )

        val fullPreview = previewStorageCleanup(entries, cleanToolProcess = true, cleanTempArtifacts = true)
        assertEquals(4_000L, fullPreview.messageBodyBytes)
        assertEquals(5_000L, fullPreview.toolProcessTotalBytes)
        assertEquals(6_500L, fullPreview.tempArtifactTotalBytes)
        assertEquals(3_000L, fullPreview.toolProcessReclaimableBytes)
        assertEquals(5_000L, fullPreview.tempArtifactReclaimableBytes)
        assertEquals(3_500L, fullPreview.protectedReferencedBytes)
        assertEquals(8_000L, fullPreview.totalReclaimableBytes)
        assertEquals(listOf("tool-free", "tmp-free"), fullPreview.reclaimableEntryIds)
        assertEquals(listOf("msg-1", "tool-ref", "tmp-ref"), fullPreview.preservedEntryIds)

        val tempOnlyPreview = previewStorageCleanup(entries, cleanToolProcess = false, cleanTempArtifacts = true)
        assertEquals(0L, tempOnlyPreview.toolProcessReclaimableBytes)
        assertEquals(5_000L, tempOnlyPreview.tempArtifactReclaimableBytes)
        assertEquals(listOf("tmp-free"), tempOnlyPreview.reclaimableEntryIds)
        assertTrue("tool-free" in tempOnlyPreview.preservedEntryIds)
    }
}
