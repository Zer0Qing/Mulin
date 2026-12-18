package io.zer0.muse.ui.workspace

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.core.app.ActivityOptionsCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.muse.R
import io.zer0.muse.ui.screen.WorkspaceScreen
import io.zer0.muse.ui.screen.rememberWorkspaceDirectory
import io.zer0.muse.ui.theme.MuseTheme
import io.zer0.muse.workspace.WorkspaceLocation
import io.zer0.muse.workspace.WorkspaceManager
import io.zer0.muse.workspace.WorkspaceMountStore
import io.zer0.muse.workspace.WorkspaceTreeGrants
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.compose.KoinIsolatedContext
import org.koin.core.context.GlobalContext
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
class WorkspaceNavigationDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun switchingAndRefreshingHideOldRowsAndIgnoreLateResults() {
        var path by mutableStateOf("first")
        var revision by mutableIntStateOf(0)
        val loads = mapOf(
            ("first" to 0) to DirectoryLoad(),
            ("first" to 1) to DirectoryLoad(),
            ("second" to 1) to DirectoryLoad(),
            ("second" to 2) to DirectoryLoad(),
            ("second" to 3) to DirectoryLoad(),
        )
        compose.setContent {
            val requestRevision = revision
            val listing by rememberWorkspaceDirectory(path, requestRevision) { requestedPath ->
                loads.getValue(requestedPath to requestRevision).awaitResult()
            }
            val entries = (listing as? WorkspaceManager.ListResult.Success)?.entries
            Text(entries?.single()?.name ?: "Loading")
        }

        try {
            loads.getValue("first" to 0).complete("First folder file")
            compose.onNodeWithText("First folder file").assertIsDisplayed()

            compose.runOnIdle { revision = 1 }
            compose.onNodeWithText("Loading").assertIsDisplayed()
            compose.onNodeWithText("First folder file").assertDoesNotExist()
            val oldFolder = loads.getValue("first" to 1)
            compose.waitUntil { oldFolder.started.get() }

            compose.runOnIdle { path = "second" }
            compose.onNodeWithText("Loading").assertIsDisplayed()
            loads.getValue("second" to 1).complete("Second folder file")
            compose.onNodeWithText("Second folder file").assertIsDisplayed()
            oldFolder.complete("Late first folder file")
            compose.waitUntil { oldFolder.finished.get() }
            compose.onNodeWithText("Second folder file").assertIsDisplayed()
            compose.onNodeWithText("Late first folder file").assertDoesNotExist()

            compose.runOnIdle { revision = 2 }
            compose.onNodeWithText("Second folder file").assertDoesNotExist()
            val oldRefresh = loads.getValue("second" to 2)
            compose.waitUntil { oldRefresh.started.get() }
            compose.runOnIdle { revision = 3 }
            loads.getValue("second" to 3).complete("Current second folder file")
            compose.onNodeWithText("Current second folder file").assertIsDisplayed()
            oldRefresh.complete("Stale second folder file")
            compose.waitUntil { oldRefresh.finished.get() }
            compose.onNodeWithText("Current second folder file").assertIsDisplayed()
            compose.onNodeWithText("Stale second folder file").assertDoesNotExist()
        } finally {
            loads.values.forEach { it.complete("Released test load") }
        }
    }

    @Test
    fun failedMountRemovalKeepsTheCurrentFolderAndCanBeRetried() {
        val directory = newTestDirectory()
        val grants = RetryableTreeGrants()
        val workspace = WorkspaceManager(isolatedContext(directory), grants)
        val koin = workspaceKoin(workspace)
        val mountId = "test-folder"
        val label = "Test mounted folder"
        val mountsLabel = context.getString(R.string.workspace_mounts_title)
        val removeLabel = context.getString(R.string.workspace_mount_remove)
        val confirmation = context.getString(R.string.workspace_mount_remove_confirm, label)
        val error = context.getString(R.string.workspace_mount_remove_failed, label)
        val pending = context.getString(R.string.workspace_mount_removal_pending)
        val button = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)
        val confirmationDialog = hasAnyAncestor(isDialog() and hasAnyDescendant(hasText(confirmation)))
        val confirm = hasText(removeLabel) and button and confirmationDialog
        val currentFolder = hasText(label) and hasClickAction() and !hasAnyAncestor(isDialog())
        val mountsDialog = hasAnyAncestor(isDialog() and hasAnyDescendant(hasText(mountsLabel)))
        try {
            assertTrue(
                runBlocking {
                    workspace.registerSafDirectory(Uri.parse("content://workspace.test/tree/folder"), mountId, label)
                } is WorkspaceMountStore.MountStoreResult.Success,
            )
            compose.setContent {
                KoinIsolatedContext(koin) {
                    MuseTheme { WorkspaceScreen(onBack = {}, initialPath = "$mountId:/") }
                }
            }
            compose.waitUntil(5_000) {
                compose.onAllNodes(currentFolder).fetchSemanticsNodes().size == 1
            }
            compose.onNodeWithContentDescription(context.getString(R.string.action_more)).performClick()
            compose.onNodeWithText(mountsLabel).performClick()
            compose.onNode(hasText(removeLabel) and button and mountsDialog).performClick()
            compose.onNode(confirm).performClick()
            compose.waitUntil(5_000) {
                compose.onAllNodes(hasText(error)).fetchSemanticsNodes().isNotEmpty()
            }
            assertTrue(runBlocking { workspace.findMount(mountId)?.removalPending == true })
            compose.onNode(currentFolder).assertExists()

            val cancel = hasText(context.getString(R.string.common_cancel)) and button and confirmationDialog
            compose.onNode(cancel).performClick()
            compose.waitUntil(5_000) { compose.onAllNodes(hasText(pending)).fetchSemanticsNodes().isNotEmpty() }
            compose.onNode(hasText(pending) and hasText(label) and mountsDialog).assertIsDisplayed()
            compose.onNode(currentFolder).assertExists()
            grants.allowRelease.set(true)
            compose.onNode(hasText(removeLabel) and button and mountsDialog).performClick()
            compose.onNode(confirm).performClick()
            compose.waitUntil(5_000) {
                compose.onAllNodes(hasText(label)).fetchSemanticsNodes().isEmpty()
            }
            assertNull(runBlocking { workspace.findMount(mountId) })
            compose.onNode(currentFolder).assertDoesNotExist()
        } finally {
            koin.close()
            directory.deleteRecursively()
        }
    }

    @Test
    fun emptyDirectoryDistinguishesBlankAndClearedQueriesFromNoResults() = withSearchDirectory {
        val empty = compose.onNodeWithText(context.getString(R.string.workspace_empty))
        val noMatch = compose.onNodeWithText(context.getString(R.string.workspace_search_no_results))
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasText(context.getString(R.string.workspace_empty))).fetchSemanticsNodes().isNotEmpty()
        }
        empty.assertIsDisplayed()
        openDirectorySearch()
        empty.assertIsDisplayed()
        val query = compose.onNode(hasSetTextAction())
        query.performTextReplacement("   ")
        empty.assertIsDisplayed()
        noMatch.assertDoesNotExist()

        query.performTextReplacement("absent")
        noMatch.assertIsDisplayed()
        empty.assertDoesNotExist()
        compose.onNodeWithContentDescription(context.getString(R.string.audit_log_clear_search)).performClick()
        empty.assertIsDisplayed()
        noMatch.assertDoesNotExist()
        query.assertIsDisplayed()
    }

    @Test
    fun blankAndClearedQueriesRestoreTheSameNonEmptyFolderListing() = withSearchDirectory("notes.txt") {
        val file = compose.onNodeWithText("notes.txt")
        compose.waitUntil(5_000) { compose.onAllNodes(hasText("notes.txt")).fetchSemanticsNodes().isNotEmpty() }
        openDirectorySearch()
        val query = compose.onNode(hasSetTextAction())
        query.performTextReplacement("  ")
        file.assertIsDisplayed()
        query.performTextReplacement(" SEARCH-FIXTURE/NOTES ")
        file.assertIsDisplayed()
        query.performTextReplacement("other")
        file.assertDoesNotExist()
        compose.onNodeWithText(context.getString(R.string.workspace_search_no_results)).assertIsDisplayed()
        compose.onNodeWithContentDescription(context.getString(R.string.audit_log_clear_search)).performClick()
        file.assertIsDisplayed()
    }

    private fun withSearchDirectory(fileName: String? = null, verify: () -> Unit) {
        val directory = newTestDirectory()
        val workspace = WorkspaceManager(isolatedContext(directory))
        val koin = workspaceKoin(workspace)
        try {
            val folder = File(workspace.rootDir, "search-fixture").apply { check(mkdirs()) }
            if (fileName != null) File(folder, fileName).writeText("Fixture")
            compose.setContent {
                KoinIsolatedContext(koin) {
                    MuseTheme { WorkspaceScreen(onBack = {}, initialPath = folder.name) }
                }
            }
            verify()
        } finally {
            koin.close()
            directory.deleteRecursively()
        }
    }

    private fun openDirectorySearch() {
        compose.onNodeWithContentDescription(context.getString(R.string.action_more)).performClick()
        compose.onNodeWithText(context.getString(R.string.workspace_search_placeholder)).performClick()
        compose.onNode(hasSetTextAction()).assertIsDisplayed()
    }

    @Test
    fun searchRevealsTheEditorAfterScrollingAwayFromTheFirstFile() {
        val directory = newTestDirectory()
        val workspace = WorkspaceManager(isolatedContext(directory))
        val koin = workspaceKoin(workspace)
        try {
            val folder = File(workspace.rootDir, "search-folder")
            check(folder.mkdirs())
            repeat(80) { index ->
                File(folder, "item-${index.toString().padStart(2, '0')}.txt").writeText("Fixture")
            }
            compose.setContent {
                KoinIsolatedContext(koin) {
                    MuseTheme { WorkspaceScreen(onBack = {}, initialPath = folder.name) }
                }
            }
            compose.waitUntil(5_000) { compose.onAllNodes(hasScrollAction()).fetchSemanticsNodes().size == 1 }
            val list = compose.onNode(hasScrollAction())
            val first = compose.onNodeWithText("item-00.txt")
            compose.waitUntil(5_000) { compose.onAllNodes(hasText("item-00.txt")).fetchSemanticsNodes().isNotEmpty() }
            first.assertIsDisplayed()
            repeat(3) { list.performTouchInput { swipeUp() } }
            first.assertIsNotDisplayed()
            compose.onNodeWithContentDescription(context.getString(R.string.action_more)).performClick()
            compose.onNodeWithText(context.getString(R.string.workspace_search_placeholder)).performClick()
            compose.waitUntil(5_000) { compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().size == 1 }
            compose.onNode(hasSetTextAction()).assertIsDisplayed().performTextReplacement("item-04")
            compose.onNodeWithText("item-04.txt").assertIsDisplayed()
        } finally {
            koin.close()
            directory.deleteRecursively()
        }
    }

    @Test
    fun searchOpensOnScreenAfterScrollingThroughALongFolder() {
        val directory = newTestDirectory()
        val workspace = WorkspaceManager(isolatedContext(directory))
        val koin = workspaceKoin(workspace)
        try {
            val folder = File(workspace.rootDir, "long-list").apply { mkdirs() }
            repeat(65) { File(folder, "note-$it.txt").writeText("fixture") }
            compose.setContent {
                KoinIsolatedContext(koin) {
                    MuseTheme { WorkspaceScreen(onBack = {}, initialPath = folder.name) }
                }
            }
            compose.waitUntil(5_000) {
                compose.onAllNodes(hasText("note-", substring = true)).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNode(hasScrollToIndexAction()).performScrollToIndex(60)
            compose.onNodeWithContentDescription(context.getString(R.string.action_more)).performClick()
            compose.onNodeWithText(context.getString(R.string.workspace_search_placeholder)).performClick()
            compose.waitUntil(5_000) { compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }
            compose.onNode(hasSetTextAction()).assertIsDisplayed()
        } finally {
            koin.close()
            directory.deleteRecursively()
        }
    }

    @Test
    fun searchStaysInItsFolderAndImportUsesTheFolderWhereItStarted() {
        val directory = newTestDirectory()
        val workspace = WorkspaceManager(isolatedContext(directory))
        val koin = workspaceKoin(workspace)
        val picker = ImportPicker()
        val source = File(workspace.rootDir, "source-folder")
        val child = File(source, "child-folder")
        val fixture = File(directory, "fixture.txt")
        val noResults = context.getString(R.string.workspace_search_no_results)
        try {
            check(child.mkdirs())
            File(source, "first-note.txt").writeText("First")
            File(child, "second-note.txt").writeText("Second")
            fixture.writeText("Imported content")
            compose.setContent {
                KoinIsolatedContext(koin) {
                    CompositionLocalProvider(LocalActivityResultRegistryOwner provides picker) {
                        MuseTheme { WorkspaceScreen(onBack = {}, initialPath = source.name) }
                    }
                }
            }
            val more = context.getString(R.string.action_more)
            val find = context.getString(R.string.workspace_search_placeholder)
            compose.waitUntil(5_000) {
                compose.onAllNodes(hasText("first-note.txt")).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithContentDescription(more).performClick()
            compose.onNodeWithText(find).performClick()
            compose.waitUntil(5_000) {
                compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty()
            }
            val search = compose.onNode(hasSetTextAction())
            search.performTextReplacement(source.name)
            compose.onNodeWithText(noResults).assertIsDisplayed()
            search.performTextReplacement(child.name)
            compose.onNodeWithText("first-note.txt").assertDoesNotExist()

            compose.onNodeWithContentDescription(more).performClick()
            compose.onNodeWithText(context.getString(R.string.workspace_import_file)).performClick()
            compose.onNode(hasText(child.name) and hasClickAction() and !hasSetTextAction()).performClick()
            compose.waitUntil(5_000) {
                compose.onAllNodes(hasText("second-note.txt")).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText("second-note.txt").assertIsDisplayed()
            compose.runOnIdle { picker.deliver(Uri.fromFile(fixture)) }
            compose.waitUntil(8_000) {
                source.listFiles().orEmpty().any { it.isFile && it.name != "first-note.txt" }
            }
            val imported = source.listFiles().orEmpty().single { it.isFile && it.name != "first-note.txt" }
            assertEquals("Imported content", imported.readText())
            assertEquals(listOf("second-note.txt"), child.list().orEmpty().toList())
        } finally {
            koin.close()
            directory.deleteRecursively()
        }
    }

    @Test
    fun locationCardOpensStorageSettingsAndKeepsShowingTheActiveFolder() {
        assumeFalse(WorkspaceLocation.hasBroadStorageAccess(context))
        val folder = File(context.filesDir, "workspace-location-fixture")
        val permissionIntent = AtomicReference<Intent>()
        val settingsContext = object : ContextWrapper(context) {
            override fun startActivity(intent: Intent) {
                permissionIntent.set(intent)
            }
        }
        compose.setContent {
            CompositionLocalProvider(LocalContext provides settingsContext) {
                MuseTheme { WorkspaceLocationCard(folder) }
            }
        }
        val button = context.getString(R.string.workspace_location_move_downloads)
        val hint = context.getString(R.string.workspace_location_need_permission)
        compose.onNodeWithText(folder.absolutePath).assertIsDisplayed()
        compose.onNodeWithText(button).performClick()

        val request = requireNotNull(permissionIntent.get())
        assertEquals(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, request.action)
        assertEquals("package:${context.packageName}", request.dataString)
        compose.onNodeWithText(hint).assertIsDisplayed()
        compose.onNodeWithText(folder.absolutePath).assertIsDisplayed()
    }

    private fun newTestDirectory(): File =
        java.nio.file.Files.createTempDirectory(context.cacheDir.toPath(), "workspace-navigation").toFile()

    private fun workspaceKoin(workspace: WorkspaceManager) = koinApplication {
        modules(
            module {
                single { workspace }
                single { GlobalContext.get().get<CoroutineScope>() }
            },
        )
    }

    private fun isolatedContext(directory: File): Context = object : ContextWrapper(context) {
        override fun getApplicationContext(): Context = this
        override fun getFilesDir(): File = directory
        override fun getNoBackupFilesDir(): File = directory
        override fun getSharedPreferences(name: String, mode: Int) = super.getSharedPreferences("${directory.name}-$name", mode)
    }

    private class ImportPicker : ActivityResultRegistryOwner {
        private var request: Int? = null

        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int,
                contract: ActivityResultContract<I, O>,
                input: I,
                options: ActivityOptionsCompat?,
            ) {
                check(contract is ActivityResultContracts.OpenMultipleDocuments)
                request = requestCode
            }
        }

        fun deliver(uri: Uri) {
            check(activityResultRegistry.dispatchResult(checkNotNull(request), listOf(uri)))
            request = null
        }
    }

    private class DirectoryLoad {
        val started = AtomicBoolean()
        val finished = AtomicBoolean()
        private val response = CompletableDeferred<String>()

        suspend fun awaitResult(): WorkspaceManager.ListResult {
            started.set(true)
            val name = withContext(NonCancellable) { response.await() }
            finished.set(true)
            return WorkspaceManager.ListResult.Success(
                listOf(WorkspaceManager.WorkspaceEntry(name, name, isDirectory = false, size = 0, lastModified = 0)),
            )
        }

        fun complete(name: String) {
            response.complete(name)
        }
    }

    private class RetryableTreeGrants : WorkspaceTreeGrants {
        val allowRelease = AtomicBoolean()
        private var heldModes = 0

        override fun modes(uri: Uri): Int = heldModes

        override fun persist(uri: Uri, modes: Int) {
            heldModes = heldModes or modes
        }

        override fun release(uri: Uri, modes: Int) {
            if (!allowRelease.get()) throw SecurityException("Test grant release denied")
            heldModes = heldModes and modes.inv()
        }
    }
}
