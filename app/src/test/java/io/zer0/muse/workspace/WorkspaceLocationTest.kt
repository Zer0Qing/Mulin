package io.zer0.muse.workspace

import android.content.Context
import android.content.ContextWrapper
import android.os.Environment
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowEnvironment
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.UUID

/**
 * 工作区放在哪儿（默认私有目录，用户主动选择后才去公共下载目录）。
 *
 * 这里守的是"看不见"这件事的底线：**任何异常都不能让工作区打不开**。
 * 所以每个"选过但不可用"的分支都必须退回私有目录。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], shadows = [WorkspaceLocationTest.StorageAccess::class])
class WorkspaceLocationTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    @get:Rule val temp = TemporaryFolder()

    @Before
    @After
    fun resetPreference() {
        StorageAccess.allowed = false
        WorkspaceLocation.setPrefersDownloads(context, false)
    }

    @Test
    fun `the default workspace is the private folder`() {
        assertFalse(WorkspaceLocation.prefersDownloads(context))
        assertEquals(
            File(context.filesDir, WorkspaceLocation.INTERNAL_DIR_NAME).absolutePath,
            WorkspaceLocation.resolve(context).absolutePath,
        )
    }

    @Test
    fun `choosing downloads without the permission still resolves to the private folder`() {
        WorkspaceLocation.setPrefersDownloads(context, true)

        // Robolectric 默认没有「所有文件访问」，所以必须退回私有目录而不是抛异常
        assertEquals(
            "没有权限时必须退回私有目录",
            File(context.filesDir, WorkspaceLocation.INTERNAL_DIR_NAME).absolutePath,
            WorkspaceLocation.resolve(context).absolutePath,
        )
    }

    @Test
    fun `migrating without the permission fails with an actionable reason`() {
        val result = WorkspaceLocation.migrateToDownloads(context)

        assertTrue("应当是失败: $result", result is WorkspaceLocation.Migration.Failed)
        assertTrue(
            "理由要指出缺哪项权限: ${(result as WorkspaceLocation.Migration.Failed).reason}",
            result.reason.contains("所有文件访问"),
        )
        assertFalse("失败后不能把偏好留成 true", WorkspaceLocation.prefersDownloads(context))
    }

    @Test
    fun `the two candidate paths are where users expect them`() {
        assertTrue(
            "私有目录要在 filesDir 下",
            WorkspaceLocation.internalRoot(context).absolutePath.contains(context.filesDir.absolutePath),
        )
        assertTrue(
            "公共目录要用 Download/Muse",
            WorkspaceLocation.downloadsRoot().absolutePath
                .replace('\\', '/')
                .endsWith("/Download/${WorkspaceLocation.DOWNLOAD_DIR_NAME}"),
        )
    }

    @Test
    fun `moving back without permission preserves the preference`() {
        WorkspaceLocation.setPrefersDownloads(context, true)

        val result = WorkspaceLocation.migrateBackInternal(context)

        assertTrue(result is WorkspaceLocation.Migration.Failed)
        assertTrue(WorkspaceLocation.prefersDownloads(context))
    }

    @Test
    fun `a prepared move activates on reopen and a round trip keeps installed skills`() {
        ShadowEnvironment.setExternalStoragePublicDirectory(temp.newFolder().toPath())
        StorageAccess.allowed = true
        val initial = newProcess()
        val privateRoot = WorkspaceLocation.resolve(initial)
        val downloads = WorkspaceLocation.downloadsRoot()
        val script = File(privateRoot, "skills/example/SKILL.md").apply {
            check(parentFile?.mkdirs() == true)
            writeText("Installed skill")
        }
        val noteName = " notes.md"
        File(privateRoot, noteName).writeText("Private workspace content")
        val notesDirectory = File(privateRoot, "notes").apply { check(mkdir()) }
        File(notesDirectory, "nested.md").writeText("Nested workspace content")
        val moved = WorkspaceLocation.migrateToDownloads(initial)
        assertTrue("Unexpected move result: $moved", moved is WorkspaceLocation.Migration.Moved)
        assertEquals(2, (moved as WorkspaceLocation.Migration.Moved).files)
        assertEquals(privateRoot, WorkspaceLocation.resolve(initial))
        assertEquals("Private workspace content", File(privateRoot, noteName).readText())
        assertFalse(File(downloads, "skills").exists())
        assertEquals(listOf("nested.md"), requireNotNull(File(downloads, "notes").list()).toList())
        File(privateRoot, "written-after-preparation.txt").writeText("Keep the late write")

        val reopened = newProcess()
        assertEquals(downloads, WorkspaceLocation.resolve(reopened))
        WorkspaceLocation.recoverLocationChanges(reopened)
        val backup = requireNotNull(privateRoot.parentFile?.listFiles())
            .single { it.name.startsWith("Muse-workspace-backup-") }
        assertEquals("Keep the late write", File(backup, "written-after-preparation.txt").readText())
        assertFalse(File(privateRoot, noteName).exists())
        assertEquals("Installed skill", script.readText())
        File(downloads, noteName).writeText("Edited in Downloads")

        val returned = WorkspaceLocation.migrateBackInternal(reopened)
        assertTrue("Unexpected return result: $returned", returned is WorkspaceLocation.Migration.Moved)
        assertEquals(2, (returned as WorkspaceLocation.Migration.Moved).files)
        assertEquals(downloads, WorkspaceLocation.resolve(reopened))
        val nextProcess = newProcess()
        assertEquals(privateRoot, WorkspaceLocation.resolve(nextProcess))
        WorkspaceLocation.recoverLocationChanges(nextProcess)
        assertEquals("Edited in Downloads", File(privateRoot, noteName).readText())
        assertEquals(listOf("nested.md"), requireNotNull(File(privateRoot, "notes").list()).toList())
        assertEquals("Installed skill", script.readText())
        assertFalse(File(downloads, noteName).exists())
    }

    @Test
    fun `a missing prepared file keeps the previous workspace active`() {
        ShadowEnvironment.setExternalStoragePublicDirectory(temp.newFolder().toPath())
        StorageAccess.allowed = true
        val initial = newProcess()
        val privateRoot = WorkspaceLocation.resolve(initial)
        val original = File(privateRoot, "file.txt").apply { writeText("Original") }
        val move = WorkspaceLocation.migrateToDownloads(initial)
        assertTrue("Unexpected move result: $move", move is WorkspaceLocation.Migration.Moved)
        check(File(WorkspaceLocation.downloadsRoot(), original.name).delete())

        val reopened = newProcess()
        assertEquals(privateRoot, WorkspaceLocation.resolve(reopened))
        WorkspaceLocation.recoverLocationChanges(reopened)
        assertEquals("Original", original.readText())
    }

    @Test
    fun `failure to save the location retracts the published files and preserves originals`() {
        val source = temp.newFolder("source")
        val target = temp.newFolder("target")
        val file = File(source, "nested/file.txt").apply {
            check(parentFile?.mkdirs() == true)
            writeText("Original bytes")
        }
        val result = runCatching {
            val journal = WorkspaceLocationTransferJournal(File(temp.root, "transfer.json"))
            transferWorkspaceLocation(source.toPath(), target.toPath(), true, UUID.randomUUID().toString(), journal) {
                throw IOException("Simulated settings write error")
            }
        }
        assertTrue(result.exceptionOrNull() is IOException)
        assertEquals("Original bytes", file.readText())
        assertTrue(requireNotNull(target.list()).isEmpty())
    }

    @Test
    fun `existing destination files protect the previous location in both directions`() {
        val source = temp.newFolder("source")
        val target = temp.newFolder("target")
        File(source, "same.txt").writeText("Source")
        File(target, "same.txt").writeText("Destination")
        for (toDownloads in listOf(true, false)) {
            val result = runCatching {
                val journal = WorkspaceLocationTransferJournal(File(temp.root, "transfer.json"))
                transferWorkspaceLocation(source.toPath(), target.toPath(), toDownloads, UUID.randomUUID().toString(), journal) {
                    error("A conflicting destination must prevent saving")
                }
            }
            assertTrue(result.exceptionOrNull() is WorkspaceIoException)
            assertEquals("Source", File(source, "same.txt").readText())
            assertEquals("Destination", File(target, "same.txt").readText())
        }
    }

    @Test
    fun `reopen retracts a partial publication and lets the user migrate again`() {
        val initial = startInterruptedPublication()
        val source = WorkspaceLocation.resolve(initial)
        val target = WorkspaceLocation.downloadsRoot()
        val journal = WorkspaceLocation.transferJournal(initial)
        val id = requireNotNull(journal.read()).id
        File(target, "first.txt").writeText("Edit after publishing")

        val reopened = newProcess()
        assertEquals(source, WorkspaceLocation.resolve(reopened))
        WorkspaceLocation.recoverLocationChanges(reopened)
        WorkspaceLocation.recoverLocationChanges(reopened)

        assertEquals("First original", File(source, "first.txt").readText())
        assertEquals("Second original", File(source, "second.txt").readText())
        assertTrue(requireNotNull(target.list()).isEmpty())
        val backup = File(target.parentFile, ".muse-workspace-recovered-$id/contents")
        assertEquals("Edit after publishing", File(backup, "first.txt").readText())
        assertEquals(null, journal.read())
        assertTrue(WorkspaceLocation.migrateToDownloads(reopened) is WorkspaceLocation.Migration.Moved)
        assertEquals("First original", File(target, "first.txt").readText())
        assertEquals("Second original", File(target, "second.txt").readText())
    }

    @Test
    fun `recovery leaves a file replaced after publication in place`() {
        val initial = startInterruptedPublication()
        val target = WorkspaceLocation.downloadsRoot()
        val published = File(target, "first.txt")
        Files.move(published.toPath(), File(temp.root, "previously-published.txt").toPath())
        published.writeText("Replacement from the file manager")

        val reopened = newProcess()
        WorkspaceLocation.recoverLocationChanges(reopened)

        assertEquals("Replacement from the file manager", published.readText())
        assertFalse(File(target, "second.txt").exists())
        assertEquals(null, WorkspaceLocation.transferJournal(reopened).read())
        assertTrue(WorkspaceLocation.migrateToDownloads(reopened) is WorkspaceLocation.Migration.Failed)
    }

    @Test
    fun `recovery keeps the publication when the location was already saved`() {
        val initial = startInterruptedPublication()
        val target = WorkspaceLocation.downloadsRoot()
        val record = requireNotNull(WorkspaceLocation.transferJournal(initial).read())
        val stage = File(target.parentFile, ".muse-workspace-copy-${record.id}/contents")
        Files.move(File(stage, "second.txt").toPath(), File(target, "second.txt").toPath())
        val selection = File(initial.noBackupFilesDir, "workspace-location.json")
        selection.writeText(
            """{"downloads":true,"archiveId":"${record.id}","preparedEntries":["first.txt","second.txt"]}""",
        )

        val reopened = newProcess()
        assertEquals(target, WorkspaceLocation.resolve(reopened))
        WorkspaceLocation.recoverLocationChanges(reopened)
        WorkspaceLocation.recoverLocationChanges(reopened)

        assertEquals("First original", File(target, "first.txt").readText())
        assertEquals("Second original", File(target, "second.txt").readText())
        assertEquals(null, WorkspaceLocation.transferJournal(reopened).read())
        assertFalse(stage.exists())
    }

    @Test
    fun `recovery clears a copy interrupted before any publication`() {
        ShadowEnvironment.setExternalStoragePublicDirectory(temp.newFolder().toPath())
        StorageAccess.allowed = true
        val initial = newProcess()
        val target = WorkspaceLocation.downloadsRoot().apply { check(mkdirs()) }
        val journal = WorkspaceLocation.transferJournal(initial)
        val stage = journal.begin(target.toPath().toRealPath(), true, UUID.randomUUID().toString())
        stage.resolve("partial.txt").toFile().writeText("Incomplete copy")
        File(target, "other.txt").writeText("Unrelated file")

        WorkspaceLocation.recoverLocationChanges(newProcess())

        assertEquals("Unrelated file", File(target, "other.txt").readText())
        assertFalse(Files.exists(stage.parent))
        assertEquals(null, journal.read())
    }

    private fun startInterruptedPublication(): Context {
        ShadowEnvironment.setExternalStoragePublicDirectory(temp.newFolder().toPath())
        StorageAccess.allowed = true
        val initial = newProcess()
        val source = WorkspaceLocation.resolve(initial)
        val target = WorkspaceLocation.downloadsRoot().apply { check(mkdirs()) }
        File(source, "first.txt").writeText("First original")
        File(source, "second.txt").writeText("Second original")
        val journal = WorkspaceLocation.transferJournal(initial)
        val stage = journal.begin(target.toPath().toRealPath(), true, UUID.randomUUID().toString())
        for (name in listOf("first.txt", "second.txt")) {
            Files.copy(File(source, name).toPath(), stage.resolve(name))
        }
        journal.prepareToPublish(stage, listOf("first.txt", "second.txt"))
        Files.move(stage.resolve("first.txt"), File(target, "first.txt").toPath())
        return initial
    }

    private fun newProcess(): Context = object : ContextWrapper(context) {
        override fun getApplicationContext(): Context = this
        override fun getFilesDir(): File = File(temp.root, "app-files").apply { mkdirs() }
        override fun getNoBackupFilesDir(): File = File(temp.root, "app-no-backup").apply { mkdirs() }
    }

    @Implements(Environment::class)
    class StorageAccess : ShadowEnvironment() {
        companion object {
            var allowed = false

            @JvmStatic
            @Implementation
            fun isExternalStorageManager(): Boolean = allowed
        }
    }
}
