package io.zer0.muse.workspace

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.file.Files

@RunWith(AndroidJUnit4::class)
class WorkspacePrivateStageDeviceTest {
    @Test fun copyingDirectoryKeepsItsShortcutInsideTheCopy() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val root = Files.createTempDirectory(context.cacheDir.toPath().toRealPath(), "link-test-")
        val source = root.resolve("source")
        val target = root.resolve("target")
        try {
            Files.createDirectory(source)
            val original = source.resolve("content.txt").toFile().apply { writeText("original") }
            Files.createSymbolicLink(source.resolve("shortcut"), original.toPath())
            val stages = LocalWorkspaceStages(privateStageRecords(context.noBackupFilesDir))
            runBlocking { LocalWorkspaceFs(root.toFile(), stages).copy("source", "target") }
            original.writeText("changed")
            val shortcut = target.resolve("shortcut")
            assertTrue(Files.isSymbolicLink(shortcut))
            assertEquals(target.resolve("content.txt"), shortcut.toRealPath())
            assertEquals("original", shortcut.toFile().readText())
        } finally {
            listOf(target, source).forEach { folder ->
                Files.deleteIfExists(folder.resolve("shortcut"))
                Files.deleteIfExists(folder.resolve("content.txt"))
                Files.deleteIfExists(folder)
            }
            Files.delete(root)
        }
    }

    @Test fun appPrivateStagingPreservesTheParentAndRejectsNestedAliases() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val base = requireNotNull(privateStageRecords(context.noBackupFilesDir).toPath().parent)
        assertEquals(context.noBackupFilesDir.toPath().toRealPath(), base)
        requireCopyParent(base)
        val temp = Files.createTempDirectory(base, "parent-test-")
        val alias = temp.resolve("alias")
        try {
            Files.createSymbolicLink(alias, temp)
            assertEquals(temp, alias.toRealPath())
            val nested = requireNotNull(privateStageRecords(alias.toFile()).toPath().parent)
            assertTrue(runCatching { requireCopyParent(nested) }.exceptionOrNull() is WorkspaceIoException)
        } finally {
            Files.deleteIfExists(alias)
            Files.delete(temp)
        }
    }
}
