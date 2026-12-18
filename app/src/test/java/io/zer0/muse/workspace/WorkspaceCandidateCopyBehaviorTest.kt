package io.zer0.muse.workspace

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class WorkspaceCandidateCopyBehaviorTest {
    private val workspace = WorkspaceManager(ApplicationProvider.getApplicationContext<Context>())

    @Test fun copyRejectsAChangedSourceOrCancelledAuthorizationThenSavesOnceAndPreservesSource() = runTest {
        val name = "candidate-${UUID.randomUUID()}.txt"
        val copy = name.removeSuffix(".txt") + "-copy.txt"
        try {
            assertTrue(workspace.writeFile(name, "original") is WorkspaceManager.OpResult.Success)
            val original = captured(name)
            assertTrue(workspace.writeFile(name, "external") is WorkspaceManager.OpResult.Success)
            assertTrue(workspace.saveTextConflictCopy(original, copy, "draft", null) is SaveCommitOutcome.Refused)
            val changed = captured(name)
            assertTrue(workspace.saveTextConflictCopy(changed, copy, "draft", null) { false } is SaveCommitOutcome.Refused)
            assertTrue(!captured(copy).exists)
            val saved = workspace.saveTextConflictCopy(changed, copy, "draft", null)
            require(saved is SaveCommitOutcome.Saved)
            assertEquals(copy, saved.resultingSnapshot.path)
            assertTrue(workspace.saveTextConflictCopy(changed, copy, "replacement", null) is SaveCommitOutcome.Conflict)
            assertEquals(computeWorkspaceSha256Hex("draft".encodeToByteArray()), captured(copy).contentSha256)
            assertEquals(changed.contentSha256, captured(name).contentSha256)
        } finally {
            workspace.delete(name)
            workspace.delete(copy)
        }
    }

    private suspend fun captured(path: String): WorkspaceFileSnapshot {
        val preview = workspace.previewTextSave(path, sessionId = null, ownerAssistantId = "fixture")
        require(preview is PreviewSnapshotResult.Captured)
        return preview.snapshot
    }
}
