package io.zer0.muse.computenode

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.StandardCharsets

class PairedDeviceAndDiffContractTest {

    @Test
    fun `CodeChangeDiffPreview renders unified diffs only for authorized small UTF-8 files without leaking suppressed content`() {
        val secretPayload = "TOP_SECRET_API_KEY_998877"
        val oversizedPayload = "x".repeat(256)
        val binaryPayload = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x00, 0x01, 0x02)

        val inputs = listOf(
            WorkspaceFileChangeInput(
                workspaceId = "ws-a",
                relativePath = "src/NewFile.kt",
                authorized = true,
                beforeBytes = null,
                afterBytes = "package demo\nval x = 1".toByteArray(StandardCharsets.UTF_8),
            ),
            WorkspaceFileChangeInput(
                workspaceId = "ws-a",
                relativePath = "src/Main.kt",
                authorized = true,
                beforeBytes = "line1\noldLine\nline3".toByteArray(StandardCharsets.UTF_8),
                afterBytes = "line1\nnewLine\nline3".toByteArray(StandardCharsets.UTF_8),
                hasUnsavedLocalEdits = true,
            ),
            WorkspaceFileChangeInput(
                workspaceId = "ws-a",
                relativePath = "src/Deleted.kt",
                authorized = true,
                beforeBytes = "obsolete".toByteArray(StandardCharsets.UTF_8),
                afterBytes = null,
            ),
            WorkspaceFileChangeInput(
                workspaceId = "ws-a",
                relativePath = "secrets/env.txt",
                authorized = false,
                beforeBytes = null,
                afterBytes = secretPayload.toByteArray(StandardCharsets.UTF_8),
            ),
            WorkspaceFileChangeInput(
                workspaceId = "ws-a",
                relativePath = "data/large.log",
                authorized = true,
                beforeBytes = null,
                afterBytes = oversizedPayload.toByteArray(StandardCharsets.UTF_8),
            ),
            WorkspaceFileChangeInput(
                workspaceId = "ws-a",
                relativePath = "assets/icon.png",
                authorized = true,
                beforeBytes = null,
                afterBytes = binaryPayload,
            ),
            // File from a different workspace must never bleed into ws-a summary.
            WorkspaceFileChangeInput(
                workspaceId = "ws-b",
                relativePath = "other/Repo.kt",
                authorized = true,
                beforeBytes = null,
                afterBytes = "other workspace".toByteArray(StandardCharsets.UTF_8),
            ),
        )

        val summary = CodeChangeDiffPreview.buildSummary(
            workspaceId = "ws-a",
            inputs = inputs,
            maxTextDiffBytes = 128,
        )

        assertEquals("ws-a", summary.workspaceId)
        assertEquals(4, summary.addedCount)
        assertEquals(1, summary.modifiedCount)
        assertEquals(1, summary.deletedCount)
        assertEquals(3, summary.suppressedCount)
        assertEquals(6, summary.entries.size)

        val byPath = summary.entries.associateBy { it.relativePath }
        assertFalse("other/Repo.kt" in byPath)

        val modified = byPath["src/Main.kt"] as? FileDiffPreviewEntry.UnifiedTextDiff
            ?: error("Expected UnifiedTextDiff for src/Main.kt")
        assertEquals(1, modified.addedLines)
        assertEquals(1, modified.removedLines)
        assertTrue(modified.hasUnsavedLocalEdits)
        assertTrue(modified.unifiedDiff.contains("--- a/src/Main.kt"))
        assertTrue(modified.unifiedDiff.contains("+++ b/src/Main.kt"))
        assertTrue(modified.unifiedDiff.contains("-oldLine"))
        assertTrue(modified.unifiedDiff.contains("+newLine"))

        val added = byPath["src/NewFile.kt"] as? FileDiffPreviewEntry.UnifiedTextDiff
            ?: error("Expected UnifiedTextDiff for src/NewFile.kt")
        assertEquals(CodeChangeKind.ADDED, added.changeKind)
        assertTrue(added.unifiedDiff.contains("--- /dev/null"))
        assertEquals(2, added.addedLines)

        val deleted = byPath["src/Deleted.kt"] as? FileDiffPreviewEntry.UnifiedTextDiff
            ?: error("Expected UnifiedTextDiff for src/Deleted.kt")
        assertEquals(CodeChangeKind.DELETED, deleted.changeKind)
        assertTrue(deleted.unifiedDiff.contains("+++ /dev/null"))
        assertEquals(1, deleted.removedLines)

        val unauth = byPath["secrets/env.txt"] as? FileDiffPreviewEntry.SummaryOnly
            ?: error("Expected SummaryOnly for secrets/env.txt")
        assertEquals(DiffSuppressionReason.UNAUTHORIZED_OR_REVOKED, unauth.suppressionReason)
        assertFalse(unauth.summaryText.contains(secretPayload))

        val oversized = byPath["data/large.log"] as? FileDiffPreviewEntry.SummaryOnly
            ?: error("Expected SummaryOnly for data/large.log")
        assertEquals(DiffSuppressionReason.OVERSIZED_FILE, oversized.suppressionReason)
        assertFalse(oversized.summaryText.contains("xxxxxxxx"))

        val binary = byPath["assets/icon.png"] as? FileDiffPreviewEntry.SummaryOnly
            ?: error("Expected SummaryOnly for assets/icon.png")
        assertEquals(DiffSuppressionReason.BINARY_CONTENT, binary.suppressionReason)
    }

    @Test
    fun `PairedDeviceSyncCoordinator degrades cleanly offline syncs only missing delta and revokes old node receipts`() {
        val coordinator = PairedDeviceSyncCoordinator()
        coordinator.pairNode("pc-1", nowEpochMs = 1_000L)

        val initialSync = coordinator.reconnectAndSyncDelta(
            nodeId = "pc-1",
            remoteCatalog = listOf(
                RemoteSyncItem("item-1", sequence = 1L, digest = "h1"),
                RemoteSyncItem("item-2", sequence = 2L, digest = "h2"),
            ),
            nowEpochMs = 1_100L,
        )
        assertTrue(initialSync.accepted)
        assertEquals(listOf("item-1", "item-2"), initialSync.itemsToApply.map { it.itemId })

        // Go offline: phone-local features stay usable and last confirmed state is preserved.
        coordinator.markOffline()
        val offlineAvail = coordinator.localAvailability()
        assertTrue(offlineAvail.phoneLocalChatAvailable)
        assertTrue(offlineAvail.phoneLocalFilesAvailable)
        assertFalse(offlineAvail.remoteExecutionAvailable)
        assertNotNull(offlineAvail.remotePauseReason)

        val lastConfirmed = coordinator.lastConfirmedRemoteState()
        assertNotNull(lastConfirmed)
        assertEquals(2L, lastConfirmed?.lastConfirmedSequence)
        assertTrue(lastConfirmed?.staleOfflineNotice == true)

        // Reconnect: sync only missing item-3, skip duplicate item-1, ignore stale tombstone for item-1,
        // and apply newer tombstone for item-2 clearing it from cache.
        val delta = coordinator.reconnectAndSyncDelta(
            nodeId = "pc-1",
            remoteCatalog = listOf(
                RemoteSyncItem("item-1", sequence = 1L, digest = "h1"),
                RemoteSyncItem("item-1", sequence = 0L, digest = "stale", operation = SyncItemOperation.TOMBSTONE),
                RemoteSyncItem("item-2", sequence = 3L, digest = "del-2", operation = SyncItemOperation.TOMBSTONE),
                RemoteSyncItem("item-3", sequence = 4L, digest = "h3"),
            ),
            nowEpochMs = 2_000L,
        )
        assertTrue(delta.accepted)
        assertEquals(listOf("item-2", "item-3"), delta.itemsToApply.map { it.itemId })
        assertEquals(listOf("item-1"), delta.skippedAlreadyPresentIds)
        assertEquals(listOf("item-1"), delta.ignoredStaleIds)
        assertEquals(listOf("item-2"), delta.clearedRevokedCacheIds)
        assertEquals(setOf("item-1", "item-3"), coordinator.cachedRemoteItemIds())
        assertEquals(false, coordinator.lastConfirmedRemoteState()?.staleOfflineNotice)

        // Switching to pc-2 revokes pc-1 receipts immediately.
        assertTrue(coordinator.acceptReceipt("pc-1", "rcpt-1") is NodeReceiptDecision.Accepted)
        coordinator.pairNode("pc-2", nowEpochMs = 3_000L)
        assertTrue(coordinator.acceptReceipt("pc-1", "rcpt-stale") is NodeReceiptDecision.RejectedRevokedNode)
        assertTrue(coordinator.acceptReceipt("pc-2", "rcpt-fresh") is NodeReceiptDecision.Accepted)

        // Unpairing pc-2 also revokes its receipts while phone-local features stay available.
        coordinator.unpair("pc-2")
        assertTrue(coordinator.acceptReceipt("pc-2", "rcpt-after-unpair") is NodeReceiptDecision.RejectedRevokedNode)
        val afterUnpair = coordinator.localAvailability()
        assertTrue(afterUnpair.phoneLocalChatAvailable)
        assertFalse(afterUnpair.remoteExecutionAvailable)
    }

    @Test
    fun `version compatibility check surfaces affected capabilities while keeping compatible ones usable`() {
        val parsed = SemanticVersion.parse("v2.7.29-beta")
        assertEquals(SemanticVersion(2, 7, 29), parsed)
        assertEquals(null, SemanticVersion.parse("invalid-ver"))

        val report = PairedDeviceVersionCompatibility.evaluate(
            appVersion = SemanticVersion(2, 7, 29),
            nodeVersion = SemanticVersion(1, 2, 0),
        )

        assertTrue(PairedCapability.MATERIAL_SYNC in report.usableCapabilities)
        assertTrue(PairedCapability.TERMINAL_EXEC in report.usableCapabilities)
        assertTrue(PairedCapability.REMOTE_FILE_DIFF in report.usableCapabilities)
        assertTrue(PairedCapability.WORKSPACE_GIT in report.usableCapabilities)

        assertTrue(PairedCapability.ACP_EXTERNAL_AGENT in report.affectedCapabilities)
        assertTrue(PairedCapability.WINDOW_AUTOMATION in report.affectedCapabilities)

        val byCap = report.entries.associateBy { it.capability }
        assertEquals(CapabilityCompatStatus.NODE_UPGRADE_REQUIRED, byCap[PairedCapability.ACP_EXTERNAL_AGENT]?.status)
        assertEquals(CapabilityCompatStatus.INCOMPATIBLE_BOTH, byCap[PairedCapability.WINDOW_AUTOMATION]?.status)
    }

    @Test
    fun `TerminalProposalCoordinator isolates same-named manual terminals and blocks direct assistant execution`() {
        val coordinator = TerminalProposalCoordinator()
        coordinator.registerTerminal(TerminalInstance("term-manual-1", "Build Shell", TerminalOwnerKind.USER_MANUAL))
        coordinator.registerTerminal(TerminalInstance("term-manual-2", "Build Shell", TerminalOwnerKind.USER_MANUAL))
        coordinator.registerTerminal(TerminalInstance("term-agent-1", "Build Shell", TerminalOwnerKind.ASSISTANT_MANAGED))

        // Proposal routed to term-manual-1 queues only there and never auto-executes.
        val proposed = coordinator.proposeCommandForManualTerminal(
            proposalId = "prop-1",
            targetTerminalId = "term-manual-1",
            command = "git status",
            source = CommandProposalSource.ASSISTANT_SUGGESTION,
        )
        val queued = (proposed as? TerminalProposalOutcome.QueuedForConfirmation)?.proposal
            ?: error("Expected QueuedForConfirmation outcome")
        assertEquals(CommandProposalStatus.PENDING_USER_CONFIRMATION, queued.status)
        assertFalse(queued.autoExecuted)

        assertEquals(1, coordinator.proposalsFor("term-manual-1").size)
        assertTrue(coordinator.proposalsFor("term-manual-2").isEmpty())
        assertTrue(coordinator.executedCommandsFor("term-manual-1").isEmpty())

        // Assistant cannot directly execute commands inside a user manual terminal.
        val crossBoundary = coordinator.executeAssistantCommand("term-manual-1", "rm -rf build")
        assertTrue(crossBoundary is TerminalProposalOutcome.RejectedCrossBoundary)
        assertTrue(coordinator.executedCommandsFor("term-manual-1").isEmpty())

        // Assistant can execute inside its own assistant-managed terminal.
        val agentExec = coordinator.executeAssistantCommand("term-agent-1", "echo ok")
        assertTrue(agentExec is TerminalProposalOutcome.AssistantCommandExecuted)
        assertEquals(listOf("echo ok"), coordinator.executedCommandsFor("term-agent-1"))

        // Explicit user confirmation executes the queued proposal only on term-manual-1.
        val confirmed = coordinator.confirmAndExecuteProposal("term-manual-1", "prop-1")
        assertEquals(CommandProposalStatus.EXECUTED_BY_USER, confirmed?.status)
        assertEquals(listOf("git status"), coordinator.executedCommandsFor("term-manual-1"))
        assertTrue(coordinator.executedCommandsFor("term-manual-2").isEmpty())
    }
}
