package io.zer0.muse.data.artifact

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.zer0.common.Hashing
import io.zer0.muse.workspace.WorkspaceFileAccess
import io.zer0.muse.workspace.WorkspaceFileGrantState
import io.zer0.muse.workspace.WorkspaceFileVersion
import io.zer0.muse.workspace.WorkspaceManager
import io.zer0.muse.workspace.WorkspaceMount
import io.zer0.muse.workspace.WorkspaceSessionBindingStore
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class WorkspaceDeliveryReviewTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val workspace = WorkspaceManager(context)
    private val sessionId = "delivery-session"
    private val path = "delivery/report.txt"
    private val delivered = "draft-A".encodeToByteArray()
    private val replacement = "draft-B".encodeToByteArray()

    private fun artifact(reference: WorkspaceFileArtifact) = ArtifactEntity(
        id = "card",
        sessionId = sessionId,
        messageId = "message",
        title = "Report",
        type = WORKSPACE_FILE_ARTIFACT_TYPE,
        content = reference.encode(),
        language = "txt",
    )

    private fun reference(bytes: ByteArray) = WorkspaceFileArtifact(
        path = path,
        fileName = "report.txt",
        mimeType = "text/plain",
        sizeBytes = bytes.size.toLong(),
        contentSha256 = Hashing.sha256Hex(bytes),
    )

    @Test
    fun sameSizeReplacementAtSamePathIsReportedAsChangedNotVerified() = runTest {
        assertEquals(WorkspaceManager.OpResult.Success, workspace.writeFile(path, delivered.decodeToString()))
        val file = reference(delivered)
        val card = artifact(file)
        val verified = reviewWorkspaceDelivery(workspace, card, file)
        assertTrue(verified is WorkspaceDeliveryReview.Verified)
        assertEquals(workspaceDeliveryRecord(card, file), verified.record)

        // 同名等长改写：大小不变，内容摘要不同，不能当成同一交付版本
        File(workspace.rootDir, path).writeBytes(replacement)
        val changed = reviewWorkspaceDelivery(workspace, card, file) as? WorkspaceDeliveryReview.Changed
            ?: error("同名等长替换应报告为内容变化")
        assertTrue(changed.sameSize)
        assertEquals(replacement.size.toLong(), changed.actualSizeBytes)
        assertEquals(Hashing.sha256Hex(delivered), changed.record.digestSha256)
        val replacementVersion = Hashing.sha256Hex(replacement) + ":" + replacement.size
        assertTrue(changed.record.versionKey != replacementVersion)

        // 写回交付内容后重新核对通过
        File(workspace.rootDir, path).writeBytes(delivered)
        assertTrue(reviewWorkspaceDelivery(workspace, card, file) is WorkspaceDeliveryReview.Verified)
    }

    @Test
    fun missingFileAndRevokedSessionScopeAreReportedExplicitly() = runTest {
        assertEquals(WorkspaceManager.OpResult.Success, workspace.writeFile(path, delivered.decodeToString()))
        val file = reference(delivered)
        val card = artifact(file)

        assertTrue(workspace.replaceSessionMountScope(sessionId, emptySet()))
        assertTrue(reviewWorkspaceDelivery(workspace, card, file) is WorkspaceDeliveryReview.PermissionRevoked)

        assertTrue(workspace.replaceSessionMountScope(sessionId, setOf(WorkspaceMount.MAIN_ID)))
        assertTrue(reviewWorkspaceDelivery(workspace, card, file) is WorkspaceDeliveryReview.Verified)

        assertTrue(File(workspace.rootDir, path).delete())
        assertTrue(reviewWorkspaceDelivery(workspace, card, file) is WorkspaceDeliveryReview.Missing)
    }

    @Test
    fun revokedOrExpiredSingleFileGrantIsDistinctFromMissingWithoutReading() = runTest {
        assertEquals(WorkspaceManager.OpResult.Success, workspace.writeFile(path, delivered.decodeToString()))
        val file = reference(delivered)
        val card = artifact(file)
        val store = WorkspaceSessionBindingStore(context)
        assertTrue(store.prepareFileGrantSession(sessionId))
        val now = System.currentTimeMillis()
        val version = WorkspaceFileVersion(
            mountId = WorkspaceMount.MAIN_ID,
            mountCreatedAt = 0L,
            path = path,
            name = "report.txt",
            mimeType = "text/plain",
            bytes = delivered.size.toLong(),
            modifiedAt = now,
            identity = "grant-fixture",
            sha256 = Hashing.sha256Hex(delivered),
        )
        store.recordFileAccess(
            WorkspaceFileAccess(
                id = "grant-1",
                file = version,
                createdAt = now,
                expiresAt = now + WorkspaceFileAccess.HOUR_MS,
                sessionId = sessionId,
            ),
        )
        assertEquals(WorkspaceFileGrantState.ACTIVE, workspace.workspaceFileGrantState(sessionId, path))
        assertEquals(WorkspaceFileGrantState.REVOKED, workspace.workspaceFileGrantState(sessionId, "other.txt"))

        // 授权被撤回：报告权限撤回，不归为原件丢失
        store.revokeFileAccess("grant-1", now + 1L)
        assertTrue(reviewWorkspaceDelivery(workspace, card, file) is WorkspaceDeliveryReview.PermissionRevoked)
        assertEquals(WorkspaceFileGrantState.REVOKED, workspace.workspaceFileGrantState(sessionId, path))
        // 原件被删除时，授权仍是撤回状态，依然不会读文件
        assertTrue(File(workspace.rootDir, path).delete())
        assertTrue(reviewWorkspaceDelivery(workspace, card, file) is WorkspaceDeliveryReview.PermissionRevoked)
    }
}
