package io.zer0.muse.ui.artifact

import io.zer0.muse.R
import io.zer0.muse.data.artifact.WorkspaceDeliveryHistoryVersion
import io.zer0.muse.data.artifact.WorkspaceDeliveryRecord
import io.zer0.muse.data.artifact.WorkspaceDeliveryReview
import io.zer0.muse.data.artifact.WorkspaceDeliveryUnverifiedKind
import io.zer0.muse.workspace.WorkspaceHistoryPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkspaceDeliveryStatusTest {
    private val record = WorkspaceDeliveryRecord(
        artifactId = "card",
        sessionId = "session",
        messageId = "message",
        sourceHost = "local",
        mountId = "main",
        relativePath = "notes/report.txt",
        fileName = "report.txt",
        mimeType = "text/plain",
        digestSha256 = "a".repeat(64),
        sizeBytes = 7L,
        step = "txt",
        deliveredAtEpochMs = 1L,
    )
    private val history = WorkspaceDeliveryHistoryVersion("revision-1", WorkspaceHistoryPoint.AFTER)

    @Test
    fun verifiedDeliveryNeedsNoIssueMessageOrRelinkNotice() {
        val review = WorkspaceDeliveryReview.Verified(record)
        assertNull(workspaceDeliveryMessageRes(review))
        assertTrue(workspaceDeliveryAllowsRelink(review))
        assertFalse(workspaceDeliveryHistoryAvailable(review))
    }

    @Test
    fun changedFileShowsSameSizeAndLengthSpecificMessages() {
        val sameSize = WorkspaceDeliveryReview.Changed(record, sameSize = true, actualSizeBytes = 7L, historyVersion = history)
        val resized = WorkspaceDeliveryReview.Changed(record, sameSize = false, actualSizeBytes = 9L, historyVersion = null)

        assertEquals(R.string.artifact_delivery_changed_same_size, workspaceDeliveryMessageRes(sameSize))
        assertEquals(R.string.artifact_delivery_changed, workspaceDeliveryMessageRes(resized))
        assertTrue(workspaceDeliveryAllowsRelink(sameSize))
        assertTrue(workspaceDeliveryHistoryAvailable(sameSize))
        assertFalse(workspaceDeliveryHistoryAvailable(resized))
    }

    @Test
    fun missingAndRevokedFilesAreDistinctAndRevocationStopsRelink() {
        val missing = WorkspaceDeliveryReview.Missing(record, history)
        val revoked = WorkspaceDeliveryReview.PermissionRevoked(record, "目录读取授权已撤回")

        assertEquals(R.string.artifact_delivery_missing, workspaceDeliveryMessageRes(missing))
        assertTrue(workspaceDeliveryAllowsRelink(missing))
        assertTrue(workspaceDeliveryHistoryAvailable(missing))
        assertEquals(R.string.artifact_delivery_revoked, workspaceDeliveryMessageRes(revoked))
        assertFalse(workspaceDeliveryAllowsRelink(revoked))
        assertFalse(workspaceDeliveryHistoryAvailable(revoked))
    }

    @Test
    fun unverifiedKindsExplainPendingMoveAndMissingDigest() {
        val pending = WorkspaceDeliveryReview.Unverified(record, WorkspaceDeliveryUnverifiedKind.PENDING_MOVE, "moving")
        val legacy = WorkspaceDeliveryReview.Unverified(record, WorkspaceDeliveryUnverifiedKind.LEGACY, "no digest")
        val oversized = WorkspaceDeliveryReview.Unverified(record, WorkspaceDeliveryUnverifiedKind.OVERSIZED, "too large")

        assertEquals(R.string.artifact_delivery_pending_move, workspaceDeliveryMessageRes(pending))
        assertEquals(R.string.artifact_delivery_unverified, workspaceDeliveryMessageRes(legacy))
        assertEquals(R.string.artifact_delivery_unverified, workspaceDeliveryMessageRes(oversized))
    }
}
