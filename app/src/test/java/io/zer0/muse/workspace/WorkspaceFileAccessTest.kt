package io.zer0.muse.workspace

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkspaceFileAccessTest {
    private val version = WorkspaceFileVersion(
        mountId = "main",
        mountCreatedAt = 3L,
        path = "report.pdf",
        name = "report.pdf",
        mimeType = "application/pdf",
        bytes = 12L,
        modifiedAt = 4L,
        identity = "source",
        sha256 = "content",
    )
    private val access = WorkspaceFileAccess("decision", version, 10L, 50L, "one-session")

    @Test
    fun permitsOnlyTheConfirmedFileVersion() {
        assertTrue(access.permits(version, 10L))
        assertFalse(access.permits(version.copy(path = "other/report.pdf"), 15L))
        assertFalse(access.permits(version.copy(mountId = "another"), 15L))
        assertFalse(access.permits(version.copy(mountCreatedAt = 30L), 15L))
        assertFalse(access.permits(version.copy(identity = "replacement"), 15L))
        assertFalse(access.permits(version.copy(sha256 = "different bytes"), 15L))
    }

    @Test
    fun deniesAnExpiredRevokedOrUnapprovedFile() {
        assertTrue(access.permits(version, 49L))
        assertEquals(WorkspaceFileAccessState.EXPIRED, access.stateAt(50L))
        assertFalse(access.permits(version, 50L))
        assertFalse(access.permits(version, 9L))
        val revoked = access.copy(revokedAt = 12L)
        assertEquals(WorkspaceFileAccessState.REVOKED, revoked.stateAt(13L))
        assertFalse(revoked.permits(version, 13L))
        val denied = access.copy(sessionId = null, expiresAt = null)
        assertEquals(WorkspaceFileAccessState.DENIED, denied.stateAt(13L))
        assertFalse(denied.permits(version, 13L))
    }
}
