package io.zer0.muse.workspace

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

class WorkspaceConfirmedSaveTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun localConfirmationRejectsExternalVersionThenVerifiesAnUnchangedSave() {
        val dir = temp.newFolder()
        val file = dir.resolve("note.txt").apply { writeText("original") }
        val fs = LocalWorkspaceFs(dir)
        val target = WorkspaceFileSnapshot.missing("mount", "note.txt", null, "local")
        val coordinator = WorkspaceSaveConflictCoordinator(
            WorkspaceTextSaveStorage(
                target,
                read = { fs.readConfirmedText(target.path, 1024) {} },
                write = { bytes, replace, guard -> fs.writeConfirmedText(target.path, bytes, replace, {}, guard) },
                checkPermission = {},
            ),
        )
        val expected = capture(coordinator, target)
        file.writeText("from another editor")
        val stale = coordinator.commitSave(expected, "my draft".encodeToByteArray())
        assertTrue(stale is SaveCommitOutcome.Conflict)
        assertEquals("from another editor", file.readText())

        val saved = coordinator.commitSave(capture(coordinator, target), "my draft".encodeToByteArray())
        require(saved is SaveCommitOutcome.Saved)
        assertEquals("my draft", file.readText())
        assertEquals(computeWorkspaceSha256Hex("my draft".encodeToByteArray()), saved.verifiedDigest)
    }

    @Test fun localReplacementWithIdenticalBytesStillChangesTheVersion() {
        val dir = temp.newFolder()
        val file = dir.resolve("note.txt").apply { writeText("same bytes") }
        val fs = LocalWorkspaceFs(dir)
        val target = WorkspaceFileSnapshot.missing("mount", "note.txt", null, "local")
        val coordinator = WorkspaceSaveConflictCoordinator(
            WorkspaceTextSaveStorage(
                target,
                read = { fs.readConfirmedText(target.path, 1024) {} },
                write = { bytes, replace, guard -> fs.writeConfirmedText(target.path, bytes, replace, {}, guard) },
                checkPermission = {},
            ),
        )
        val expected = capture(coordinator, target)
        val replacement = dir.resolve("other.txt").apply { writeText("same bytes") }
        java.nio.file.Files.move(replacement.toPath(), file.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        val outcome = coordinator.commitSave(expected, "draft".encodeToByteArray())
        require(outcome is SaveCommitOutcome.Conflict)
        assertEquals(expected.contentSha256, outcome.actualSnapshot.contentSha256)
        assertEquals("same bytes", file.readText())
    }

    @Test fun safRechecksVersionAndPermissionAfterStaging() {
        val backend = FakeBackend()
        val fs = SafWriteCoordinator(backend)
        val target = WorkspaceFileSnapshot.missing("grant", "note.txt", null, "local")
        var permitted = true
        val coordinator = WorkspaceSaveConflictCoordinator(
            WorkspaceTextSaveStorage(
                target,
                read = { backend.files[target.path]?.let { WorkspaceTextRead("uri", it) } },
                write = { bytes, replace, guard -> fs.writeConfirmedText(target.path, bytes, replace, guard) },
                checkPermission = { if (!permitted) throw SecurityException("test grant revoked") },
            ),
        )
        val missing = capture(coordinator, target)
        backend.afterStaging = { backend.files[target.path] = "external".encodeToByteArray() }
        assertTrue(coordinator.commitSave(missing, byteArrayOf(1)) is SaveCommitOutcome.Conflict)
        assertEquals(0, backend.published)
        assertArrayEquals("external".encodeToByteArray(), backend.files[target.path])
        assertEquals(setOf(target.path), backend.files.keys)

        backend.files.clear()
        backend.afterStaging = { permitted = false }
        assertTrue(coordinator.commitSave(missing, byteArrayOf(1)) is SaveCommitOutcome.PermissionRevoked)
        assertTrue(backend.files.isEmpty())

        permitted = true
        backend.afterStaging = {}
        assertTrue(coordinator.commitSave(missing, byteArrayOf(2)) is SaveCommitOutcome.Saved)
        val safReplacement = coordinator.commitSave(capture(coordinator, target), byteArrayOf(3))
        require(safReplacement is SaveCommitOutcome.Refused)
        assertTrue(safReplacement.canSaveCopy)
        assertEquals(1, backend.published)
        assertArrayEquals(byteArrayOf(2), backend.files[target.path])
    }

    @Test fun failedReadbackRequiresReadOnlyCheck() {
        val target = WorkspaceFileSnapshot.missing("grant", "note.txt", null, "local")
        var contents: ByteArray? = null
        var writes = 0
        val coordinator = WorkspaceSaveConflictCoordinator(
            WorkspaceTextSaveStorage(
                target, read = { contents?.let { WorkspaceTextRead("id", it) } },
                write = { _, _, guard ->
                    guard()
                    writes++
                    contents = "different".encodeToByteArray()
                    1L
                },
                checkPermission = {},
            ),
        )
        val attempt = byteArrayOf(1)
        assertTrue(coordinator.commitSave(capture(coordinator, target), attempt) is SaveCommitOutcome.UnknownStatus)
        assertTrue(coordinator.checkOnlyAfterUnknown(target, attempt) is PostUnknownCheckResult.Diverged)
        assertEquals(1, writes)
    }

    private fun capture(
        coordinator: WorkspaceSaveConflictCoordinator, target: WorkspaceFileSnapshot,
    ): WorkspaceFileSnapshot {
        val preview = coordinator.capturePreviewSnapshot(target.resourceId, target.path, null, "local")
        require(preview is PreviewSnapshotResult.Captured)
        return preview.snapshot
    }

    private class FakeBackend : SafWriteBackend {
        val files = linkedMapOf<String, ByteArray>()
        var afterStaging: () -> Unit = {}
        var published = 0

        override fun openRead(documentId: String) = ByteArrayInputStream(files.getValue(documentId))
        override fun openWrite(documentId: String, mode: String) = object : ByteArrayOutputStream() {
            override fun close() {
                files[documentId] = toByteArray()
                afterStaging()
            }
        }
        override fun createDocument(name: String): String {
            files[name] = byteArrayOf()
            return name
        }
        override fun find(name: String): String? = name.takeIf(files::containsKey)
        override fun delete(documentId: String): Boolean = files.remove(documentId) != null
        override fun publish(stagingId: String, targetName: String): SafWriteBackend.PublishResult = error("Unsafe publish")
        override fun publishNew(stagingId: String, targetName: String): SafWriteBackend.PublishResult {
            check(targetName !in files)
            files[targetName] = files.getValue(stagingId)
            files.remove(stagingId)
            published++
            return SafWriteBackend.PublishResult.Published(targetName)
        }
    }
}
