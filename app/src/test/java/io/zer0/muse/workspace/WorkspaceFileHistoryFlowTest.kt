package io.zer0.muse.workspace

import io.zer0.common.Logger
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class WorkspaceFileHistoryFlowTest {
    @get:Rule val files = TemporaryFolder()
    private val owner = WorkspaceHistoryOwner("session-1", "assistant-1")
    private val otherOwner = WorkspaceHistoryOwner("session-2", "assistant-2")

    @Test
    fun twoVerifiedEditsSurviveReopenAndRestoreMakesAnotherRevision() {
        val fixture = Fixture(historyFile())
        fixture.save("second")
        fixture.save("third")

        val reopened = WorkspaceFileHistory(fixture.ledger)
        val history = reopened.list(fixture.resource, fixture.path)
        assertEquals(listOf("third", "second"), history.map { it.after })
        assertEquals(listOf("second", "first"), history.map { it.before })
        assertTrue(history.all { it.owner == owner })
        assertTrue(history.first().editDiff().unifiedText.contains("+third"))

        val wanted = history.last()
        val preview = fixture.preview(wanted, history.first(), WorkspaceHistoryPoint.BEFORE)
        assertTrue(preview.canRestore)
        assertTrue(preview.diff.unifiedText.contains("+first"))
        assertTrue(fixture.restore(preview, wanted) is SaveCommitOutcome.Saved)
        val restored = reopened.list(fixture.resource, fixture.path).first()
        assertEquals(wanted.id, restored.restoredFrom)
        assertEquals("first", restored.after)
        assertEquals("first", fixture.current())
    }

    @Test
    fun sameTextExternalReplacementAndDeletionAllowOnlyACopy() {
        val fixture = Fixture(historyFile())
        fixture.save("second")
        val recent = fixture.revisions().first()

        fixture.replaceExternally("second")
        val changed = fixture.preview(recent, recent, WorkspaceHistoryPoint.BEFORE)
        assertEquals(WorkspaceHistoryState.CHANGED, changed.state)
        assertFalse(changed.canRestore)
        assertTrue(changed.canSaveCopy)
        assertTrue(fixture.restore(changed, recent) is SaveCommitOutcome.Refused)
        assertEquals("second", fixture.current())

        fixture.replaceExternally(null)
        val missing = fixture.preview(recent, recent, WorkspaceHistoryPoint.BEFORE)
        assertEquals(WorkspaceHistoryState.MISSING, missing.state)
        assertTrue(missing.canSaveCopy)
        assertTrue(missing.diff.unifiedText.contains("+first"))
        assertTrue(fixture.restore(missing, recent) is SaveCommitOutcome.Refused)
        assertNull(fixture.current())
        assertEquals(1, fixture.writes)
    }

    @Test
    fun copyAfterDeletionDoesNotRecreateOriginalOrReplaceASameNameCopy() {
        val ledger = historyFile()
        val workspace = files.newFolder()
        val original = Fixture(ledger, directory = workspace)
        original.save("second")
        val revision = original.revisions().single()
        original.replaceExternally(null)
        val plan = original.preview(revision, revision, WorkspaceHistoryPoint.BEFORE)
        assertTrue(plan.canSaveCopy)

        val destination = Fixture(ledger, path = "notes-recovered.txt", directory = workspace)
        destination.replaceExternally(null)
        val saved = destination.saveCopy(checkNotNull(revision.content(plan.point)))
        assertTrue(saved is SaveCommitOutcome.Saved)
        assertNull(original.current())
        assertEquals("first", destination.current())
        assertTrue(destination.saveCopy("second click") is SaveCommitOutcome.Conflict)
        assertEquals(1, destination.writes)
        assertEquals("first", destination.current())
        assertTrue(destination.revisions().isEmpty())
    }

    @Test
    fun permissionRevocationAndAnotherWorkspaceCannotRestoreOrBorrowHistory() {
        val ledger = historyFile()
        val a = Fixture(ledger)
        val b = Fixture(ledger, resource = "workspace-two")
        a.save("second")
        b.save("other workspace", otherOwner)
        val revised = a.revisions().single()
        val preview = a.preview(revised, revised, WorkspaceHistoryPoint.BEFORE)
        a.permitted = false

        assertTrue(a.restore(preview, revised) is SaveCommitOutcome.Refused)
        assertEquals("second", a.current())
        assertEquals("other workspace", b.current())
        assertEquals(otherOwner, b.revisions().single().owner)
        val forgedPath = preview.copy(path = "other.txt")
        assertFalse(forgedPath.matchesCurrent(preview))
        val wrongMount = preview.copy(expected = preview.expected?.copy(resourceId = b.resource))
        assertFalse(wrongMount.matchesCurrent(preview))
    }

    @Test
    fun readOnlyPreviewStillShowsTheDiffWithoutEitherWriteAction() {
        val fixture = Fixture(historyFile())
        fixture.save("second")
        val revised = fixture.revisions().single()
        val preview = fixture.preview(revised, revised, WorkspaceHistoryPoint.BEFORE, writable = false)
        assertEquals(WorkspaceHistoryState.CURRENT, preview.state)
        assertTrue(preview.diff.hasChanges)
        assertFalse(preview.canRestore)
        assertFalse(preview.canSaveCopy)
        assertTrue(fixture.restore(preview, revised) is SaveCommitOutcome.Refused)
        assertEquals(1, fixture.writes)
    }

    @Test
    fun repeatedConfirmationAndEditsAfterPreviewCannotOverwrite() {
        val fixture = Fixture(historyFile())
        fixture.save("second")
        val row = fixture.revisions().single()
        val preview = fixture.preview(row, row, WorkspaceHistoryPoint.BEFORE)
        assertTrue(fixture.restore(preview, row) is SaveCommitOutcome.Saved)
        assertTrue(fixture.restore(preview, row) is SaveCommitOutcome.Refused)
        assertEquals(2, fixture.writes)

        val nextHead = fixture.revisions().first()
        val fresh = fixture.preview(row, nextHead, WorkspaceHistoryPoint.AFTER)
        fixture.replaceExternally("external")
        assertTrue(fixture.restore(fresh, row) is SaveCommitOutcome.Refused)
        assertEquals("external", fixture.current())
        assertEquals(2, fixture.revisions().size)
    }

    @Test
    fun unknownReadBackAndCancellationPublishNoVersion() = Logger.withoutLogging {
        val fixture = Fixture(historyFile())
        fixture.save("second")
        fixture.failReadAfterPublication = true
        assertTrue(fixture.save("unconfirmed") is SaveCommitOutcome.UnknownStatus)
        assertEquals("unconfirmed", fixture.current())
        assertEquals(listOf("second"), fixture.revisions().map { it.after })

        fixture.failReadAfterPublication = false
        fixture.readFailed = false
        fixture.cancelAfterPublication = true
        val error = runCatching { fixture.save("possibly published") }.exceptionOrNull()
        assertTrue(error is CancellationException)
        assertEquals("possibly published", fixture.current())
        assertEquals(listOf("second"), WorkspaceFileHistory(fixture.ledger)
            .list(fixture.resource, fixture.path).map { it.after })
    }

    @Test
    fun historyIsBoundedAndClearingAnAuthorizedFileKeepsOtherScopes() {
        val ledger = historyFile()
        val a = Fixture(ledger)
        val b = Fixture(ledger, resource = "workspace-two")
        repeat(10) { a.save("edit-$it") }
        b.save("separate", otherOwner)
        val reopened = WorkspaceFileHistory(ledger)
        assertEquals(8, reopened.list(a.resource, a.path).size)
        assertTrue(reopened.list(a.resource, a.path, "different-root-at-same-path").isEmpty())
        assertNotNull(reopened.list(a.resource, a.path).first().before)
        assertTrue(reopened.clear(a.resource, a.path, setOf(owner)))
        assertTrue(reopened.list(a.resource, a.path).isEmpty())
        assertEquals("separate", reopened.list(b.resource, b.path).single().after)
        assertEquals("edit-9", a.current())
    }

    private fun historyFile() = File(files.newFolder("private"), "history.json")

    private inner class Fixture(
        val ledger: File,
        val resource: String = "workspace-one",
        val path: String = "notes.txt",
        directory: File = files.newFolder(),
    ) {
        private val disk = File(directory, path).apply { writeText("first") }
        private val repository = WorkspaceFileHistory(ledger)
        private val missing = WorkspaceFileSnapshot.missing(resource, path, owner.assistantId, "local")
        private var version = 0
        var writes = 0
            private set
        var permitted = true
        var failReadAfterPublication = false
        var readFailed = false
        var cancelAfterPublication = false

        private fun coordinator() = WorkspaceSaveConflictCoordinator(WorkspaceTextSaveStorage(
            target = missing,
            read = {
                if (readFailed) throw WorkspaceIoException("fixture read-back failed")
                if (disk.exists()) WorkspaceTextRead(version.toString(), disk.readBytes()) else null
            },
            write = { bytes, _, beforePublish ->
                beforePublish()
                disk.writeBytes(bytes)
                writes += 1
                version += 1
                readFailed = failReadAfterPublication
                if (cancelAfterPublication) throw CancellationException("fixture process interrupted")
                bytes.size.toLong()
            },
            checkPermission = { if (!permitted) throw SecurityException("fixture permission withdrawn") },
        ))

        fun current(): String? = disk.takeIf(File::isFile)?.readText()

        fun replaceExternally(text: String?) {
            if (text == null) assertTrue(disk.delete()) else disk.writeText(text)
            version += 1
        }

        fun revisions(): List<WorkspaceTextRevision> = repository.list(resource, path)

        fun saveCopy(value: String) = coordinator().saveConflictCopy(resource, path, value.encodeToByteArray(), owner.assistantId, "local")

        private fun probe() = coordinator().capturePreviewSnapshot(resource, path, owner.assistantId, "local")

        fun save(text: String, author: WorkspaceHistoryOwner = owner): SaveCommitOutcome {
            val baseline = requireNotNull(probe() as? PreviewSnapshotResult.Captured).snapshot.copy(ownerAssistantId = author.assistantId)
            return write(baseline, text, author)
        }

        private fun write(
            expected: WorkspaceFileSnapshot, text: String, author: WorkspaceHistoryOwner, restoredFrom: String? = null,
        ): SaveCommitOutcome = coordinator().commitSave(expected, text.encodeToByteArray(), restoredFrom) { revision, verified ->
            repository.record(revision, verified, author)
        }

        fun preview(
            revision: WorkspaceTextRevision,
            head: WorkspaceTextRevision,
            point: WorkspaceHistoryPoint,
            writable: Boolean = true,
        ) = checkNotNull(previewHistoryPoint(revision, head, point, probe(), writable))

        fun restore(token: WorkspaceHistoryPreview, desired: WorkspaceTextRevision): SaveCommitOutcome {
            val fresh = preview(desired, revisions().first(), token.point)
            if (!fresh.canRestore || !token.matchesCurrent(fresh)) return SaveCommitOutcome.Refused("fixture stale")
            return write(checkNotNull(token.expected), checkNotNull(desired.content(token.point)), desired.owner, desired.id)
        }
    }
}
