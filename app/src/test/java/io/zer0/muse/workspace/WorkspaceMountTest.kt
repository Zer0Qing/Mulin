package io.zer0.muse.workspace

import android.app.Activity
import android.content.ComponentName
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.system.Os
import android.system.OsConstants
import android.system.StructStat
import androidx.activity.result.contract.ActivityResultContracts
import androidx.test.core.app.ApplicationProvider
import io.zer0.common.Hashing
import io.zer0.muse.data.artifact.ArtifactDao
import io.zer0.muse.data.artifact.ArtifactEntity
import io.zer0.muse.data.artifact.ArtifactRepository
import io.zer0.muse.data.artifact.WORKSPACE_FILE_ARTIFACT_TYPE
import io.zer0.muse.data.artifact.WorkspaceFileArtifact
import io.zer0.muse.tools.TerminalExecTool
import io.zer0.muse.tools.ToolExecutionContext
import io.zer0.muse.tools.ToolRegistry
import io.zer0.muse.tools.ToolRiskLevel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeNoException
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implements
import org.robolectric.annotation.Implementation
import org.robolectric.shadows.ShadowContentResolver
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileDescriptor
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.file.Files
import java.util.IdentityHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 工作区挂载层回归测试。
 *
 * 覆盖：默认挂载可用、路径前缀解析、只读挂载拒绝写、越界路径拒绝、
 * 会话可见范围限制、标识校验与移除。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class WorkspaceMountTest {

    private lateinit var manager: WorkspaceManager

    private lateinit var context: Context

    /** 一个外部目录，用来模拟「用户自己选的一块地方」。 */
    private lateinit var externalDir: File

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        manager = WorkspaceManager(context)
        externalDir = File(context.filesDir, "external-doc").apply { mkdirs() }
    }

    /** 挂一块只读的外部目录。 */
    private suspend fun mountReadOnly(id: String = "docs"): WorkspaceMount {
        val mount = WorkspaceMount(
            id = id,
            label = "文档",
            provider = MountProvider.LOCAL,
            rootPath = externalDir.absolutePath,
            capabilities = WorkspaceMount.READ_ONLY_CAPABILITIES,
            createdAt = System.currentTimeMillis(),
        )
        val result = manager.upsertMount(mount)
        assertTrue("挂载应成功: $result", result is WorkspaceMountStore.MountStoreResult.Success)
        return mount
    }

    @Test
    fun restoredWorkspaceRulesRetainRestrictionsAndReplaceRevocationTokens() = runTest {
        val bindings = WorkspaceSessionBindingStore(context)
        bindings.replaceScope("denied", emptySet())
        bindings.replaceScope("limited", setOf("main"))
        val snapshot = bindings.backupSnapshot()
        File(context.filesDir, "workspace_session_mounts.json").delete()
        bindings.restoreSnapshot(snapshot, setOf("denied", "limited"))
        assertEquals(emptySet<String>(), bindings.allowedMountIds("denied"))
        assertEquals(setOf("main"), bindings.allowedMountIds("limited"))
        bindings.restoreSnapshot(null, setOf("legacy"))
        assertEquals(emptySet<String>(), bindings.allowedMountIds("legacy"))
    }

    @Test
    fun defaultMountIsAlwaysPresent() = runTest {
        val mounts = manager.mounts()
        assertEquals(2, mounts.size)
        assertEquals(WorkspaceMount.MAIN_ID, mounts.first().id)
        assertTrue(mounts.first().canWrite)
    }

    @Test
    fun removingTheLastAllowedMountKeepsTheConversationRestricted() = runTest {
        val mount = mountReadOnly()
        assertTrue(manager.setSessionMounts("limited", setOf(mount.id)))
        val root = manager.listDir("", manager.sessionMountIds("limited")) as WorkspaceManager.ListResult.Success
        assertEquals(listOf(mount.id), root.entries.map { it.mountId })
        val reopened = WorkspaceManager(context)
        assertTrue(reopened.removeMount(mount.id))
        assertNull(manager.findMount(mount.id))
        assertEquals(emptySet<String>(), manager.sessionMountIds("limited"))
        assertNull(manager.sessionMountIds("other"))
        assertTrue(manager.listDir("docs:/") is WorkspaceManager.ListResult.Error)
        assertTrue(manager.upsertMount(mount) is WorkspaceMountStore.MountStoreResult.Success)
        assertTrue(manager.listDir("docs:/", manager.sessionMountIds("limited")) is WorkspaceManager.ListResult.Error)
    }

    @Test
    fun safRegistrationDowngradesToConfirmedReadAccessAndReauthorizesTheSameId() = runTest {
        val uri = Uri.parse("content://example.documents/tree/notes")
        val grants = FakeTreeGrants(offered = TREE_READ)
        val workspace = WorkspaceManager(context, grants)

        val created = workspace.registerSafDirectory(uri, "notes", "Notes")
        assertTrue(created is WorkspaceMountStore.MountStoreResult.Success)
        val readOnly = requireNotNull(workspace.findMount("notes"))
        assertTrue(readOnly.canRead)
        assertFalse(readOnly.canWrite)
        assertEquals(TREE_READ, readOnly.ownedGrantModes)
        assertTrue(workspace.setSessionMounts("limited", setOf(readOnly.id)))

        grants.held = 0
        assertTrue(requireNotNull(workspace.findMount("notes")).capabilities.isEmpty())
        assertTrue(workspace.listDir("notes:/") is WorkspaceManager.ListResult.Error)
        grants.offered = TREE_READ or TREE_WRITE
        assertTrue(workspace.registerSafDirectory(uri, "other-id", "Notes") is WorkspaceMountStore.MountStoreResult.Success)
        assertTrue(requireNotNull(workspace.findMount("notes")).canWrite)
        assertNull(workspace.findMount("other-id"))
        assertEquals(setOf("notes"), workspace.sessionMountIds("limited"))
    }

    @Test
    fun failedReadbackRollsBackOnlyNewModesAndKeepsFailedCleanupRetryable() = runTest {
        val uri = Uri.parse("content://example.documents/tree/notes")
        val grants = FakeTreeGrants(TREE_READ or TREE_WRITE).apply { held = TREE_READ }
        val workspace = WorkspaceManager(context, grants)
        for (reject in listOf(false, true)) {
            grants.rejectRelease = reject
            grants.failAfterPersist = true
            assertTrue(workspace.registerSafDirectory(uri, "notes", "Notes") is WorkspaceMountStore.MountStoreResult.Error)
            if (reject) {
                assertTrue(requireNotNull(workspace.findMount("notes")).removalPending)
                grants.rejectRelease = false
                assertTrue(WorkspaceManager(context, grants).removeMount("notes"))
            }
            assertEquals(TREE_READ, grants.held)
            assertNull(workspace.findMount("notes"))
        }
        assertTrue(workspace.registerSafDirectory(uri, "notes", "Notes") is WorkspaceMountStore.MountStoreResult.Success)
        assertTrue(workspace.removeMount("notes"))
        assertEquals(TREE_READ, grants.held)
    }

    @Test
    fun removingSafMountReleasesOnlyItsOwnPersistedModes() = runTest {
        val uri = Uri.parse("content://example.documents/tree/notes")
        val grants = FakeTreeGrants(offered = TREE_READ or TREE_WRITE).apply { held = TREE_READ }
        val workspace = WorkspaceManager(context, grants)
        assertTrue(workspace.registerSafDirectory(uri, "notes", "Notes") is WorkspaceMountStore.MountStoreResult.Success)
        assertEquals(TREE_WRITE, workspace.findMount("notes")?.ownedGrantModes)

        grants.rejectRelease = true
        assertFalse(workspace.removeMount("notes"))
        assertNotNull(workspace.findMount("notes"))
        grants.rejectRelease = false
        assertTrue(workspace.removeMount("notes"))
        assertNull(workspace.findMount("notes"))
        assertEquals(TREE_READ, grants.held)
    }

    @Test
    fun bindingFailureKeepsTheSystemGrantAndLeavesRemovalRetryableAfterReopen() = runTest {
        val uri = Uri.parse("content://example.documents/tree/notes")
        val grants = FakeTreeGrants(offered = TREE_READ or TREE_WRITE)
        val workspace = WorkspaceManager(context, grants)
        assertTrue(workspace.registerSafDirectory(uri, "notes", "Notes") is WorkspaceMountStore.MountStoreResult.Success)
        assertTrue(workspace.setSessionMounts("limited", setOf("notes")))
        val bindingFile = File(context.filesDir, "workspace_session_mounts.json")
        val savedBinding = bindingFile.readText()
        bindingFile.writeText("{")

        assertFalse(workspace.removeMount("notes"))
        assertEquals(0, grants.releaseCalls)
        assertEquals(TREE_READ or TREE_WRITE, grants.held)
        assertEquals("{", bindingFile.readText())

        val reopened = WorkspaceManager(context, grants)
        val pending = requireNotNull(reopened.findMount("notes"))
        assertTrue(pending.removalPending)
        assertTrue(pending.capabilities.isEmpty())
        assertTrue(reopened.listDir("notes:/") is WorkspaceManager.ListResult.Error)
        val root = reopened.listDir("") as WorkspaceManager.ListResult.Success
        assertFalse(root.entries.any { it.mountId == "notes" })
        assertFalse(reopened.setSessionMounts("other", setOf("notes")))
        assertTrue(reopened.registerSafDirectory(uri, "other-id", "Notes") is WorkspaceMountStore.MountStoreResult.Error)

        bindingFile.writeText(savedBinding)
        assertTrue(reopened.removeMount("notes"))
        assertEquals(1, grants.releaseCalls)
        assertEquals(0, grants.held)
        assertNull(reopened.findMount("notes"))
        assertEquals(emptySet<String>(), reopened.sessionMountIds("limited"))
        assertTrue(reopened.registerSafDirectory(uri, "notes", "Notes") is WorkspaceMountStore.MountStoreResult.Success)
        assertEquals(emptySet<String>(), reopened.sessionMountIds("limited"))
    }

    @Test
    fun retryAfterGrantReleaseDoesNotReleaseItAgain() = runTest {
        val uri = Uri.parse("content://example.documents/tree/notes")
        val grants = FakeTreeGrants(offered = TREE_READ or TREE_WRITE)
        val workspace = WorkspaceManager(context, grants)
        assertTrue(workspace.registerSafDirectory(uri, "notes", "Notes") is WorkspaceMountStore.MountStoreResult.Success)
        assertTrue(workspace.setSessionMounts("limited", setOf("notes")))
        val mountFile = File(context.filesDir, "workspace_mounts.json")
        val offlineCopy = File(context.filesDir, "workspace_mounts.offline")
        grants.afterRelease = {
            Files.move(mountFile.toPath(), offlineCopy.toPath())
            check(mountFile.mkdir())
        }

        assertFalse(workspace.removeMount("notes"))
        assertEquals(0, grants.held)
        assertEquals(emptySet<String>(), workspace.sessionMountIds("limited"))
        check(mountFile.delete())
        Files.move(offlineCopy.toPath(), mountFile.toPath())

        val reopened = WorkspaceManager(context, grants)
        assertTrue(requireNotNull(reopened.findMount("notes")).removalPending)
        assertTrue(reopened.removeMount("notes"))
        assertEquals(1, grants.releaseCalls)
        assertNull(reopened.findMount("notes"))
    }

    @Test
    fun legacyToolsAndCommandLaunchesRespectAnExplicitEmptyScope() = runTest {
        val registry = ToolRegistry(context)
        var calls = 0
        registry.register(ToolRegistry.ToolDef("terminal_exec", "Test terminal", emptyMap(), riskLevel = ToolRiskLevel.HIGH)) {
            calls++
            "started"
        }
        registry.register(ToolRegistry.ToolDef("read_file", "Test file reader", emptyMap(), riskLevel = ToolRiskLevel.SAFE)) {
            calls++
            "read"
        }
        assertTrue(manager.replaceSessionMountScope("limited", emptySet()))
        val limited = ToolExecutionContext(scope = "main", spaceId = "default", sessionId = "limited")
        val other = limited.copy(sessionId = "other")
        val bindings = WorkspaceSessionBindingStore(context)
        assertTrue(registry.execute("terminal_exec", emptyMap(), limited).isError)
        assertTrue(registry.execute("read_file", emptyMap(), limited).isError)
        assertNull(bindings.startUnrestrictedCommand("limited") { "started" })
        assertFalse(registry.execute("terminal_exec", emptyMap(), other).isError)
        assertFalse(registry.execute("read_file", emptyMap(), other).isError)
        assertEquals(2, calls)
        assertTrue(manager.replaceSessionMountScope("limited", null))
        assertEquals("started", bindings.startUnrestrictedCommand("limited") { "started" })
    }

    @Test
    fun revocationStopsOnlyTheBoundSessionAndNeverReleasesItsOldResult() = runTest {
        val bindings = WorkspaceSessionBindingStore(context)
        val affectedProcess = FakeTerminalProcess()
        val otherProcess = FakeTerminalProcess()
        val affectedStarted = CompletableDeferred<Unit>()
        val otherStarted = CompletableDeferred<Unit>()
        val finishCollection = CompletableDeferred<Unit>()
        val affected = async {
            bindings.withUnrestrictedProcess("affected", { affectedProcess }) { _, revoked ->
                affectedStarted.complete(Unit)
                finishCollection.await()
                assertTrue(revoked.isCompleted)
                "old output"
            }
        }
        val other = async {
            bindings.withUnrestrictedProcess("other", { otherProcess }) { _, revoked ->
                otherStarted.complete(Unit)
                finishCollection.await()
                assertFalse(revoked.isCompleted)
                "other output"
            }
        }
        affectedStarted.await()
        otherStarted.await()

        assertTrue(manager.replaceSessionMountScope("affected", emptySet()))
        assertFalse(affectedProcess.isAlive())
        assertTrue(otherProcess.isAlive())
        assertTrue(manager.replaceSessionMountScope("affected", null))
        finishCollection.complete(Unit)

        assertNull(affected.await())
        assertEquals("other output", other.await())
    }

    @Test
    fun revokedTerminalToolReturnsAnErrorAndDiscardsSpilledOutput() = runTest {
        val bindings = WorkspaceSessionBindingStore(context)
        val outputDirectory = File(context.filesDir, "terminal-scope-test")
        val process = FakeTerminalProcess("private output\n".repeat(2_000), running = false)
        val captured = CompletableDeferred<Unit>()
        val finishCollection = CompletableDeferred<Unit>()
        val result = async {
            TerminalExecTool.execute(mapOf("command" to "echo"), externalDir, outputDirectory) { _, collect ->
                bindings.withUnrestrictedProcess("limited", { process }) { current, revoked ->
                    val outcome = collect(current, revoked)
                    captured.complete(Unit)
                    finishCollection.await()
                    outcome
                }
            }
        }
        captured.await()
        assertEquals(1, outputDirectory.listFiles()?.size)
        assertTrue(manager.replaceSessionMountScope("limited", emptySet()))
        finishCollection.complete(Unit)

        val outcome = result.await()
        assertTrue(outcome.isError)
        assertEquals("workspace_directory_scope", outcome.details["errorType"])
        assertFalse(outcome.content.contains("private output"))
        assertTrue(outputDirectory.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun exportRefusesAFileUriAndLeavesTheExistingDestinationIntact() = runTest {
        assertEquals(WorkspaceManager.OpResult.Success, manager.writeFile("report.txt", "new report"))
        val existing = File(externalDir, "report.txt").apply { writeText("previous report") }
        val source = requireNotNull(manager.prepareFileExport("report.txt", null))

        assertNull(exportSelection(source, Uri.fromFile(existing)))
        assertEquals("previous report", existing.readText())
    }

    @Test
    @Config(shadows = [ExportOs::class])
    fun exportStreamsTheSelectedFileWhenTheOriginalSessionCanReadIt() = runTest {
        val fixture = ExportDestination()
        val contents = "export fixture\n工作区"
        assertEquals(WorkspaceManager.OpResult.Success, manager.writeFile("report.txt", contents))
        assertTrue(manager.replaceSessionMountScope("export-owner", setOf("main")))
        val source = requireNotNull(manager.prepareFileExport("report.txt", "export-owner"))
        val restored = Json.decodeFromString<WorkspaceManager.ExportSource>(
            Json.encodeToString(WorkspaceManager.ExportSource.serializer(), source),
        )
        registerLocalExportStream(restored)
        val selection = requireNotNull(exportSelection(restored, fixture.uri))

        assertEquals(WorkspaceManager.FileExportResult.SAVED, manager.exportToNewDocument(selection))
        assertArrayEquals(contents.toByteArray(), fixture.output.readBytes())
        assertEquals("renamed.txt", fixture.output.name)
        assertNotNull(ExportOs.writtenFd)
        assertTrue(ExportOs.syncedFd === ExportOs.writtenFd)
        assertTrue(ExportOs.readAfterSync)
        assertEquals(listOf("rw", "rw", "rw", "r"), fixture.modes)
        assertEquals(WorkspaceManager.FileExportResult.FAILED, manager.exportToNewDocument(selection))
        assertFalse(fixture.deleted.get())
    }

    @Test
    @Config(shadows = [ExportOs::class])
    fun exportRejectsRevokedAccessAndLeavesUnprovenPickerOutputUntouched() = runTest {
        val fixture = ExportDestination()
        val source = prepareExportForOwner()
        assertTrue(manager.replaceSessionMountScope("export-owner", emptySet()))

        assertEquals(WorkspaceManager.FileExportResult.INCOMPLETE, fixture.export(source))
        assertFalse(fixture.deleted.get())
        assertEquals(0L, fixture.output.length())
        assertTrue(fixture.output.exists())
        assertTrue(fixture.modes.isEmpty())
        assertEquals("original", File(manager.rootDir, source.path).readText())
    }

    @Test
    @Config(shadows = [ExportOs::class])
    fun exportRejectsAnOlderSelectionAfterRegrant() = runTest {
        val fixture = ExportDestination()
        val source = prepareExportForOwner()
        assertTrue(manager.replaceSessionMountScope("export-owner", emptySet()))
        assertTrue(manager.replaceSessionMountScope("export-owner", setOf("main")))

        assertEquals(WorkspaceManager.FileExportResult.INCOMPLETE, fixture.export(source))
        assertTrue(fixture.modes.isEmpty())
        assertFalse(fixture.deleted.get())
    }

    @Test
    @Config(shadows = [ExportOs::class])
    fun exportRevalidatesAfterTheProviderOpensTheWritableHandle() = runTest {
        val fixture = ExportDestination()
        val source = prepareExportForOwner()
        fixture.onOpenWritable = {
            runBlocking { assertTrue(manager.replaceSessionMountScope("export-owner", emptySet())) }
        }

        assertEquals(WorkspaceManager.FileExportResult.INCOMPLETE, fixture.export(source))
        assertEquals(listOf("rw"), fixture.modes)
        assertEquals(0L, fixture.output.length())
        assertFalse(fixture.deleted.get())
    }

    @Test
    @Config(shadows = [ExportOs::class])
    fun exportCancelsWithoutWritingWhenTheBlockedProviderReturns() = runTest {
        val fixture = ExportDestination()
        val source = prepareExportForOwner()
        val opening = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        fixture.onOpenWritable = {
            opening.complete(Unit)
            runBlocking { release.await() }
        }
        val pending = async { fixture.export(source) }
        opening.await()
        pending.cancel()
        release.complete(Unit)
        pending.join()

        assertTrue(pending.isCancelled)
        assertEquals(listOf("rw"), fixture.modes)
        assertEquals(0L, fixture.output.length())
        assertFalse(fixture.deleted.get())
    }

    @Test
    @Config(shadows = [ExportOs::class])
    fun exportRejectsALocalSourceAliasedByTheSelectedDocument() = runTest {
        val fixture = ExportDestination()
        val source = prepareExportForOwner()
        ExportOs.sourceAlias = fixture.identity

        assertEquals(WorkspaceManager.FileExportResult.CONFLICT, fixture.export(source))
        assertEquals(listOf("rw"), fixture.modes)
        assertEquals(0L, fixture.output.length())
        assertEquals("original", File(manager.rootDir, source.path).readText())
    }

    @Test
    @Config(shadows = [ExportOs::class])
    fun exportRevalidatesAfterReadingTheFirstBlockBeforeWritingIt() = runTest {
        val fixture = ExportDestination()
        val source = prepareExportForOwner()
        shadowOf(context.contentResolver).registerInputStreamSupplier(Uri.parse(source.uri)) {
            object : ByteArrayInputStream("original".toByteArray()) {
                override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                    runBlocking { assertTrue(manager.replaceSessionMountScope("export-owner", emptySet())) }
                    return super.read(buffer, offset, length)
                }
            }
        }

        assertEquals(WorkspaceManager.FileExportResult.INCOMPLETE, fixture.export(source))
        assertEquals(listOf("rw"), fixture.modes)
        assertEquals(0L, fixture.output.length())
        assertFalse(fixture.deleted.get())
    }

    @Test
    @Config(shadows = [ExportOs::class])
    fun exportStopsAtTheNextBlockWhenAccessIsRevokedDuringAWrite() = runTest {
        val fixture = ExportDestination()
        val contents = "x".repeat(64 * 1024 + 17)
        assertEquals(WorkspaceManager.OpResult.Success, manager.writeFile("large.txt", contents))
        assertTrue(manager.replaceSessionMountScope("export-owner", setOf("main")))
        val source = requireNotNull(manager.prepareFileExport("large.txt", "export-owner"))
        var reads = 0
        shadowOf(context.contentResolver).registerInputStreamSupplier(Uri.parse(source.uri)) {
            object : ByteArrayInputStream(contents.toByteArray()) {
                override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                    reads++
                    return super.read(buffer, offset, length)
                }
            }
        }
        ExportOs.afterWrite = {
            runBlocking { assertTrue(manager.replaceSessionMountScope("export-owner", emptySet())) }
        }

        assertEquals(WorkspaceManager.FileExportResult.INCOMPLETE, fixture.export(source))
        assertEquals(contents.take(64 * 1024), fixture.output.readText())
        assertEquals(1, reads)
        assertFalse(fixture.deleted.get())
    }

    @Test
    @Config(shadows = [ExportOs::class])
    fun exportDoesNotOverwriteBytesWrittenAfterTheLastSizeCheck() = runTest {
        val fixture = ExportDestination()
        val source = prepareExportForOwner()
        ExportOs.beforeWrite = { fixture.output.appendText("external") }

        assertEquals(WorkspaceManager.FileExportResult.INCOMPLETE, fixture.export(source))
        assertEquals("externaloriginal", fixture.output.readText())
        assertFalse(fixture.deleted.get())
    }

    @Test
    @Config(shadows = [ExportOs::class])
    fun exportProtectsExistingAndExternallyFilledTargets() = runTest {
        val fixture = ExportDestination()
        val source = prepareExportForOwner()
        fixture.output.writeText("existing")
        assertEquals(WorkspaceManager.FileExportResult.CONFLICT, fixture.export(source))
        assertEquals(listOf("rw"), fixture.modes)
        assertEquals("existing", fixture.output.readText())

        fixture.output.writeText("")
        fixture.onRecheck = { fixture.output.writeText("external") }
        assertEquals(WorkspaceManager.FileExportResult.CONFLICT, fixture.export(source))
        assertEquals(listOf("rw", "rw", "rw"), fixture.modes)
        assertEquals("external", fixture.output.readText())
        assertFalse(fixture.deleted.get())
    }

    @Test
    @Config(shadows = [ExportOs::class])
    fun exportRequiresAValidSingleTargetResultEvenForAnExistingEmptyDocument() = runTest {
        val fixture = ExportDestination()
        val source = prepareExportForOwner()
        assertNull(exportSelection(source, fixture.uri, Intent.FLAG_GRANT_READ_URI_PERMISSION))
        assertTrue(fixture.modes.isEmpty())

        assertEquals(WorkspaceManager.FileExportResult.SAVED, fixture.export(source))
        assertEquals("original", fixture.output.readText())
        assertFalse(fixture.deleted.get())
    }

    @Test
    @Config(shadows = [ExportOs::class])
    fun exportNeverCallsDeleteEvenIfTheProviderWouldRefuseIt() = runTest {
        val fixture = ExportDestination()
        val source = prepareExportForOwner()
        fixture.onOpenReadback = { fixture.output.writeText("tampered") }

        assertEquals(WorkspaceManager.FileExportResult.INCOMPLETE, fixture.export(source))
        assertEquals(listOf("rw", "rw", "rw"), fixture.modes)
        assertEquals("tampered", fixture.output.readText())
        assertFalse(fixture.deleted.get())
    }

    @Test
    @Config(shadows = [ExportOs::class])
    fun exportRejectsReplacementOfTheTargetBetweenOpeningHandles() = runTest {
        val fixture = ExportDestination()
        val source = prepareExportForOwner()
        fixture.onRecheck = { fixture.identity++ }

        assertEquals(WorkspaceManager.FileExportResult.CONFLICT, fixture.export(source))
        assertEquals(0L, fixture.output.length())
        assertFalse(fixture.deleted.get())
    }

    @Test
    @Config(shadows = [ExportOs::class])
    fun exportRejectsAnIdenticalMountRecordReaddedUnderTheSameIdWithoutASession() = runTest {
        val fixture = ExportDestination()
        val mount = mountReadOnly()
        val original = File(externalDir, "from-docs.txt").apply { writeText("original") }
        val source = requireNotNull(manager.prepareFileExport("docs:/from-docs.txt", null))
        assertTrue(manager.removeMount(mount.id))
        assertTrue(manager.upsertMount(mount) is WorkspaceMountStore.MountStoreResult.Success)
        original.writeText("replacement")

        assertEquals(WorkspaceManager.FileExportResult.INCOMPLETE, fixture.export(source))
        assertTrue(fixture.modes.isEmpty())
        assertEquals(0L, fixture.output.length())
        assertEquals("replacement", original.readText())
    }

    @Test
    @Config(sdk = [26])
    fun exportOnAndroidEightNeverOpensTheDestination() = runTest {
        assertFalse(manager.canExportFiles)
        val fixture = ExportDestination()
        val source = prepareExportForOwner()
        assertEquals(WorkspaceManager.FileExportResult.INCOMPLETE, fixture.export(source))
        assertTrue(fixture.modes.isEmpty())
        assertFalse(fixture.deleted.get())
    }

    private class LegacyAppendFixture(override val available: Boolean = true) : LegacyExportAppend {
        val calls = mutableListOf<Boolean>()
        var reject = false
        var firstHandle: ParcelFileDescriptor? = null

        override fun check(handle: ParcelFileDescriptor, enable: Boolean): Boolean {
            check(available)
            if (firstHandle == null) firstHandle = handle
            check(firstHandle === handle)
            calls.add(enable)
            val record = ExportOs.handles.getValue(handle.fileDescriptor)
            if (reject || record.flags and OsConstants.O_ACCMODE != OsConstants.O_RDWR) return false
            if (enable) record.flags = record.flags or OsConstants.O_APPEND
            return record.flags and OsConstants.O_APPEND != 0
        }
    }

    @Test
    @Config(sdk = [26], shadows = [ExportOs::class])
    fun legacyExportRechecksTheSameHandleForEveryBlockAndReadsBack() = runTest {
        val fixture = ExportDestination()
        val append = LegacyAppendFixture()
        manager = WorkspaceManager(context, FakeTreeGrants(TREE_READ), legacyAppend = append)
        assertTrue(manager.canExportFiles)
        val bytes = "a".repeat(64 * 1024 + 1)
        assertEquals(WorkspaceManager.OpResult.Success, manager.writeFile("large.txt", bytes))
        val source = requireNotNull(manager.prepareFileExport("large.txt", null))
        registerLocalExportStream(source)
        assertEquals(WorkspaceManager.FileExportResult.SAVED, fixture.export(source))
        assertEquals(listOf(true, false, false), append.calls)
        assertEquals(listOf("rw", "rw", "rw", "r"), fixture.modes)
        assertEquals(bytes, fixture.output.readText())
        assertFalse(fixture.deleted.get())
    }

    @Test
    @Config(sdk = [26], shadows = [ExportOs::class])
    fun legacyExportRefusesReadOnlyOrRejectedAppendWithoutWriting() = runTest {
        val fixture = ExportDestination()
        for (readOnly in listOf(true, false)) {
            val append = LegacyAppendFixture().apply { reject = !readOnly }
            manager = WorkspaceManager(context, FakeTreeGrants(TREE_READ), legacyAppend = append)
            ExportOs.accessMode = if (readOnly) OsConstants.O_RDONLY else OsConstants.O_RDWR
            val source = prepareExportForOwner()
            assertEquals(WorkspaceManager.FileExportResult.INCOMPLETE, fixture.export(source))
            assertEquals(listOf(true), append.calls)
            assertEquals(0L, fixture.output.length())
            assertFalse(fixture.deleted.get())
        }
    }

    @Test
    @Config(sdk = [28], shadows = [ExportOs::class])
    fun legacyExportLosingAppendStopsBeforeTheSecondWrite() = runTest {
        val fixture = ExportDestination()
        val append = LegacyAppendFixture()
        manager = WorkspaceManager(context, FakeTreeGrants(TREE_READ), legacyAppend = append)
        val contents = "a".repeat(64 * 1024 + 1)
        assertEquals(WorkspaceManager.OpResult.Success, manager.writeFile("large.txt", contents))
        val source = requireNotNull(manager.prepareFileExport("large.txt", null))
        registerLocalExportStream(source)
        ExportOs.afterWrite = {
            val fd = requireNotNull(append.firstHandle).fileDescriptor
            ExportOs.handles.getValue(fd).flags = OsConstants.O_RDWR
        }
        assertEquals(WorkspaceManager.FileExportResult.INCOMPLETE, fixture.export(source))
        assertEquals(contents.take(64 * 1024), fixture.output.readText())
        assertEquals(listOf(true, false, false), append.calls)
        assertFalse(fixture.deleted.get())
    }

    @Test
    @Config(sdk = [26], shadows = [ExportOs::class])
    fun legacyExportPreservesConcurrentBytesAndDetectsMismatch() = runTest {
        val fixture = ExportDestination()
        val append = LegacyAppendFixture()
        manager = WorkspaceManager(context, FakeTreeGrants(TREE_READ), legacyAppend = append)
        val source = prepareExportForOwner()
        ExportOs.beforeWrite = { fixture.output.appendText("external") }
        assertEquals(WorkspaceManager.FileExportResult.INCOMPLETE, fixture.export(source))
        assertEquals("externaloriginal", fixture.output.readText())
        assertEquals(listOf("rw", "rw"), fixture.modes)
        assertTrue(ExportOs.syncedFd === ExportOs.writtenFd)
        assertFalse(fixture.deleted.get())
    }

    @Test
    @Config(sdk = [28], shadows = [ExportOs::class])
    fun legacyPdfExportRequiresCapabilityAndAuthorization() = runTest {
        val fixture = ExportDestination()
        val unavailable = pdfSnapshot(LegacyAppendFixture(available = false))
        assertFalse(manager.canExportFiles)
        assertEquals(WorkspaceManager.FileExportResult.INCOMPLETE, fixture.pdf(unavailable))
        assertTrue(fixture.modes.isEmpty())
        val append = LegacyAppendFixture()
        val snapshot = pdfSnapshot(append)
        fixture.onOpenWritable = {
            runBlocking { assertTrue(manager.replaceSessionMountScope(snapshot.card.sessionId, emptySet())) }
        }
        assertEquals(WorkspaceManager.FileExportResult.INCOMPLETE, fixture.pdf(snapshot))
        assertTrue(append.calls.isEmpty())
        assertEquals(0L, fixture.output.length())
        assertFalse(fixture.deleted.get())
    }

    @Test
    @Config(sdk = [26], shadows = [ExportOs::class])
    fun legacyPdfExportVerifiesTheDestinationDigest() = runTest {
        val fixture = ExportDestination()
        val append = LegacyAppendFixture()
        val snapshot = pdfSnapshot(append)
        fixture.onOpenReadback = { fixture.output.writeText("corrupted") }
        assertEquals(WorkspaceManager.FileExportResult.INCOMPLETE, fixture.pdf(snapshot))
        assertEquals(listOf(true, false), append.calls)
        assertEquals(listOf("rw", "rw", "rw"), fixture.modes)
        assertEquals("corrupted", fixture.output.readText())
        assertFalse(fixture.deleted.get())
    }

    @Test
    @Config(shadows = [ExportOs::class])
    fun modernExportUsesPublicFlagsEvenWithoutTheLegacyBridge() = runTest {
        val fixture = ExportDestination()
        val append = LegacyAppendFixture(available = false)
        manager = WorkspaceManager(context, FakeTreeGrants(TREE_READ), legacyAppend = append)
        assertTrue(manager.canExportFiles)
        assertEquals(WorkspaceManager.FileExportResult.SAVED, fixture.export(prepareExportForOwner()))
        assertTrue(append.calls.isEmpty())
        assertEquals("original", fixture.output.readText())
    }

    @Test
    @Config(shadows = [ExportOs::class])
    fun exportRefusesWrongHandleFlagsAndIgnoredAppend() = runTest {
        val fixture = ExportDestination()
        val source = prepareExportForOwner()
        ExportOs.accessMode = OsConstants.O_RDONLY
        assertEquals(WorkspaceManager.FileExportResult.INCOMPLETE, fixture.export(source))
        ExportOs.accessMode = OsConstants.O_RDWR
        ExportOs.acceptAppend = false
        assertEquals(WorkspaceManager.FileExportResult.INCOMPLETE, fixture.export(source))
        assertEquals(0L, fixture.output.length())
        assertFalse(fixture.deleted.get())
    }

    private suspend fun restrictedSource(fixture: ExportDestination): WorkspaceManager.ExportSource {
        manager = WorkspaceManager(context, FakeTreeGrants(TREE_READ))
        assertTrue(manager.registerSafDirectory(fixture.tree, "docs", "Docs") is WorkspaceMountStore.MountStoreResult.Success)
        val entry = WorkspaceManager.WorkspaceEntry("one.txt", "docs:/one.txt", false, 7, 1234,
            mountId = "docs", mountRelativePath = "one.txt")
        val version = requireNotNull(manager.processingSource(entry)).version
        assertEquals(Hashing.sha256Hex("allowed".toByteArray()), version.sha256)
        assertTrue(manager.recordFileAccess(version, "single", "restricted"))
        val source = requireNotNull(manager.prepareFileExport(version.path, "restricted"))
        fixture.sourceOpens = 0
        return source
    }

    private fun assertNoStagingFile() {
        assertTrue(requireNotNull(context.cacheDir.list()).none { it.startsWith("workspace-export-") })
    }

    @Test
    @Config(shadows = [ExportOs::class])
    fun restrictedExportNeverDisclosesTheMiddleVersion() = runTest {
        val fixture = ExportDestination()
        val source = restrictedSource(fixture)
        for (wrong in listOf("private", "allow", "allowed-extra")) {
            fixture.sourceOpens = 0
            fixture.sourceText = { if (it == 2) wrong else "allowed" }
            assertEquals(WorkspaceManager.FileExportResult.INCOMPLETE, fixture.export(source))
            assertEquals(2, fixture.sourceOpens)
            assertEquals("allowed", requireNotNull(context.contentResolver.openInputStream(fixture.document))
                .bufferedReader().use { it.readText() })
            assertEquals(3, fixture.sourceOpens)
            assertFalse("rw" in fixture.modes)
            assertEquals(0L, fixture.output.length())
            assertFalse(fixture.deleted.get())
            assertNoStagingFile()
        }
    }

    @Test
    @Config(shadows = [ExportOs::class])
    fun restrictedExportSendsOnlyTheValidatedSnapshot() = runTest {
        val fixture = ExportDestination()
        val source = restrictedSource(fixture)
        fixture.onOpenWritable = { File(externalDir, "source-2").writeText("private") }
        assertEquals(WorkspaceManager.FileExportResult.SAVED, fixture.export(source))
        assertEquals("allowed", fixture.output.readText())
        assertEquals(listOf("rw", "rw", "rw", "r"), fixture.modes)
        assertNoStagingFile()
    }

    @Test
    @Config(shadows = [ExportOs::class])
    fun restrictedExportCancellationClosesTheVerifiedSnapshot() = runTest {
        val fixture = ExportDestination()
        val source = restrictedSource(fixture)
        val opening = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        fixture.onOpenWritable = {
            opening.complete(Unit)
            runBlocking { release.await() }
        }
        val pending = async { fixture.export(source) }
        try {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                kotlinx.coroutines.withTimeout(5000) { opening.await() }
            }
            pending.cancel()
        } finally {
            release.complete(Unit)
        }
        pending.join()
        assertTrue(pending.isCancelled)
        assertEquals(0L, fixture.output.length())
        assertFalse(fixture.deleted.get())
        assertNoStagingFile()
    }

    @Test
    @Config(shadows = [ExportOs::class])
    fun restrictedExportRefusesDocumentIdAndInodeAliases() = runTest {
        val fixture = ExportDestination()
        val source = restrictedSource(fixture)
        val alias = DocumentsContract.buildDocumentUri(requireNotNull(fixture.uri.authority), "source")
        assertEquals(WorkspaceManager.FileExportResult.CONFLICT,
            manager.exportToNewDocument(requireNotNull(exportSelection(source, alias))))
        fixture.identity = 812L
        assertEquals(WorkspaceManager.FileExportResult.CONFLICT, fixture.export(source))
        assertEquals(listOf("rw"), fixture.modes)
        assertFalse(fixture.deleted.get())
    }

    private suspend fun pdfSnapshot(append: LegacyExportAppend = NativeExportAppend): WorkspaceManager.ArtifactPdfSnapshot {
        val bytes = "%PDF-test".toByteArray()
        val file = WorkspaceFileArtifact("test.pdf", "test.pdf", "application/pdf", bytes.size.toLong(),
            contentSha256 = Hashing.sha256Hex(bytes))
        val card = ArtifactEntity("a", "pdf-owner", "msg", "PDF", WORKSPACE_FILE_ARTIFACT_TYPE, file.encode())
        val dao = java.lang.reflect.Proxy.newProxyInstance(ArtifactDao::class.java.classLoader, arrayOf(ArtifactDao::class.java)) {
            _, method, args ->
            check(method.name == "getById" && args?.first() == card.id)
            card
        }
        manager = WorkspaceManager(
            context, AndroidWorkspaceTreeGrants(context.contentResolver),
            ArtifactRepository(requireNotNull(dao as? ArtifactDao)), legacyAppend = append,
        )
        assertTrue(manager.replaceSessionMountScope(card.sessionId, setOf("main")))
        File(manager.rootDir, file.path).apply { parentFile?.mkdirs(); writeBytes(bytes) }
        return requireNotNull(manager.readArtifactPdf(card, file, 1024))
    }

    private suspend fun ExportDestination.pdf(snapshot: WorkspaceManager.ArtifactPdfSnapshot): WorkspaceManager.FileExportResult {
        resetOpens()
        return manager.exportArtifactPdf(snapshot, requireNotNull(exportSelection(requireNotNull(snapshot.exportSource), uri)))
    }

    @Test
    @Config(shadows = [ExportOs::class])
    fun pdfExportRevokedBeforeWritingPreservesExistingDocument() = runTest {
        val fixture = ExportDestination()
        val snapshot = pdfSnapshot()
        fixture.output.writeText("existing")
        assertTrue(manager.replaceSessionMountScope(snapshot.card.sessionId, emptySet()))
        assertEquals(WorkspaceManager.FileExportResult.INCOMPLETE, fixture.pdf(snapshot))
        assertTrue(fixture.modes.isEmpty())
        assertFalse(fixture.deleted.get())
        assertEquals("existing", fixture.output.readText())
    }

    @Test
    @Config(shadows = [ExportOs::class])
    fun pdfExportRejectsAliasesNonemptyTargetsAndExternalWrites() = runTest {
        val fixture = ExportDestination()
        val snapshot = pdfSnapshot()
        ExportOs.sourceAlias = fixture.identity
        assertEquals(WorkspaceManager.FileExportResult.CONFLICT, fixture.pdf(snapshot))
        ExportOs.sourceAlias = null
        fixture.output.writeText("existing")
        assertEquals(WorkspaceManager.FileExportResult.CONFLICT, fixture.pdf(snapshot))
        assertEquals("existing", fixture.output.readText())
        fixture.output.writeText("")
        fixture.onRecheck = { fixture.output.writeText("external") }
        assertEquals(WorkspaceManager.FileExportResult.CONFLICT, fixture.pdf(snapshot))
        assertEquals("external", fixture.output.readText())
        assertFalse(fixture.deleted.get())
    }

    @Test
    @Config(shadows = [ExportOs::class])
    fun pdfExportChecksBothPreviewAndReadbackBytes() = runTest {
        val fixture = ExportDestination()
        val snapshot = pdfSnapshot()
        assertEquals(WorkspaceManager.FileExportResult.SAVED, fixture.pdf(snapshot))
        assertArrayEquals(snapshot.bytes, fixture.output.readBytes())
        fixture.output.writeText("")
        fixture.onOpenReadback = { fixture.output.writeText("corrupted") }
        assertEquals(WorkspaceManager.FileExportResult.INCOMPLETE, fixture.pdf(snapshot))
        assertEquals("corrupted", fixture.output.readText())
        fixture.output.writeText("")
        snapshot.bytes[0] = 0
        assertEquals(WorkspaceManager.FileExportResult.INCOMPLETE, fixture.pdf(snapshot))
        assertEquals(0L, fixture.output.length())
        assertFalse(fixture.deleted.get())
    }

    @Test
    @Config(shadows = [ExportOs::class])
    fun pdfExportCancellationNeverDeletesAnExternallyFilledDocument() = runTest {
        val fixture = ExportDestination()
        val snapshot = pdfSnapshot()
        val opening = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        fixture.onOpenWritable = {
            fixture.output.writeText("external")
            opening.complete(Unit)
            runBlocking { release.await() }
        }
        val pending = async { fixture.pdf(snapshot) }
        try {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                kotlinx.coroutines.withTimeout(5000) { opening.await() }
            }
            pending.cancel()
        } finally {
            release.complete(Unit)
        }
        pending.join()
        assertTrue(pending.isCancelled)
        assertEquals("external", fixture.output.readText())
        assertFalse(fixture.deleted.get())
    }

    @Test
    @Config(shadows = [ExportOs::class])
    fun exportReportsRetainedBytesWhenReadbackIsDenied() = runTest {
        val fixture = ExportDestination()
        val source = prepareExportForOwner()
        fixture.onOpenReadback = { throw SecurityException("Readback denied") }
        assertEquals(WorkspaceManager.FileExportResult.INCOMPLETE, fixture.export(source))
        assertEquals("original", fixture.output.readText())
        assertFalse(fixture.deleted.get())
    }

    @Test
    @Config(shadows = [ExportOs::class])
    fun pdfExportRejectsRegrantAndRevocationDuringWritableOpen() = runTest {
        val fixture = ExportDestination()
        val snapshot = pdfSnapshot()
        fixture.onOpenWritable = {
            runBlocking { assertTrue(manager.replaceSessionMountScope(snapshot.card.sessionId, emptySet())) }
        }
        assertEquals(WorkspaceManager.FileExportResult.INCOMPLETE, fixture.pdf(snapshot))
        assertEquals(listOf("rw"), fixture.modes)
        assertTrue(manager.replaceSessionMountScope(snapshot.card.sessionId, setOf("main")))
        assertEquals(WorkspaceManager.FileExportResult.INCOMPLETE, fixture.pdf(snapshot))
        assertEquals(listOf("rw"), fixture.modes)
        assertEquals(0L, fixture.output.length())
        assertFalse(fixture.deleted.get())
    }

    @Test
    @Config(shadows = [ExportOs::class])
    fun exportSameDeviceViewControl() = runTest {
        val fixture = ExportDestination()
        val source = prepareExportForOwner()
        assertEquals(WorkspaceManager.FileExportResult.SAVED, fixture.export(source))
        assertEquals("original", fixture.output.readText())
        assertFalse(fixture.deleted.get())
    }

    @Test
    @Config(shadows = [ExportOs::class])
    fun exportAllowsDistinctReadAndWriteDeviceViewsWithStableWritableIdentity() = runTest {
        val fixture = ExportDestination().apply { writableDevice = 2L }
        val source = prepareExportForOwner()
        assertEquals(WorkspaceManager.FileExportResult.SAVED, fixture.export(source))
        assertEquals("original", fixture.output.readText())
        assertEquals(listOf("rw", "rw", "rw", "r"), fixture.modes)
        assertFalse(fixture.deleted.get())
    }

    @Test
    @Config(sdk = [26], shadows = [ExportOs::class])
    fun legacyPdfExportAllowsDifferentDeviceViews() = runTest {
        val fixture = ExportDestination().apply { writableDevice = 2L }
        val append = LegacyAppendFixture()
        val snapshot = pdfSnapshot(append)
        assertEquals(WorkspaceManager.FileExportResult.SAVED, fixture.pdf(snapshot))
        assertEquals(listOf(true, false), append.calls)
        assertArrayEquals(snapshot.bytes, fixture.output.readBytes())
        assertEquals(listOf("rw", "rw", "rw", "r"), fixture.modes)
        assertFalse(fixture.deleted.get())
    }

    @Test
    @Config(shadows = [ExportOs::class])
    fun exportRefusesPossibleLocalAliasAcrossMountViews() = runTest {
        val fixture = ExportDestination().apply {
            readDevice = 2L
            writableDevice = 2L
        }
        val source = prepareExportForOwner()
        ExportOs.sourceAlias = fixture.identity
        assertEquals(WorkspaceManager.FileExportResult.CONFLICT, fixture.export(source))
        assertEquals("original", File(manager.rootDir, source.path).readText())
        assertEquals(0L, fixture.output.length())
        assertFalse(fixture.deleted.get())
    }

    @Test
    @Config(shadows = [ExportOs::class])
    fun restrictedExportRefusesPossibleSourceAliasAcrossMountViews() = runTest {
        val fixture = ExportDestination().apply {
            readDevice = 2L
            writableDevice = 2L
            identity = 812L
        }
        val source = restrictedSource(fixture)
        assertEquals(WorkspaceManager.FileExportResult.CONFLICT, fixture.export(source))
        assertEquals(0L, fixture.output.length())
        assertFalse(fixture.deleted.get())
        assertNoStagingFile()
    }

    @Test
    @Config(shadows = [ExportOs::class])
    fun exportRejectsChangedDeviceWithSameInodeOnWritableRecheck() = runTest {
        val fixture = ExportDestination()
        fixture.onRecheck = { fixture.writableDevice++ }
        assertEquals(WorkspaceManager.FileExportResult.CONFLICT, fixture.export(prepareExportForOwner()))
        assertEquals(listOf("rw", "rw"), fixture.modes)
        assertNull(ExportOs.writtenFd)
        assertEquals(0L, fixture.output.length())
        assertFalse(fixture.deleted.get())
    }

    @Test
    @Config(shadows = [ExportOs::class])
    fun exportRejectsReplacedUriEvenWithIdenticalBytesAfterClose() = runTest {
        val fixture = ExportDestination()
        fixture.onOpenReadback = { fixture.identity++ }
        assertEquals(WorkspaceManager.FileExportResult.INCOMPLETE, fixture.export(prepareExportForOwner()))
        assertTrue(ExportOs.readAfterSync)
        assertEquals("original", fixture.output.readText())
        assertFalse(fixture.deleted.get())
    }

    @Test
    @Config(shadows = [ExportOs::class])
    fun exportStopsBeforeWritingWhenEitherEmptyProbeFindsBytes() = runTest {
        val fixture = ExportDestination()
        val source = prepareExportForOwner()
        ExportOs.injectPread = 1
        assertEquals(WorkspaceManager.FileExportResult.CONFLICT, fixture.export(source))
        assertEquals(listOf("rw"), fixture.modes)
        ExportOs.injectPread = null
        fixture.onRecheck = { ExportOs.injectPread = 1 }
        assertEquals(WorkspaceManager.FileExportResult.CONFLICT, fixture.export(source))
        assertEquals(listOf("rw", "rw", "rw"), fixture.modes)
        assertNull(ExportOs.writtenFd)
        assertEquals(0L, fixture.output.length())
        assertFalse(fixture.deleted.get())
    }

    @Test
    @Config(shadows = [ExportOs::class])
    fun exportRejectsTamperOnTheOriginalHandleBeforeReopening() = runTest {
        val fixture = ExportDestination()
        ExportOs.sync = { fixture.output.writeText("tampered") }
        assertEquals(WorkspaceManager.FileExportResult.INCOMPLETE, fixture.export(prepareExportForOwner()))
        assertTrue(ExportOs.readAfterSync)
        assertEquals(listOf("rw", "rw"), fixture.modes)
        assertEquals("tampered", fixture.output.readText())
        assertFalse(fixture.deleted.get())
    }

    @Test
    @Config(shadows = [ExportOs::class])
    fun exportRejectsSyncFailureAndKeepsTheBytes() = runTest {
        val fixture = ExportDestination()
        ExportOs.sync = { throw IOException("Sync refused") }
        assertEquals(WorkspaceManager.FileExportResult.INCOMPLETE, fixture.export(prepareExportForOwner()))
        assertFalse(ExportOs.readAfterSync)
        assertEquals("original", fixture.output.readText())
        assertFalse(fixture.deleted.get())
    }

    @Test
    @Config(shadows = [ExportOs::class])
    fun exportRevalidatesAfterWritableRecheckAndBeforeFirstWrite() = runTest {
        val fixture = ExportDestination()
        val source = prepareExportForOwner()
        fixture.onRecheck = {
            runBlocking { assertTrue(manager.replaceSessionMountScope("export-owner", emptySet())) }
        }
        assertEquals(WorkspaceManager.FileExportResult.INCOMPLETE, fixture.export(source))
        assertEquals(listOf("rw", "rw"), fixture.modes)
        assertNull(ExportOs.writtenFd)
        assertEquals(0L, fixture.output.length())
        assertFalse(fixture.deleted.get())
    }

    @Test
    @Config(shadows = [ExportOs::class])
    fun exportRevalidatesAfterSyncAndBeforeReadingBack() = runTest {
        val fixture = ExportDestination()
        val source = prepareExportForOwner()
        ExportOs.sync = {
            runBlocking { assertTrue(manager.replaceSessionMountScope("export-owner", emptySet())) }
        }
        assertEquals(WorkspaceManager.FileExportResult.INCOMPLETE, fixture.export(source))
        assertFalse(ExportOs.readAfterSync)
        assertEquals("original", fixture.output.readText())
        assertFalse(fixture.deleted.get())
    }

    @Test
    @Config(shadows = [ExportOs::class])
    fun exportStopsIfTheSourceIsReboundDuringTheTargetRecheck() = runTest {
        val fixture = ExportDestination().apply { writableDevice = 2L }
        val source = prepareExportForOwner()
        fixture.onRecheck = { ExportOs.sourceAlias = fixture.identity }
        assertEquals(WorkspaceManager.FileExportResult.INCOMPLETE, fixture.export(source))
        assertNull(ExportOs.writtenFd)
        assertEquals(0L, fixture.output.length())
        assertEquals("original", File(manager.rootDir, source.path).readText())
        assertFalse(fixture.deleted.get())
    }

    @Test
    @Config(shadows = [ExportOs::class])
    fun exportRefusesDifferentWritableDeviceAfterCloseDespiteSameInodeAndBytes() = runTest {
        val fixture = ExportDestination()
        fixture.onOpenReadback = { fixture.writableDevice++ }
        assertEquals(WorkspaceManager.FileExportResult.INCOMPLETE, fixture.export(prepareExportForOwner()))
        assertTrue(ExportOs.readAfterSync)
        assertEquals(listOf("rw", "rw", "rw"), fixture.modes)
        assertEquals("original", fixture.output.readText())
        assertFalse(fixture.deleted.get())
    }

    @Test
    @Config(shadows = [ExportOs::class])
    fun pdfExportRefusesPossibleSourceAliasFromAnotherMountView() = runTest {
        val fixture = ExportDestination().apply { writableDevice = 2L }
        val snapshot = pdfSnapshot()
        ExportOs.sourceAlias = fixture.identity
        assertEquals(WorkspaceManager.FileExportResult.CONFLICT, fixture.pdf(snapshot))
        assertNull(ExportOs.writtenFd)
        assertEquals(0L, fixture.output.length())
        assertArrayEquals(snapshot.bytes, File(manager.rootDir, snapshot.file.path).readBytes())
        assertFalse(fixture.deleted.get())
    }

    @Test
    @Config(shadows = [ExportOs::class])
    fun exportReadsTheSelectedUriAcrossDifferentDeviceViews() = runTest {
        val fixture = ExportDestination().apply {
            writableDevice = 2L
            visibleFile = File(externalDir, "visible.txt").apply { writeText("original") }
        }
        assertEquals(WorkspaceManager.FileExportResult.SAVED, fixture.export(prepareExportForOwner()))
        assertEquals(listOf("rw", "rw", "rw", "r"), fixture.modes)
        assertEquals("original", fixture.output.readText())
        assertEquals("original", fixture.visibleFile.readText())
        assertFalse(fixture.deleted.get())
    }

    @Test
    @Config(shadows = [ExportOs::class])
    fun exportRejectsDeniedVisibleReadAndLeavesCopyIntact() = runTest {
        val fixture = ExportDestination()
        fixture.onOpenVisible = { throw SecurityException("Read denied") }
        assertEquals(WorkspaceManager.FileExportResult.INCOMPLETE, fixture.export(prepareExportForOwner()))
        assertEquals(listOf("rw", "rw", "rw", "r"), fixture.modes)
        assertEquals("original", fixture.output.readText())
        assertFalse(fixture.deleted.get())
    }

    @Test
    @Config(shadows = [ExportOs::class])
    fun exportRejectsStaleVisibleBytesOfSameLength() = runTest {
        checkVisibleMismatch("previous")
    }

    @Test
    @Config(shadows = [ExportOs::class])
    fun exportRejectsShortVisibleRead() = runTest {
        checkVisibleMismatch("origina")
    }

    @Test
    @Config(shadows = [ExportOs::class])
    fun exportRejectsTrailingVisibleByte() = runTest {
        checkVisibleMismatch("original!")
    }

    private suspend fun checkVisibleMismatch(visible: String) {
        val fixture = ExportDestination().apply {
            writableDevice = 2L
            visibleFile = File(externalDir, "visible.txt").apply { writeText(visible) }
        }
        val source = prepareExportForOwner()
        assertEquals(WorkspaceManager.FileExportResult.INCOMPLETE, fixture.export(source))
        assertEquals(listOf("rw", "rw", "rw", "r"), fixture.modes)
        assertTrue(ExportOs.readAfterSync)
        assertEquals("original", File(manager.rootDir, source.path).readText())
        assertEquals("original", fixture.output.readText())
        assertEquals(visible, fixture.visibleFile.readText())
        assertFalse(fixture.deleted.get())
    }

    @Test
    @Config(sdk = [26], shadows = [ExportOs::class])
    fun legacyPdfRejectsStaleVisibleBytesWithValidWritableReadback() = runTest {
        val fixture = ExportDestination().apply {
            writableDevice = 2L
            visibleFile = File(externalDir, "old.pdf").apply { writeText("%PDF-prev") }
        }
        val snapshot = pdfSnapshot(LegacyAppendFixture())
        assertEquals(WorkspaceManager.FileExportResult.INCOMPLETE, fixture.pdf(snapshot))
        assertEquals(listOf("rw", "rw", "rw", "r"), fixture.modes)
        assertArrayEquals(snapshot.bytes, fixture.output.readBytes())
        assertEquals("%PDF-prev", fixture.visibleFile.readText())
        assertFalse(fixture.deleted.get())
    }

    @Test
    @Config(shadows = [ExportOs::class])
    fun exportStopsAfterRevocationDuringBlockedVisibleRead() = runTest {
        checkBlockedVisibleRead(cancel = false)
    }

    @Test
    @Config(shadows = [ExportOs::class])
    fun exportCancelsDuringBlockedVisibleReadAndClosesIt() = runTest {
        checkBlockedVisibleRead(cancel = true)
    }

    private suspend fun checkBlockedVisibleRead(cancel: Boolean) = kotlinx.coroutines.coroutineScope {
        val fixture = ExportDestination()
        val source = prepareExportForOwner()
        val entered = CompletableDeferred<Boolean>()
        val release = CompletableDeferred<Unit>()
        var reads = 0
        var closed = false
        shadowOf(context.contentResolver).registerInputStreamSupplier(fixture.uri) {
            object : ByteArrayInputStream("original".toByteArray()) {
                override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                    reads++
                    entered.complete(true)
                    runBlocking { release.await() }
                    return super.read(buffer, offset, minOf(length, 3))
                }

                override fun close() {
                    closed = true
                    super.close()
                }
            }
        }
        val pending = async { fixture.export(source) }
        pending.invokeOnCompletion { entered.complete(false) }
        try {
            assertTrue("The visible read must start", kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                kotlinx.coroutines.withTimeout(5000) { entered.await() }
            })
            if (cancel) pending.cancel()
            else assertTrue(manager.replaceSessionMountScope("export-owner", emptySet()))
        } finally {
            release.complete(Unit)
        }
        pending.join()
        if (cancel) assertTrue(pending.isCancelled)
        else assertEquals(WorkspaceManager.FileExportResult.INCOMPLETE, pending.await())
        assertTrue(closed)
        assertEquals(1, reads)
        assertEquals("original", fixture.output.readText())
        assertFalse(fixture.deleted.get())
    }

    @Test
    @Config(shadows = [ExportOs::class])
    fun exportRejectsRevocationAtVisibleEof() = runTest {
        val fixture = ExportDestination()
        val source = prepareExportForOwner()
        var eof = false
        shadowOf(context.contentResolver).registerInputStreamSupplier(fixture.uri) {
            object : ByteArrayInputStream("original".toByteArray()) {
                override fun read(): Int {
                    eof = true
                    runBlocking { assertTrue(manager.replaceSessionMountScope("export-owner", emptySet())) }
                    return super.read()
                }
            }
        }
        assertEquals(WorkspaceManager.FileExportResult.INCOMPLETE, fixture.export(source))
        assertTrue(eof)
        assertEquals("original", fixture.output.readText())
        assertFalse(fixture.deleted.get())
    }

    private suspend fun prepareExportForOwner(): WorkspaceManager.ExportSource {
        assertEquals(WorkspaceManager.OpResult.Success, manager.writeFile("report.txt", "original"))
        assertTrue(manager.replaceSessionMountScope("export-owner", setOf("main")))
        val source = requireNotNull(manager.prepareFileExport("report.txt", "export-owner"))
        registerLocalExportStream(source)
        return source
    }

    private fun registerLocalExportStream(source: WorkspaceManager.ExportSource) {
        shadowOf(context.contentResolver).registerInputStreamSupplier(Uri.parse(source.uri)) {
            File(manager.rootDir, source.path).inputStream()
        }
    }

    private fun exportSelection(
        source: WorkspaceManager.ExportSource,
        destination: Uri,
        flags: Int = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
    ): WorkspaceExportSelection? {
        val intent = Intent().setData(destination).addFlags(flags)
        val result = ActivityResultContracts.StartActivityForResult().parseResult(Activity.RESULT_OK, intent)
        return WorkspaceExportSelection.fromResult(source, result)
    }

    @Test
    fun creatingAnEmptyFileNeverTruncatesAnExistingFile() = runTest {
        assertEquals(WorkspaceManager.OpResult.Success, manager.writeFile("notes..draft.txt", "existing notes"))
        assertEquals(WorkspaceManager.OpResult.Success, manager.createEntry("", "other..draft.txt", isDirectory = false))

        val duplicate = manager.createEntry("", "notes..draft.txt", isDirectory = false)

        assertTrue(duplicate is WorkspaceManager.OpResult.Error)
        assertEquals("existing notes", File(manager.rootDir, "notes..draft.txt").readText())
        assertEquals(0L, File(manager.rootDir, "other..draft.txt").length())
    }

    @Test
    fun creatingEntriesRejectsPathNamesAndDoesNotBringBackAMissingFolder() = runTest {
        assertEquals(WorkspaceManager.OpResult.Success, manager.createEntry("", "notes..archive", isDirectory = true))
        for (name in listOf(".", "..", "nested/file", "nested\\file", "main:elsewhere")) {
            assertTrue(manager.createEntry("", name, isDirectory = false) is WorkspaceManager.OpResult.Error)
        }

        assertTrue(manager.createEntry("removed-folder", "file.txt", isDirectory = false) is WorkspaceManager.OpResult.Error)
        assertFalse(File(manager.rootDir, "removed-folder").exists())
        assertTrue(File(manager.rootDir, "notes..archive").isDirectory)
    }

    private inner class ExportDestination {
        private val authority = "io.zer0.muse.test.export"
        val uri: Uri = DocumentsContract.buildDocumentUri(authority, "renamed-copy")
        val output = File(externalDir, "renamed.txt").apply { createNewFile() }
        val deleted = AtomicBoolean()
        val modes = mutableListOf<String>()
        val tree = DocumentsContract.buildTreeDocumentUri(authority, "root")
        val document = DocumentsContract.buildDocumentUriUsingTree(tree, "source")
        var sourceOpens = 0
        var sourceText: (Int) -> String = { "allowed" }
        var readDevice = 1L
        var writableDevice = 1L
        var identity = 714L
        var onOpenWritable: () -> Unit = {}
        var onRecheck: () -> Unit = {}
        private var openCount = 0
        var onOpenReadback: () -> Unit = {}
        var visibleFile: File = output
        var onOpenVisible: () -> Unit = {}

        suspend fun export(source: WorkspaceManager.ExportSource): WorkspaceManager.FileExportResult {
            resetOpens()
            return manager.exportToNewDocument(requireNotNull(exportSelection(source, uri)))
        }

        fun resetOpens() {
            openCount = 0
        }

        init {
            ExportOs.handles.clear()
            ExportOs.sync = {}
            ExportOs.writtenFd = null
            ExportOs.syncedFd = null
            ExportOs.readAfterSync = false
            ExportOs.injectPread = null
            ExportOs.sourceAlias = null
            ExportOs.acceptAppend = true
            ExportOs.accessMode = OsConstants.O_RDWR
            ExportOs.beforeWrite = {}
            ExportOs.afterWrite = {}
            val provider = object : ContentProvider() {
                override fun onCreate(): Boolean = true
                override fun getType(uri: Uri): String = "text/plain"
                override fun query(
                    uri: Uri, projection: Array<out String>?, selection: String?,
                    selectionArgs: Array<out String>?, sortOrder: String?,
                ): Cursor {
                    val columns = requireNotNull(projection)
                    return MatrixCursor(columns).apply {
                        val row = newRow()
                        for (column in columns) row.add(when (column) {
                            DocumentsContract.Document.COLUMN_DOCUMENT_ID -> "source"
                            DocumentsContract.Document.COLUMN_DISPLAY_NAME -> "one.txt"
                            DocumentsContract.Document.COLUMN_MIME_TYPE -> "text/plain"
                            DocumentsContract.Document.COLUMN_SIZE -> 7L
                            DocumentsContract.Document.COLUMN_LAST_MODIFIED -> 1234L
                            else -> error("Unexpected column $column")
                        })
                    }
                }
                override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException()
                override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
                    throw UnsupportedOperationException()
                override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int =
                    throw UnsupportedOperationException()

                override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
                    if (uri == document) {
                        assertEquals("r", mode)
                        val bytes = sourceText(++sourceOpens)
                        val file = File(externalDir, "source-$sourceOpens").apply { writeText(bytes) }
                        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).also {
                            ExportOs.handles[it.fileDescriptor] = ExportOs.Handle(file, 812L)
                        }
                    }
                    assertEquals(this@ExportDestination.uri, uri)
                    val index = ++openCount
                    assertEquals(if (index == 4) "r" else "rw", mode)
                    modes.add(mode)
                    when (index) {
                        1 -> onOpenWritable()
                        2 -> onRecheck()
                        3 -> onOpenReadback()
                        4 -> onOpenVisible()
                        else -> error("Unexpected extra open")
                    }
                    val file = if (mode == "r") visibleFile else output
                    val handle = ParcelFileDescriptor.open(file, ParcelFileDescriptor.parseMode(mode))
                    ExportOs.handles[handle.fileDescriptor] = ExportOs.Handle(
                        file, identity, if (mode == "rw") ExportOs.accessMode else OsConstants.O_RDONLY,
                        if (mode == "rw") writableDevice else readDevice,
                    )
                    return handle
                }

                override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
                    check(method == "android:deleteDocument")
                    deleted.set(true)
                    throw SecurityException("Fixture refuses to delete")
                }
            }
            val info = ProviderInfo().apply {
                applicationInfo = context.applicationInfo
                packageName = context.packageName
                name = provider.javaClass.name
                authority = this@ExportDestination.authority
                exported = true
            }
            val packages = shadowOf(context.packageManager)
            packages.addOrUpdateProvider(info)
            packages.addIntentFilterForProvider(
                ComponentName(info.packageName, info.name),
                IntentFilter(DocumentsContract.PROVIDER_INTERFACE),
            )
            provider.attachInfo(context, info)
            ShadowContentResolver.registerProviderInternal(authority, provider)
        }
    }

    // The host has no Android kernel. Keep the provider modes and bytes real and emulate its descriptor syscalls.
    @Implements(Os::class)
    class ExportOs {
        data class Handle(val file: File, val identity: Long, var flags: Int = 0, val device: Long = 1L)

        companion object {
            val handles = IdentityHashMap<FileDescriptor, Handle>()
            var sourceAlias: Long? = null
            var sync: () -> Unit = {}
            var writtenFd: FileDescriptor? = null
            var syncedFd: FileDescriptor? = null
            var readAfterSync = false
            var injectPread: Int? = null
            var acceptAppend = true
            var accessMode = OsConstants.O_RDWR
            var beforeWrite: () -> Unit = {}
            var afterWrite: () -> Unit = {}

            @JvmStatic @Implementation
            fun stat(path: String): StructStat = StructStat(
                1, sourceAlias ?: 1999, OsConstants.S_IFREG, 1, 0, 0, 0, File(path).length(), 0, 0, 0, 0, 0,
            )

            @JvmStatic @Implementation
            fun fstat(fd: FileDescriptor): StructStat {
                val handle = handles.getValue(fd)
                return StructStat(handle.device, handle.identity, OsConstants.S_IFREG, 1, 0, 0, 0, handle.file.length(), 0, 0, 0, 0, 0)
            }

            @JvmStatic @Implementation
            fun fsync(fd: FileDescriptor) {
                check(handles.containsKey(fd))
                syncedFd = fd
                sync()
            }

            @JvmStatic @Implementation
            fun pread(fd: FileDescriptor, bytes: ByteArray, offset: Int, count: Int, position: Long): Int {
                if (fd === syncedFd) readAfterSync = true
                injectPread?.let { return it }
                return RandomAccessFile(handles.getValue(fd).file, "r").use {
                    it.seek(position)
                    it.read(bytes, offset, count).coerceAtLeast(0)
                }
            }

            @JvmStatic @Implementation
            fun fcntlInt(fd: FileDescriptor, command: Int, argument: Int): Int {
                val handle = handles.getValue(fd)
                if (command == OsConstants.F_GETFL) return handle.flags
                check(command == OsConstants.F_SETFL)
                if (acceptAppend) handle.flags = argument
                return 0
            }

            @JvmStatic @Implementation
            fun write(fd: FileDescriptor, bytes: ByteArray, offset: Int, count: Int): Int {
                val handle = handles.getValue(fd)
                check(handle.flags and OsConstants.O_APPEND != 0)
                writtenFd = fd
                beforeWrite()
                java.io.FileOutputStream(handle.file, true).use { it.write(bytes, offset, count) }
                afterWrite()
                return count
            }

        }
    }

    @Test
    fun scriptRevocationStopsOnlyTheBoundProcessAndDeletesItsUndeliveredOutputs() = runTest {
        val stopped = FakeTerminalProcess()
        val unaffected = FakeTerminalProcess()
        val firstReady = CompletableDeferred<Unit>()
        val secondReady = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val firstFile = File(context.filesDir, "script-revoked-output.txt")
        val secondFile = File(context.filesDir, "script-unaffected-output.txt")
        val first = async {
            WorkspaceScriptScope.execute(context, "first-script") {
                WorkspaceScriptScope.useProcess({ stopped }) { _, scope ->
                    firstFile.writeText("unfinished")
                    requireNotNull(scope).trackOutput(firstFile)
                    firstReady.complete(Unit)
                    finish.await()
                    "First result"
                }
            }
        }
        val second = async {
            WorkspaceScriptScope.execute(context, "second-script") {
                WorkspaceScriptScope.useProcess({ unaffected }) { _, scope ->
                    secondFile.writeText("result")
                    requireNotNull(scope).trackOutput(secondFile)
                    secondReady.complete(Unit)
                    finish.await()
                    "Second result"
                }
            }
        }
        firstReady.await()
        secondReady.await()

        assertTrue(manager.replaceSessionMountScope("first-script", emptySet()))
        assertFalse(stopped.isAlive())
        assertTrue(unaffected.isAlive())
        assertTrue(manager.replaceSessionMountScope("first-script", null))
        finish.complete(Unit)
        assertNull(first.await())
        assertEquals("Second result", second.await())
        assertFalse(firstFile.exists())
        assertTrue(secondFile.exists())
    }

    @Test
    fun aScriptWaitingToLaunchCannotUseAReopenedScopeFromAnOlderInvocation() = runTest {
        val preparing = CompletableDeferred<Unit>()
        val allowLaunch = CompletableDeferred<Unit>()
        val launched = AtomicBoolean(false)
        val old = async {
            WorkspaceScriptScope.execute(context, "old-script") {
                preparing.complete(Unit)
                allowLaunch.await()
                WorkspaceScriptScope.useProcess(
                    launch = {
                        launched.set(true)
                        FakeTerminalProcess(running = false)
                    },
                    collect = { _, _ -> "unexpected output" },
                )
            }
        }
        preparing.await()

        assertTrue(manager.replaceSessionMountScope("old-script", emptySet()))
        assertNull(WorkspaceScriptScope.execute(context, "old-script") { "blocked" })
        assertTrue(manager.replaceSessionMountScope("old-script", null))
        allowLaunch.complete(Unit)

        assertNull(old.await())
        assertFalse(launched.get())
        assertEquals("new invocation", WorkspaceScriptScope.execute(context, "old-script") { "new invocation" })
    }

    @Test
    fun legacyWorkspaceBindingsUpgradeAndKeepTheRevocationTokenOnReopen() = runTest {
        val file = File(context.filesDir, "workspace_session_mounts.json")
        file.writeText("""{"legacy-session":[]}""")
        val store = WorkspaceSessionBindingStore(context)
        assertEquals(emptySet<String>(), store.allowedMountIds("legacy-session"))
        assertTrue(store.replaceScope("legacy-session", null))
        assertEquals(
            WorkspaceOutput.Revoked,
            store.withUnrestrictedOutput("legacy-session", "") { "legacy" },
        )
        assertTrue(store.replaceScope("legacy-session", emptySet()))
        assertTrue(store.replaceScope("legacy-session", null))
        val reopenedStore = WorkspaceSessionBindingStore(context)
        assertEquals(WorkspaceOutput.Revoked, reopenedStore.withUnrestrictedOutput("legacy-session", "") { "old" })
        assertEquals(
            WorkspaceOutput.Delivered("new"),
            WorkspaceScriptScope.execute(context, "legacy-session") {
                val scope = requireNotNull(kotlinx.coroutines.currentCoroutineContext()[WorkspaceScriptScope])
                reopenedStore.withUnrestrictedOutput("legacy-session", scope.authorizationToken) { "new" }
            },
        )
    }

    @Test
    fun revocationWhilePreparingTheScriptResponseDiscardsAlreadyCapturedOutput() = runTest {
        val captured = CompletableDeferred<Unit>()
        val publish = CompletableDeferred<Unit>()
        val output = File(context.filesDir, "script-pending-output.txt")
        val result = async {
            WorkspaceScriptScope.execute(context, "pending-script") {
                WorkspaceScriptScope.useProcess({ FakeTerminalProcess(running = false) }) { _, scope ->
                    output.writeText("private output")
                    requireNotNull(scope).trackOutput(output)
                }
                captured.complete(Unit)
                publish.await()
                "private output"
            }
        }
        captured.await()
        assertTrue(output.exists())
        assertTrue(manager.replaceSessionMountScope("pending-script", emptySet()))
        publish.complete(Unit)

        assertNull(result.await())
        assertFalse(output.exists())
    }

    @Test
    fun previewDoesNotReturnATruncatedCopyOfAnOversizedFile() = runTest {
        assertEquals(WorkspaceManager.OpResult.Success, manager.writeFile("sample.txt", "four"))
        assertNull(manager.readPreviewBytes("sample.txt", maxBytes = 3))
        assertEquals("four", manager.readPreviewBytes("sample.txt", maxBytes = 4)?.decodeToString())
    }

    private class FakeTerminalProcess(stdout: String = "", running: Boolean = true) : Process() {
        private val live = AtomicBoolean(running)
        private val output = ByteArrayInputStream(stdout.encodeToByteArray())

        override fun getOutputStream() = ByteArrayOutputStream()
        override fun getInputStream() = output
        override fun getErrorStream() = ByteArrayInputStream(ByteArray(0))
        override fun waitFor(): Int = exitValue()
        override fun exitValue(): Int {
            if (isAlive()) throw IllegalThreadStateException("Process is still running")
            return 0
        }
        override fun isAlive(): Boolean = live.get()
        override fun destroy() {
            live.set(false)
        }
        override fun destroyForcibly(): Process = apply { destroy() }
    }

    private class FakeTreeGrants(var offered: Int) : WorkspaceTreeGrants {
        var held = 0
        var rejectRelease = false
        var releaseCalls = 0
        var afterRelease: () -> Unit = {}

        var failAfterPersist = false
        private var persisted = false
        override fun modes(uri: Uri): Int {
            if (persisted && failAfterPersist) {
                failAfterPersist = false
                persisted = false
                throw SecurityException("Readback unavailable")
            }
            return held
        }

        override fun persist(uri: Uri, modes: Int) {
            if ((modes and offered) != modes) throw SecurityException("Requested modes unavailable")
            held = held or modes
            persisted = true
        }

        override fun release(uri: Uri, modes: Int) {
            releaseCalls++
            if (rejectRelease) throw SecurityException("Release failed")
            held = held and modes.inv()
            afterRelease()
        }
    }

    @Test
    fun builtInToolOutputsMountIsListedReadOnly() = runTest {
        val mounts = manager.mounts()
        val toolOutputs = mounts.first { it.id == WorkspaceMountStore.TOOL_OUTPUTS_MOUNT_ID }
        assertTrue("内置工具输出挂载应可列出", toolOutputs.canList)
        assertTrue("内置工具输出挂载应可读取", toolOutputs.canRead)
        assertTrue("内置工具输出挂载不可写", toolOutputs.isReadOnly)
        assertTrue("内置挂载应标记为系统项", toolOutputs.system)
    }

    @Test
    fun defaultRootViewListsToolOutputsMount() = runTest {
        val result = manager.listDir("")
        assertTrue("列默认根目录应成功: $result", result is WorkspaceManager.ListResult.Success)
        val paths = (result as WorkspaceManager.ListResult.Success).entries.map { it.relativePath }
        assertTrue("默认根视图应包含工具输出挂载: $paths", paths.contains("tool_outputs:/"))
    }

    /**
     * 条目必须自带「自己在哪块挂载上」。
     *
     * 删除确认的文案分流全押在这三个字段上：默认工作区里删的多半是导入副本，
     * 用户自己挂进来的目录删下去就是手机上的原文件。界面拿不到这个信息，
     * 就只能用一句「不可撤销」把两种相反的风险说成同一件事。
     */
    @Test
    fun entriesCarryTheirMountIdentity() = runTest {
        File(manager.rootDir, "note.txt").writeText("导入副本示例", Charsets.UTF_8)
        val mount = WorkspaceMount(
            id = "photos",
            label = "相册",
            provider = MountProvider.LOCAL,
            rootPath = externalDir.absolutePath,
            capabilities = WorkspaceMount.DEFAULT_CAPABILITIES,
            createdAt = System.currentTimeMillis(),
        )
        assertTrue("用户挂载应成功", manager.upsertMount(mount) is WorkspaceMountStore.MountStoreResult.Success)

        val entries = (manager.listDir("") as WorkspaceManager.ListResult.Success).entries
        val mainEntry = entries.first { it.name == "note.txt" }
        assertEquals("默认工作区的条目应归到 main", WorkspaceMount.MAIN_ID, mainEntry.mountId)
        assertTrue("默认工作区是系统内置挂载", mainEntry.mountSystem)

        val mountEntry = entries.first { it.relativePath == "photos:/" }
        assertTrue("用户自己挂的目录不能算系统挂载", !mountEntry.mountSystem)
        assertEquals("删除确认要说清是哪块目录，得带上展示名", "相册", mountEntry.mountLabel)
    }

    @Test
    fun toolOutputsMountRejectsWrite() = runTest {
        val result = manager.writeFile("tool_outputs:/a.txt", "x")
        assertTrue("内置工具输出挂载必须拒绝写入: $result", result is WorkspaceManager.OpResult.Error)
        assertTrue("提示里应说明只读: $result", (result as WorkspaceManager.OpResult.Error).message.contains("只读"))
    }

    @Test
    fun toolOutputFilesAreReadableThroughTheMount() = runTest {
        val dir = File(context.filesDir, WorkspaceMountStore.TOOL_OUTPUTS_MOUNT_ID).apply { mkdirs() }
        File(dir, "capture.txt").writeText("工具长输出", Charsets.UTF_8)
        val result = manager.readFile("tool_outputs:/capture.txt")
        assertTrue("工具输出挂载应可读: $result", result is WorkspaceManager.ReadResult.Success)
        assertEquals("工具长输出", (result as WorkspaceManager.ReadResult.Success).content)
    }

    @Test
    fun builtInToolOutputsMountCannotBeRemovedOrRenamed() = runTest {
        val id = WorkspaceMountStore.TOOL_OUTPUTS_MOUNT_ID
        assertTrue("内置挂载不可删除", !manager.removeMount(id))
        val renamed = WorkspaceMount(
            id = id,
            label = "改名试试",
            provider = MountProvider.LOCAL,
            rootPath = externalDir.absolutePath,
        )
        val upsert = manager.upsertMount(renamed)
        assertTrue("内置挂载不可改名: $upsert", upsert is WorkspaceMountStore.MountStoreResult.Error)
        assertTrue("内置挂载应仍在列表里", manager.mounts().any { it.id == id })
    }

    @Test
    fun pathWithoutPrefixResolvesToDefaultMount() = runTest {
        val write = manager.writeFile("note.txt", "hello")
        assertTrue("写入应成功: $write", write is WorkspaceManager.OpResult.Success)
        val direct = manager.readFile("note.txt")
        val prefixed = manager.readFile("main:/note.txt")
        assertEquals(
            (direct as WorkspaceManager.ReadResult.Success).content,
            (prefixed as WorkspaceManager.ReadResult.Success).content,
        )
    }

    @Test
    fun `writeIfSnapshot refuses to overwrite a changed file`() = runTest {
        manager.writeFile("notes.md", "original")
        val expected = WorkspaceManager.WriteSnapshot.Existing("original")
        manager.writeFile("notes.md", "changed by user")

        val result = manager.writeFileIfSnapshot("notes.md", expected, "candidate")

        assertTrue("changed snapshot must be refused: $result", result is WorkspaceManager.OpResult.Error)
        val current = manager.readFile("notes.md") as WorkspaceManager.ReadResult.Success
        assertEquals("changed by user", current.content)
    }

    @Test
    fun `writeIfSnapshot creates a file only while it is still missing`() = runTest {
        val expected = WorkspaceManager.WriteSnapshot.Missing
        val first = manager.writeFileIfSnapshot("new.md", expected, "candidate")
        val retry = manager.writeFileIfSnapshot("new.md", expected, "stale candidate")

        assertTrue("missing target should accept the candidate", first is WorkspaceManager.OpResult.Success)
        assertTrue("the same missing snapshot cannot overwrite a newly created file", retry is WorkspaceManager.OpResult.Error)
        val current = manager.readFile("new.md") as WorkspaceManager.ReadResult.Success
        assertEquals("candidate", current.content)
    }

    @Test
    fun readOnlyMountRejectsWrite() = runTest {
        mountReadOnly()
        val result = manager.writeFile("docs:/a.txt", "x")
        assertTrue("只读挂载必须拒绝写入: $result", result is WorkspaceManager.OpResult.Error)
        val message = (result as WorkspaceManager.OpResult.Error).message
        assertTrue("提示里应说明只读: $message", message.contains("只读"))
    }

    @Test
    fun readOnlyMountStillAllowsRead() = runTest {
        mountReadOnly()
        File(externalDir, "a.txt").writeText("来自外部目录", Charsets.UTF_8)
        val result = manager.readFile("docs:/a.txt")
        assertTrue("只读挂载应可读: $result", result is WorkspaceManager.ReadResult.Success)
        assertEquals("来自外部目录", (result as WorkspaceManager.ReadResult.Success).content)
    }

    @Test
    fun parentSegmentIsRejected() = runTest {
        mountReadOnly()
        val result = manager.readFile("docs:/../escape.txt")
        assertTrue("含 .. 的路径必须拒绝: $result", result is WorkspaceManager.ReadResult.Error)
    }

    @Test
    fun listDirShowsMountPrefixedPaths() = runTest {
        mountReadOnly()
        File(externalDir, "inner").mkdirs()
        val result = manager.listDir("docs:/")
        assertTrue("列目录应成功: $result", result is WorkspaceManager.ListResult.Success)
        val names = (result as WorkspaceManager.ListResult.Success).entries.map { it.relativePath }
        assertTrue("子项路径应带挂载前缀: $names", names.any { it == "docs:/inner" })
    }

    @Test
    fun sessionScopeBlocksUnlistedMount() = runTest {
        mountReadOnly()
        manager.setSessionMounts("session-a", setOf(WorkspaceMount.MAIN_ID))
        val scope = manager.sessionMountIds("session-a")
        assertNotNull(scope)
        val blocked = manager.listDir("docs:/", scope)
        assertTrue("范围外的挂载应被拒绝: $blocked", blocked is WorkspaceManager.ListResult.Error)
        val allowed = manager.listDir("", scope)
        assertTrue("范围内的默认挂载应可用: $allowed", allowed is WorkspaceManager.ListResult.Success)
    }

    @Test
    fun invalidMountIdIsRejected() = runTest {
        val bad = WorkspaceMount(
            id = "Docs!",
            label = "坏标识",
            provider = MountProvider.LOCAL,
            rootPath = externalDir.absolutePath,
        )
        val result = manager.upsertMount(bad)
        assertTrue("非法标识应被拒绝: $result", result is WorkspaceMountStore.MountStoreResult.Error)
    }

    @Test
    fun removingMountDropsItFromRegistry() = runTest {
        mountReadOnly()
        assertTrue(manager.removeMount("docs"))
        assertEquals(2, manager.mounts().size)
        val result = manager.listDir("docs:/")
        assertTrue("移除后的挂载不应再可用: $result", result is WorkspaceManager.ListResult.Error)
    }

    @Test
    fun defaultMountCannotBeRemoved() = runTest {
        assertTrue(!manager.removeMount(WorkspaceMount.MAIN_ID))
        assertEquals(2, manager.mounts().size)
    }

    @Test
    fun grepRejectsPathWithParentSegment() = runTest {
        mountReadOnly()
        val result = manager.grep("needle", "docs:/../escape.md")
        assertTrue("含 .. 的路径要给出错误而不是抛异常: $result", result is WorkspaceManager.GrepResult.Error)
    }

    @Test
    fun grepOnMountOutsideScopeReturnsError() = runTest {
        mountReadOnly()
        File(externalDir, "a.md").writeText("needle", Charsets.UTF_8)
        val result = manager.grep("needle", "docs:/", scope = setOf(WorkspaceMount.MAIN_ID))
        assertTrue("范围外的挂载要给出错误而不是抛异常: $result", result is WorkspaceManager.GrepResult.Error)
    }

    @Test
    fun grepOnReadOnlyMountStillFindsMatches() = runTest {
        mountReadOnly()
        File(externalDir, "a.md").writeText("needle\nother", Charsets.UTF_8)
        val result = manager.grep("needle", "docs:/")
        assertTrue("只读挂载应可搜: $result", result is WorkspaceManager.GrepResult.Success)
        assertEquals(1, (result as WorkspaceManager.GrepResult.Success).matches.size)
    }

    @Test
    fun grepWithoutPathSpansAllVisibleMounts() = runTest {
        mountReadOnly()
        File(externalDir, "a.md").writeText("needle", Charsets.UTF_8)
        manager.writeFile("b.txt", "needle here")
        val result = manager.grep("needle") as WorkspaceManager.GrepResult.Success
        assertEquals("两处命中都要收进来: ${result.matches}", 2, result.matches.size)
        assertTrue(
            "命中的路径要带挂载前缀: ${result.matches.map { it.path }}",
            result.matches.any { it.path.startsWith("docs:/") },
        )
    }

    @Test
    fun copyBetweenMountsCarriesContent() = runTest {
        mountReadOnly()
        File(externalDir, "src.txt").writeText("跨挂载内容", Charsets.UTF_8)
        val result = manager.copy("docs:/src.txt", "copied.txt")
        assertTrue("跨挂载复制应成功: $result", result is WorkspaceManager.OpResult.Success)
        val back = manager.readFile("copied.txt")
        assertEquals("跨挂载内容", (back as WorkspaceManager.ReadResult.Success).content)
    }

    @Test
    fun crossMountNormalCopyRefusesExistingAndEmptyFiles() = runTest {
        mountReadOnly()
        val source = File(externalDir, "small.txt").apply { writeText("new") }
        val out = File(manager.rootDir, "copy.txt")
        for (previous in listOf("previous", "")) {
            out.writeText(previous)
            assertTrue(manager.copy("docs:/small.txt", out.name) is WorkspaceManager.OpResult.Error)
            assertEquals(previous, out.readText())
            assertEquals("new", source.readText())
            assertEquals(listOf(out.name), manager.rootDir.list().orEmpty().toList())
        }
    }

    @Test
    fun crossMountNormalCopyRefusesFileCreatedBeforePublication() = runTest {
        mountReadOnly()
        val source = File(externalDir, "small.txt").apply { writeText("new") }
        val out = File(manager.rootDir, "copy.txt")
        shadowOf(context.contentResolver).registerInputStreamSupplier(Uri.fromFile(source)) {
            object : ByteArrayInputStream("new".toByteArray()) {
                override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
                    if (available() == 0) Files.write(out.toPath(), "external".toByteArray(), java.nio.file.StandardOpenOption.CREATE_NEW)
                    return super.read(bytes, offset, length)
                }
            }
        }
        assertTrue(manager.copy("docs:/small.txt", out.name) is WorkspaceManager.OpResult.Error)
        assertEquals("external", out.readText())
        assertEquals("new", source.readText())
        assertEquals(listOf(out.name), manager.rootDir.list().orEmpty().toList())
    }

    @Test
    fun explicitReplacementStillPublishesOverAnExistingFile() = runTest {
        val target = File(manager.rootDir, "report.txt").apply { writeText("previous") }
        val fs = LocalWorkspaceFs(manager.rootDir)
        assertEquals(3L, fs.writeStream(target.name, "new".byteInputStream(), 3L, replaceExisting = true))
        assertEquals("new", target.readText())
    }

    @Test
    fun crossMountSafCopyRejectsExistingBytesAndEmptyDocuments() = runTest {
        val provider = CopyDocuments()
        provider.mount()
        for (previous in listOf("previous", "")) {
            provider.target(previous)
            assertTrue(provider.copy() is WorkspaceManager.OpResult.Error)
            assertEquals(previous, provider.targetBytes())
            assertEquals(0, provider.touchedExisting)
        }
    }

    @Test
    fun crossMountSafCopyRejectsNewConflictAfterStaging() = runTest {
        val provider = CopyDocuments()
        provider.mount()
        provider.onStageWritten = { provider.target("external") }
        assertTrue(provider.copy() is WorkspaceManager.OpResult.Error)
        assertEquals("external", provider.targetBytes())
        assertEquals(0, provider.touchedExisting)
    }

    @Test
    fun crossMountSafCopyPublishesOnlyTheRequestedNewName() = runTest {
        val provider = CopyDocuments()
        provider.mount()
        assertEquals(WorkspaceManager.OpResult.Success, provider.copy())
        assertEquals("new", provider.targetBytes())
        assertEquals(0, provider.touchedExisting)
    }

    @Test
    fun safExplicitOverwriteRemainsIndependentFromCopy() = runTest {
        val provider = CopyDocuments()
        provider.mount()
        provider.target("previous")
        assertEquals(WorkspaceManager.OpResult.Success, manager.writeFile("copy:/copy.txt", "edited"))
        assertEquals("edited", provider.targetBytes())
        assertTrue(provider.touchedExisting > 0)
    }

    @Test
    fun crossMountSafCopyRejectsAnOccupiedNameAtCreation() = runTest {
        val provider = CopyDocuments()
        provider.mount()
        provider.conflictOnCreate = true
        assertTrue(provider.copy() is WorkspaceManager.OpResult.Error)
        assertEquals("concurrent", provider.targetBytes())
        assertEquals(0, provider.touchedExisting)
    }

    private inner class CopyDocuments : ContentProvider() {
        private val authority = "io.zer0.muse.test.copy"
        private val tree = DocumentsContract.buildTreeDocumentUri(authority, "root")
        private val names = linkedMapOf<String, String>()
        private val folder = File(externalDir, "provider").apply { mkdirs() }
        private val source = File(manager.rootDir, "local.txt").apply { writeText("new") }
        private var next = 0
        var onStageWritten: () -> Unit = {}
        var touchedExisting = 0
        var conflictOnCreate = false

        suspend fun mount() {
            val app = this@WorkspaceMountTest.context
            val info = ProviderInfo().apply {
                applicationInfo = app.applicationInfo
                packageName = app.packageName
                name = this@CopyDocuments.javaClass.name
                authority = this@CopyDocuments.authority
                exported = true
            }
            shadowOf(app.packageManager).apply {
                addOrUpdateProvider(info)
                addIntentFilterForProvider(ComponentName(info.packageName, info.name), IntentFilter(DocumentsContract.PROVIDER_INTERFACE))
            }
            attachInfo(app, info)
            ShadowContentResolver.registerProviderInternal(authority, this)
            manager = WorkspaceManager(app, FakeTreeGrants(TREE_READ or TREE_WRITE))
            assertTrue(manager.registerSafDirectory(tree, "copy", "Copy") is WorkspaceMountStore.MountStoreResult.Success)
            shadowOf(app.contentResolver).registerInputStreamSupplier(Uri.fromFile(source)) {
                object : ByteArrayInputStream("new".toByteArray()) {
                    override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
                        if (available() == 0) onStageWritten()
                        return super.read(bytes, offset, length)
                    }
                }
            }
        }

        fun target(text: String) {
            names["old"] = "copy.txt"
            File(folder, "old").writeText(text)
        }

        fun targetBytes(): String = File(folder, names.entries.single { it.value == "copy.txt" }.key).readText()

        suspend fun copy() = manager.copy(source.name, "copy:/copy.txt")

        override fun onCreate() = true
        override fun getType(uri: Uri) = "application/octet-stream"
        override fun insert(uri: Uri, values: ContentValues?): Uri? = error("unexpected insert")
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = error("unexpected delete")
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int =
            error("unexpected update")

        override fun query(
            uri: Uri, projection: Array<out String>?, selection: String?,
            selectionArgs: Array<out String>?, sortOrder: String?,
        ): Cursor {
            val columns = requireNotNull(projection)
            val ids = if (uri.lastPathSegment == "children") names.keys else listOf(DocumentsContract.getDocumentId(uri))
            return MatrixCursor(columns).apply {
                for (id in ids) {
                    val row = newRow()
                    for (column in columns) row.add(when (column) {
                        DocumentsContract.Document.COLUMN_DOCUMENT_ID -> id
                        DocumentsContract.Document.COLUMN_DISPLAY_NAME -> names[id] ?: "root"
                        DocumentsContract.Document.COLUMN_MIME_TYPE ->
                            if (id == "root") DocumentsContract.Document.MIME_TYPE_DIR else "application/octet-stream"
                        DocumentsContract.Document.COLUMN_SIZE -> File(folder, id).length()
                        DocumentsContract.Document.COLUMN_FLAGS -> DocumentsContract.Document.FLAG_SUPPORTS_WRITE
                        else -> error("Unexpected projection $column")
                    })
                }
            }
        }

        override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
            val args = requireNotNull(extras)
            val uri = requireNotNull(args.getParcelable("uri", Uri::class.java))
            val current = DocumentsContract.getDocumentId(uri)
            val name = args.getString(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            val id = when (method) {
                "android:createDocument" -> {
                    val newId = "doc-${next++}"
                    names[newId] = if (conflictOnCreate && name == "copy.txt") {
                        target("concurrent")
                        "copy (1).txt"
                    } else requireNotNull(name)
                    File(folder, newId).createNewFile()
                    newId
                }
                "android:renameDocument" -> {
                    if (current == "old") touchedExisting++
                    names[current] = requireNotNull(name)
                    current
                }
                "android:deleteDocument" -> {
                    if (current == "old") touchedExisting++
                    names.remove(current)
                    return Bundle()
                }
                else -> error("Unexpected method $method")
            }
            return Bundle().apply { putParcelable("uri", DocumentsContract.buildDocumentUriUsingTree(tree, id)) }
        }

        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            val id = DocumentsContract.getDocumentId(uri)
            if (id == "old" && mode != "r") touchedExisting++
            return ParcelFileDescriptor.open(File(folder, id), ParcelFileDescriptor.parseMode(mode))
        }
    }

    @Test
    fun crossMountCopyOverLimitLeavesThePreviousDestinationAvailable() = runTest {
        mountReadOnly()
        RandomAccessFile(File(externalDir, "large.bin"), "rw").use {
            it.setLength(WorkspaceManager.MAX_WRITE_BYTES + 1)
        }
        val target = File(manager.rootDir, "copy.bin").apply {
            parentFile?.mkdirs()
            writeText("previous")
        }

        val result = manager.copy("docs:/large.bin", target.name)

        assertTrue(result is WorkspaceManager.OpResult.Error)
        assertEquals("previous", target.readText())
        assertFalse(target.parentFile?.list().orEmpty().any { it.startsWith(".muse-write-") || it.startsWith(".muse-copy-") })
    }

    @Test
    fun oversizedLocalCopyDoesNotOpenTheStreamOrTouchOtherStages() = runTest {
        mountReadOnly()
        val source = File(externalDir, "large.bin")
        RandomAccessFile(source, "rw").use { it.setLength(WorkspaceManager.MAX_WRITE_BYTES + 1) }
        val opened = AtomicBoolean()
        shadowOf(context.contentResolver).registerInputStreamSupplier(Uri.fromFile(source)) {
            opened.set(true)
            source.inputStream()
        }
        val target = File(manager.rootDir, "copy.bin").apply { writeText("previous") }
        val other = File(manager.rootDir, ".muse-write-other.tmp").apply { writeText("foreign") }
        val records = File(context.noBackupFilesDir, "workspace-stages")
        val stages = LocalWorkspaceStages(records)
        val root = manager.rootDir.toPath().toRealPath()
        val active = stages.begin(root, root, LocalWorkspaceStages.ContentType.FILE)
        try {
            active.content.toFile().writeText("active")
            assertEquals(WorkspaceManager.OpResult.Error("文件过大"), manager.copy("docs:/large.bin", target.name))
            assertFalse(opened.get())
            assertEquals("previous", target.readText())
            assertEquals("foreign", other.readText())
            assertEquals("active", active.content.toFile().readText())
            assertTrue(stages.isActive(active.directory))
            assertEquals(setOf(active.record.name), records.list().orEmpty().toSet())
            assertEquals(setOf(target.name, other.name, active.directory.fileName.toString()), manager.rootDir.list().orEmpty().toSet())
        } finally {
            stages.complete(active)
        }
    }

    @Test
    fun growingCrossMountStreamStillStopsAtTheByteLimit() = runTest {
        mountReadOnly()
        val source = File(externalDir, "grow.bin").apply { writeText("small") }
        val target = File(manager.rootDir, "copy.bin").apply { writeText("previous") }
        val records = File(context.noBackupFilesDir, "workspace-stages")
        var stagedBytes = -1L
        var closed = false
        shadowOf(context.contentResolver).registerInputStreamSupplier(Uri.fromFile(source)) {
            RandomAccessFile(source, "rw").use { it.setLength(WorkspaceManager.MAX_WRITE_BYTES + 1) }
            object : java.io.FilterInputStream(source.inputStream()) {
                private var count = 0L

                override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
                    if (count == WorkspaceManager.MAX_WRITE_BYTES) {
                        val stage = manager.rootDir.listFiles().orEmpty().single { it.name.startsWith(".muse-copy-") }
                        stagedBytes = File(stage, LocalWorkspaceStages.CONTENT).length()
                    }
                    return super.read(bytes, offset, length).also { if (it > 0) count += it }
                }

                override fun close() {
                    super.close()
                    closed = true
                }
            }
        }

        assertEquals(WorkspaceManager.OpResult.Error("文件过大"), manager.copy("docs:/grow.bin", target.name))
        assertTrue(closed)
        assertEquals(WorkspaceManager.MAX_WRITE_BYTES, stagedBytes)
        assertEquals("previous", target.readText())
        assertEquals(listOf(target.name), manager.rootDir.list().orEmpty().toList())
        assertTrue(records.list().orEmpty().isEmpty())
    }

    @Test
    fun crossMountCopyAcceptsExactlyTheByteLimit() = runTest {
        mountReadOnly()
        val source = File(externalDir, "exact.bin")
        RandomAccessFile(source, "rw").use {
            it.seek(WorkspaceManager.MAX_WRITE_BYTES - 1)
            it.write(42)
        }
        val target = File(manager.rootDir, "exact.bin")
        assertEquals(WorkspaceManager.OpResult.Success, manager.copy("docs:/exact.bin", target.name))
        assertEquals(WorkspaceManager.MAX_WRITE_BYTES, target.length())
        RandomAccessFile(target, "r").use {
            it.seek(WorkspaceManager.MAX_WRITE_BYTES - 1)
            assertEquals(42, it.read())
        }
    }

    @Test
    fun failedCrossMountCopyLeavesAnUnverifiedOwnerAndItsRecordIntact() = runTest {
        checkInterruptedCopyOwnership(cancel = false)
    }

    @Test
    fun cancelledCrossMountCopyCleansOnlyItsOwnStage() = runTest {
        checkInterruptedCopyOwnership(cancel = true)
    }

    private suspend fun checkInterruptedCopyOwnership(cancel: Boolean) {
        mountReadOnly()
        val source = File(externalDir, "interrupted.bin").apply { writeText("original") }
        val target = File(manager.rootDir, "copy.bin").apply { writeText("previous") }
        val records = File(context.noBackupFilesDir, "workspace-stages")
        val other = File(manager.rootDir, ".muse-copy-other").apply { mkdir() }
        val keep = File(other, "content").apply { writeText("foreign") }
        lateinit var stage: File
        var closed = false
        shadowOf(context.contentResolver).registerInputStreamSupplier(Uri.fromFile(source)) {
            object : ByteArrayInputStream(byteArrayOf(7)) {
                override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
                    if (available() > 0) return super.read(bytes, offset, length)
                    stage = manager.rootDir.listFiles().orEmpty().single { it != other && it.name.startsWith(".muse-copy-") }
                    if (cancel) throw CancellationException("cancel copy")
                    File(stage, ".owner").writeText("replaced")
                    throw IOException("failed copy")
                }

                override fun close() {
                    closed = true
                    super.close()
                }
            }
        }
        val result = runCatching { manager.copy("docs:/interrupted.bin", target.name) }
        if (cancel) assertTrue(result.exceptionOrNull() is CancellationException)
        else assertTrue(result.getOrThrow() is WorkspaceManager.OpResult.Error)
        assertTrue(closed)
        assertEquals("previous", target.readText())
        assertEquals("original", source.readText())
        assertEquals("foreign", keep.readText())
        if (cancel) {
            assertFalse(stage.exists())
            assertTrue(records.list().orEmpty().isEmpty())
        } else {
            assertTrue(manager.listDir("") is WorkspaceManager.ListResult.Success)
            assertEquals("replaced", File(stage, ".owner").readText())
            assertArrayEquals(byteArrayOf(7), File(stage, "content").readBytes())
            assertEquals(1, records.list().orEmpty().size)
        }
    }

    @Test
    fun interruptedCopyRecoversOnlyAfterTheStageIsExclusivelyOwnedAgain() = runTest {
        mountReadOnly()
        val source = File(externalDir, "interrupted.bin").apply { writeText("original") }
        val target = File(manager.rootDir, "copy.bin").apply { writeText("previous") }
        val records = File(context.noBackupFilesDir, "workspace-stages")
        lateinit var blocker: File
        shadowOf(context.contentResolver).registerInputStreamSupplier(Uri.fromFile(source)) {
            object : ByteArrayInputStream(byteArrayOf(7)) {
                override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
                    if (available() > 0) return super.read(bytes, offset, length)
                    val stage = manager.rootDir.listFiles().orEmpty().single { it.name.startsWith(".muse-copy-") }
                    blocker = Files.createFile(stage.toPath().resolve("held-by-fixture")).toFile()
                    throw IOException("interrupted copy")
                }
            }
        }
        assertTrue(manager.copy("docs:/interrupted.bin", target.name) is WorkspaceManager.OpResult.Error)
        assertTrue(manager.listDir("") is WorkspaceManager.ListResult.Success)
        assertTrue(blocker.exists())
        assertEquals(1, records.list().orEmpty().size)
        assertEquals("previous", target.readText())

        Files.delete(blocker.toPath())
        assertTrue(manager.listDir("") is WorkspaceManager.ListResult.Success)
        assertTrue(records.list().orEmpty().isEmpty())
        assertEquals(listOf(target.name), manager.rootDir.list().orEmpty().toList())
        assertEquals("previous", target.readText())
    }

    @Test
    fun readOnlyMountListingLeavesRecordedWorkspaceStageInPlace() = runTest {
        mountReadOnly()
        val root = externalDir.toPath().toRealPath()
        val records = File(context.noBackupFilesDir, "workspace-stages")
        val previousProcess = LocalWorkspaceStages(records, mutableSetOf())
        val stage = previousProcess.begin(root, root, LocalWorkspaceStages.ContentType.FILE)
        stage.content.toFile().writeText("partial")

        assertTrue(manager.listDir("docs:/") is WorkspaceManager.ListResult.Success)

        assertTrue(Files.exists(stage.content))
        assertTrue(stage.record.exists())
    }

    @Test
    fun localStreamFailureKeepsTheOriginalAndAllowsRetry() = runTest {
        val fs = LocalWorkspaceFs(externalDir)
        val target = File(externalDir, "report.txt").apply { writeText("previous") }
        val failed = runCatching {
            fs.writeStream(target.name, InterruptedWorkspaceStream(IOException("ENOSPC")), 100)
        }.exceptionOrNull()

        assertTrue(failed is WorkspaceIoException)
        assertEquals(WORKSPACE_STORAGE_FULL, failed?.message)
        assertEquals("previous", target.readText())
        assertEquals(listOf(target.name), externalDir.list().orEmpty().toList())
        assertEquals(5L, fs.writeStream(target.name, "retry".byteInputStream(), 100))
        assertEquals("retry", target.readText())
    }

    @Test
    fun cancelledLocalWriteClearsItsTemporaryFileAndKeepsTheOriginal() = runTest {
        val fs = LocalWorkspaceFs(externalDir)
        val target = File(externalDir, "report.txt").apply { writeText("previous") }
        val cancelled = runCatching {
            fs.writeStream(target.name, InterruptedWorkspaceStream(CancellationException("cancelled")), 100)
        }.exceptionOrNull()

        assertTrue(cancelled is CancellationException)
        assertEquals("previous", target.readText())
        assertEquals(listOf(target.name), externalDir.list().orEmpty().toList())
    }

    @Test
    fun localDirectoryCopyPublishesNestedFilesAndEmptyDirectories() = runTest {
        val fs = LocalWorkspaceFs(externalDir)
        val source = File(externalDir, "source").apply { mkdir() }
        File(source, "nested/empty").mkdirs()
        File(source, "nested/content.txt").writeText("complete")

        fs.copy("source", "copies/target")

        assertTrue(File(externalDir, "copies/target/nested/empty").isDirectory)
        assertEquals("complete", File(externalDir, "copies/target/nested/content.txt").readText())
        assertEquals(listOf("target"), File(externalDir, "copies").list().orEmpty().toList())
        assertEquals("complete", File(source, "nested/content.txt").readText())
    }

    @Test
    fun localDirectoryCopyCancellationRemovesStagingAndAllowsRetry() = runTest {
        val source = File(externalDir, "source").apply { mkdir() }
        val target = File(externalDir, "target")
        File(source, "content.txt").writeText("complete")

        val failure = runCatching {
            copyLocalWorkspaceDirectory(source.toPath(), target.toPath()) {
                val copied = externalDir.listFiles().orEmpty().any { directory ->
                    directory.name.startsWith(".muse-copy-") && File(directory, "content/content.txt").length() > 0
                }
                if (copied) throw CancellationException("cancel staged copy")
            }
        }.exceptionOrNull()

        assertTrue(failure is CancellationException)
        assertFalse(target.exists())
        assertEquals(listOf("source"), externalDir.list().orEmpty().toList())
        LocalWorkspaceFs(externalDir).copy("source", "target")
        assertEquals("complete", File(target, "content.txt").readText())
    }

    @Test
    fun localDirectoryCopyPreservesDestinationCreatedDuringStaging() {
        val source = File(externalDir, "source").apply { mkdir() }
        val target = File(externalDir, "target")
        File(source, "content.txt").writeText("copy")

        val failure = runCatching {
            copyLocalWorkspaceDirectory(source.toPath(), target.toPath()) {
                if (target.mkdir()) File(target, "keep.txt").writeText("existing")
            }
        }.exceptionOrNull()

        assertTrue(failure is IOException)
        assertEquals("existing", File(target, "keep.txt").readText())
        assertFalse(File(target, "content.txt").exists())
        assertEquals(setOf("source", "target"), externalDir.list().orEmpty().toSet())
    }

    @Test
    fun localDirectoryCopyKeepsInternalLinkInsideTheCopy() = runTest {
        val source = File(externalDir, "source").apply { mkdir() }
        val sourceFile = File(source, "content.txt").apply { writeText("original") }
        try {
            Files.createSymbolicLink(File(source, "shortcut").toPath(), sourceFile.toPath())
        } catch (error: IOException) {
            assumeNoException("Host cannot create symbolic links", error)
        } catch (error: UnsupportedOperationException) {
            assumeNoException("Host does not support symbolic links", error)
        }

        LocalWorkspaceFs(externalDir).copy("source", "target")
        sourceFile.writeText("changed after copying")

        val copiedLink = File(externalDir, "target/shortcut")
        assertTrue(Files.isSymbolicLink(copiedLink.toPath()))
        assertEquals("original", copiedLink.readText())
    }

    private class InterruptedWorkspaceStream(private val error: Exception) : InputStream() {
        private var firstRead = true

        override fun read(): Int = throw UnsupportedOperationException("Only buffered reads are used")

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (!firstRead) throw error
            firstRead = false
            buffer[offset] = 1
            return 1
        }
    }
}
