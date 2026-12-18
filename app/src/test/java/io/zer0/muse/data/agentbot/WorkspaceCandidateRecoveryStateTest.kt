package io.zer0.muse.data.agentbot

import io.zer0.common.Hashing
import io.zer0.muse.workspace.WorkspaceFileSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WorkspaceCandidateRecoveryStateTest {
    @get:Rule val temp = TemporaryFolder()
    private val task = BotTaskEntity("task", "assistant", "session", resourceScope = "report.txt", permissionScopeId = "permission")
    private val run = TaskRunEntity("run", "task", taskRevision = task.revision)
    private val owner = WorkspaceCandidateOwner("task", "assistant", "session", "run", task.revision, "report.txt", "permission")
    private val original = WorkspaceFileSnapshot(
        "mount", "docs/report.txt", "v1", Hashing.sha256Hex("before".encodeToByteArray()), 6, "assistant", "local",
    )

    @Test fun ownershipRejectsTaskAssistantSessionRevisionPermissionAndRunChanges() {
        assertTrue(owner.matches(task, run))
        assertFalse(owner.matches(task.copy(taskId = "other"), run))
        assertFalse(owner.matches(task.copy(originSessionId = "elsewhere"), run))
        assertFalse(owner.matches(task.copy(botId = "other"), run))
        assertFalse(owner.matches(task.copy(revision = task.revision + 1), run))
        assertFalse(owner.matches(task.copy(permissionScopeId = "revoked"), run))
        assertFalse(owner.matches(task.copy(resourceScope = "other.txt"), run))
        assertFalse(owner.matches(task, run.copy(runId = "later")))
    }

    @Test fun conflictsAndUncertainCopiesSurviveStoreReopenWithoutAllowingDuplicateCopy() {
        val dir = temp.newFolder()
        val store = StagedArtifactStore(dir)
        val stagedId = store.stage(
            StagedArtifactStore.Candidate(
                "docs/report.txt", "draft", StagedArtifactStore.hashSnapshot("before"), task.revision,
                sourceRunId = "run", hasBaseSnapshot = true, baseContent = "before", workspaceVersion = original,
            ),
        )
        val candidate = requireNotNull(store.read(stagedId))
        val actual = original.copy(versionToken = "outside")
        val conflict = WorkspaceCandidateReceipt(owner, WorkspaceCandidateSaveState.Conflict(actual))
        requireNotNull(store.recordWorkspaceReceipt(stagedId, candidate, conflict))
        val reopened = StagedArtifactStore(dir)
        val opened = requireNotNull(reopened.read(stagedId))
        assertEquals(actual, opened.workspaceReceipt?.state?.copySource())
        val copy = WorkspaceFileSnapshot.missing("mount", workspaceCandidateCopyPath(original.path, stagedId), "assistant", "local")
        val pending = conflict.copy(state = WorkspaceCandidateSaveState.CheckRequired(copy, copy = true))
        assertNull(reopened.recordWorkspaceReceipt(stagedId, candidate, pending))
        requireNotNull(reopened.recordWorkspaceReceipt(stagedId, opened, pending))
        val resumed = requireNotNull(StagedArtifactStore(dir).read(stagedId))
        assertEquals(pending, resumed.workspaceReceipt)
        assertNull(resumed.workspaceReceipt?.state?.copySource())
    }

    @Test fun mismatchedTargetOrMissingOwnerCannotBeReopenedAsAnApprovedWrite() {
        val store = StagedArtifactStore(temp.newFolder())
        val candidate = StagedArtifactStore.Candidate(
            original.path, "draft", StagedArtifactStore.hashSnapshot("before"), task.revision,
            sourceRunId = run.runId, hasBaseSnapshot = true, baseContent = "before", workspaceVersion = original,
        )
        assertNull(store.read(store.stage(candidate.copy(targetRef = "other.txt"))))
        assertNull(store.read(store.stage(candidate.copy(workspaceVersion = original.copy(ownerAssistantId = null)))))
    }

    @Test fun copyNameIsStableDistinctAndStaysInOriginalParent() {
        val target = "tree:/dir/notes.txt"
        val first = workspaceCandidateCopyPath(target, "cand-100")
        assertEquals(first, workspaceCandidateCopyPath(target, "cand-100"))
        assertNotEquals(first, workspaceCandidateCopyPath(target, "cand-101"))
        assertNotEquals(target, first)
        assertEquals("tree:/dir", first.substringBeforeLast('/'))
        assertTrue(first.endsWith(".txt"))
    }

    @Test
    fun completedFileKeepsItsOriginalTaskChoiceAndOnlyVerifiedWritesReportThePhone() {
        val selected = TaskDeviceChoice("node:work", "Studio")
        val pending = WorkspaceCandidateReceipt(
            owner, WorkspaceCandidateSaveState.CheckRequired(original, copy = false), selected, 2,
        )
        val encoded = io.zer0.common.AppJson.encodeToString(WorkspaceCandidateReceipt.serializer(), pending)
        val restored = io.zer0.common.AppJson.decodeFromString(WorkspaceCandidateReceipt.serializer(), encoded)
        assertEquals(2, restored.attempt)
        assertEquals("run", restored.owner.runId)
        assertEquals(selected, restored.selectedDevice)
        assertNull(restored.actualDevice)
        assertNull(restored.copy(state = WorkspaceCandidateSaveState.Located(original)).actualDevice)
        assertNull(restored.copy(state = WorkspaceCandidateSaveState.Refused).actualDevice)
        val saved = restored.copy(state = WorkspaceCandidateSaveState.Verified(original, copy = false))
        assertEquals(TaskDeviceChoice.phone, saved.actualDevice)
        assertEquals(selected, saved.selectedDevice)
    }
}
