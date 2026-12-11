package io.zer0.muse.ui.workspace

import android.content.Context
import android.os.Environment
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.muse.workspace.WorkspaceLocationTransferJournal
import java.io.File
import java.nio.file.Files
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WorkspaceLocationRecoveryDeviceTest {
    @Test
    fun recoveryRetractsPartiallyPublishedFilesAndDirectoriesOnEmulatedStorage() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val external = requireNotNull(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS))
        val fixture = Files.createTempDirectory(external.toPath(), "muse-location-test-")
        val records = Files.createTempDirectory(context.cacheDir.toPath(), "muse-location-record-")
        try {
            val target = Files.createDirectory(fixture.resolve("workspace")).toRealPath()
            val journalFile = records.resolve("transfer.json").toFile()
            val journal = WorkspaceLocationTransferJournal(journalFile)
            val id = UUID.randomUUID().toString()
            val stage = journal.begin(target, true, id)
            val nested = Files.createDirectory(stage.resolve("folder"))
            nested.resolve("note.txt").toFile().writeText("Before publication")
            stage.resolve("first.txt").toFile().writeText("Published file")
            stage.resolve("second.txt").toFile().writeText("Unpublished file")
            journal.prepareToPublish(stage, listOf("folder", "first.txt", "second.txt"))
            Files.move(stage.resolve("folder"), target.resolve("folder"))
            Files.move(stage.resolve("first.txt"), target.resolve("first.txt"))
            target.resolve("folder/note.txt").toFile().writeText("Edited after publication")
            target.resolve("other.txt").toFile().writeText("Unrelated")

            WorkspaceLocationTransferJournal(journalFile).recover(target, committed = false)

            assertFalse(Files.exists(target.resolve("folder")))
            assertFalse(Files.exists(target.resolve("first.txt")))
            assertFalse(Files.exists(target.resolve("second.txt")))
            assertEquals("Unrelated", target.resolve("other.txt").toFile().readText())
            val backup = File(target.parent.toFile(), ".muse-workspace-recovered-$id/contents")
            assertEquals("Edited after publication", File(backup, "folder/note.txt").readText())
            assertEquals("Published file", File(backup, "first.txt").readText())
            assertTrue(File(backup, "second.txt").exists())
            assertNull(journal.read())
        } finally {
            fixture.toFile().deleteRecursively()
            records.toFile().deleteRecursively()
        }
    }
}
