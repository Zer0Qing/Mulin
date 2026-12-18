package io.zer0.muse.ui.artifact

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResult
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.core.app.ActivityOptionsCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.common.Hashing
import io.zer0.common.Logger
import io.zer0.muse.R
import io.zer0.muse.data.artifact.ArtifactEntity
import io.zer0.muse.data.artifact.ArtifactRepository
import io.zer0.muse.data.artifact.WORKSPACE_FILE_ARTIFACT_TYPE
import io.zer0.muse.data.artifact.WorkspaceFileArtifact
import io.zer0.muse.data.session.SessionDao
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.theme.MuseTheme
import io.zer0.muse.ui.workspace.saveInSystemPicker
import io.zer0.muse.workspace.WorkspaceManager
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
class ArtifactCenterActionsDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun renamedArtifactRemovedByAnotherActionKeepsTheDraftAndShowsTheFailure() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val repository = GlobalContext.get().get<ArtifactRepository>()
        val sessions = GlobalContext.get().get<SessionDao>()
        val id = UUID.randomUUID().toString()
        val sessionId = UUID.randomUUID().toString()
        val title = "Rename fixture $id"
        val draft = "Draft title"
        val more = context.getString(R.string.settings_mcp_more)
        val rename = context.getString(R.string.artifact_rename)
        val save = context.getString(R.string.common_save)
        val missing = context.getString(R.string.artifact_entry_missing)
        val dialogField = hasSetTextAction() and hasAnyAncestor(isDialog())
        val saveButton = hasText(save) and hasAnyAncestor(isDialog()) and
            SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)
        try {
            runBlocking {
                val now = System.currentTimeMillis()
                sessions.insert(SessionEntity(sessionId, "Artifact actions fixture", now, now))
                repository.upsert(ArtifactEntity(id, sessionId, "", title, "markdown", "Fixture body"))
            }
            compose.setContent { MuseTheme { ArtifactCenterScreen(onBack = {}, repository = repository) } }
            compose.waitUntil(10_000) {
                compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNode(hasSetTextAction()).performTextReplacement(title)
            compose.waitUntil(10_000) {
                compose.onAllNodes(hasContentDescription(more)).fetchSemanticsNodes().size == 1 &&
                    compose.onAllNodes(hasText(title) and !hasSetTextAction()).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithContentDescription(more).performClick()
            compose.onNodeWithText(rename).performClick()
            compose.onNode(saveButton).assertIsNotEnabled()
            compose.onNode(dialogField).performTextReplacement(draft)
            assertTrue(runBlocking { repository.delete(id) })
            compose.onNode(saveButton).performClick()

            compose.waitUntil(10_000) {
                compose.onAllNodes(hasText(missing)).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText(missing).assertIsDisplayed()
            compose.onNode(dialogField).assertTextEquals(draft)
        } finally {
            runBlocking { sessions.deleteById(sessionId) }
        }
    }

    @Test
    fun savingUsesTheVersionFromBeforeTheFilePickerOpened() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val destination = File.createTempFile("artifact-save-", ".md", context.cacheDir)
        val picker = SavePicker()
        var opened by mutableStateOf(ArtifactEntity("preview", "", "", "Snapshot", "markdown", "Initial version"))
        try {
            compose.setContent {
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides picker) {
                    MuseTheme { ArtifactViewerDialog(opened, onDismiss = {}, onCopy = {}) }
                }
            }
            compose.onNodeWithText(context.getString(R.string.artifact_save_file)).performClick()
            compose.waitUntil(10_000) { picker.request.get() != null }
            compose.runOnIdle { opened = opened.copy(content = "Edited while the picker was open") }
            compose.runOnIdle { picker.deliver(Uri.fromFile(destination)) }
            compose.waitUntil(10_000) { destination.readText() == "Initial version" }
        } finally {
            destination.delete()
        }
    }

    @Test
    fun workspacePdfExportsVerifiedBytesAfterTheSourceChanges() = assertWorkspacePdfExport(PdfChange.REPLACE_FILE)

    @Test
    fun workspacePdfDoesNotExportAfterTheArtifactIsDeleted() = assertWorkspacePdfExport(PdfChange.DELETE_CARD)

    @Test
    fun workspacePdfDoesNotExportAfterTheSessionScopeIsRevoked() = assertWorkspacePdfExport(PdfChange.REVOKE_SCOPE)

    private enum class PdfChange { REPLACE_FILE, DELETE_CARD, REVOKE_SCOPE }

    private fun assertWorkspacePdfExport(change: PdfChange) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val koin = GlobalContext.get()
        val workspace = koin.get<WorkspaceManager>()
        val repository = koin.get<ArtifactRepository>()
        val sessions = koin.get<SessionDao>()
        val id = UUID.randomUUID().toString()
        val sessionId = UUID.randomUUID().toString()
        val name = "verified-$id.pdf"
        val source = File(workspace.rootDir, name)
        val bytes = fixturePdf("Previewed")
        val reference = WorkspaceFileArtifact(
            name,
            name,
            "application/pdf",
            bytes.size.toLong(),
            contentSha256 = Hashing.sha256Hex(bytes),
        )
        val card = ArtifactEntity(id, sessionId, "", name, WORKSPACE_FILE_ARTIFACT_TYPE, reference.encode())
        val picker = PdfPicker(name)
        val export = context.getString(R.string.workspace_export)
        var destination: Uri? = null
        try {
            runBlocking {
                val now = System.currentTimeMillis()
                sessions.insert(SessionEntity(sessionId, "PDF snapshot fixture", now, now))
                source.writeBytes(bytes)
                repository.upsert(card)
            }
            compose.runOnUiThread { picker.register(compose.activity.activityResultRegistry) }
            compose.setContent {
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides picker) {
                    MuseTheme { WorkspaceArtifactOpenHost(card, onDismiss = {}) }
                }
            }
            compose.waitUntil(10_000) {
                compose.onAllNodes(hasContentDescription(export)).fetchSemanticsNodes().size == 1
            }
            compose.onNodeWithContentDescription(export).performClick()
            compose.waitUntil(10_000) { picker.request.get() != null }
            saveInSystemPicker("renamed-$name")
            compose.waitUntil(20_000) { picker.result.get() != null }
            val selected = picker.selected()
            assertTrue(DocumentsContract.isDocumentUri(context, selected))
            destination = selected
            val originalSize = requireNotNull(context.contentResolver.openInputStream(selected)).use { it.readBytes().size }
            assertEquals(0, originalSize)
            compose.runOnIdle { MuseToast.clear() }
            runBlocking {
                when (change) {
                    PdfChange.REPLACE_FILE -> source.writeBytes(fixturePdf("Other bytes"))
                    PdfChange.DELETE_CARD -> check(repository.delete(card.id))
                    PdfChange.REVOKE_SCOPE -> check(workspace.replaceSessionMountScope(sessionId, emptySet()))
                }
            }
            compose.runOnIdle { picker.deliver() }
            val result = if (change == PdfChange.REPLACE_FILE) R.string.workspace_export_saved else R.string.workspace_export_failed
            compose.waitUntil(20_000) { MuseToast.message.value?.text == context.getString(result) }
            if (change == PdfChange.REPLACE_FILE) {
                val saved = checkNotNull(context.contentResolver.openInputStream(selected)).use { it.readBytes() }
                org.junit.Assert.assertArrayEquals(bytes, saved)
            } else {
                val saved = try {
                    context.contentResolver.openInputStream(selected)?.use { it.readBytes() }
                } catch (missing: java.io.FileNotFoundException) {
                    Logger.i("ArtifactCenterActionsTest", "失败的目标由导出流程清理")
                    null
                } catch (revoked: SecurityException) {
                    // Deleting a document also revokes the picker grant on some providers.
                    val access = context.checkUriPermission(
                        selected,
                        android.os.Process.myPid(),
                        android.os.Process.myUid(),
                        Intent.FLAG_GRANT_READ_URI_PERMISSION,
                    )
                    assertEquals(android.content.pm.PackageManager.PERMISSION_DENIED, access)
                    Logger.i("ArtifactCenterActionsTest", "删除后无法再读取所选目标: ${revoked.javaClass.simpleName}")
                    null
                }
                assertTrue(saved == null || saved.isEmpty())
                assertEquals(0, requireNotNull(saved).size)
            }
        } finally {
            compose.runOnUiThread { picker.unregister() }
            destination?.let { uri ->
                runCatching {
                    val current = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                    if (current != null && (current.isEmpty() || current.contentEquals(bytes))) {
                        DocumentsContract.deleteDocument(context.contentResolver, uri)
                    }
                }
                    .onFailure { error -> Logger.i("ArtifactCenterActionsTest", "目标已不可清理: ${error.javaClass.simpleName}") }
            }
            source.delete()
            runBlocking { sessions.deleteById(sessionId) }
        }
    }

    private fun fixturePdf(text: String): ByteArray {
        val pdf = PdfDocument()
        try {
            val page = pdf.startPage(PdfDocument.PageInfo.Builder(144, 144, 1).create())
            page.canvas.drawText(text, 20f, 40f, android.graphics.Paint())
            pdf.finishPage(page)
            return ByteArrayOutputStream().use { out ->
                pdf.writeTo(out)
                out.toByteArray()
            }
        } finally {
            pdf.close()
        }
    }

    @Test
    fun aSecondShareKeepsTheFirstUriAndLargeTextUsesAFile() = runBlocking {
        val context = RecordingShareContext(ApplicationProvider.getApplicationContext())
        val first = ArtifactEntity("first", "", "", "Same title", "html", "<article>first</article>")
        val second = first.copy(id = "second", content = "<article>second</article>")
        shareArtifact(context, first, ArtifactRenderMode.RichWeb)
        val firstUri = context.sharedFile()
        shareArtifact(context, second, ArtifactRenderMode.RichWeb)
        val secondUri = context.sharedFile()

        assertNotEquals(firstUri, secondUri)
        assertEquals("Same_title.html", firstUri.lastPathSegment)
        assertEquals(firstUri.lastPathSegment, secondUri.lastPathSegment)
        assertEquals(first.content, context.read(firstUri))
        assertEquals(second.content, context.read(secondUri))

        val content = "汉".repeat(34_000)
        shareArtifact(context, first.copy(type = "markdown", content = content), ArtifactRenderMode.Markdown)
        assertEquals(content, context.read(context.sharedFile()))
    }

    private class RecordingShareContext(base: Context) : ContextWrapper(base) {
        private var started: Intent? = null

        override fun startActivity(intent: Intent) {
            started = intent
        }

        fun sharedFile(): Uri {
            val chooser = requireNotNull(started)
            val share = requireNotNull(chooser.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java))
            return requireNotNull(share.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java))
        }

        fun read(uri: Uri): String = requireNotNull(contentResolver.openInputStream(uri)).bufferedReader().use { it.readText() }
    }

    // Keep the actual system result pending until the source, card or session has changed.
    private class PdfPicker(private val name: String) : ActivityResultRegistryOwner {
        val request = AtomicReference<Int>()
        val result = AtomicReference<ActivityResult>()
        private lateinit var launcher: ActivityResultLauncher<Intent>

        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int,
                contract: ActivityResultContract<I, O>,
                input: I,
                options: ActivityOptionsCompat?,
            ) {
                assertTrue(contract is ActivityResultContracts.StartActivityForResult)
                val intent = requireNotNull(input as? Intent)
                assertEquals(Intent.ACTION_CREATE_DOCUMENT, intent.action)
                assertEquals(setOf(Intent.CATEGORY_OPENABLE), intent.categories)
                assertEquals("application/pdf", intent.type)
                assertEquals(name, intent.getStringExtra(Intent.EXTRA_TITLE))
                assertTrue(intent.component != null)
                val folder = DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:Documents/MulinExportQa")
                intent.putExtra(DocumentsContract.EXTRA_INITIAL_URI, folder)
                launcher.launch(intent, options)
                assertEquals(null, request.getAndSet(requestCode))
            }
        }

        fun register(registry: ActivityResultRegistry) {
            launcher = registry.register("pdf-$name", ActivityResultContracts.StartActivityForResult()) {
                assertTrue(result.compareAndSet(null, it))
            }
        }

        fun selected(): Uri {
            val response = requireNotNull(result.get())
            assertEquals(Activity.RESULT_OK, response.resultCode)
            val data = requireNotNull(response.data)
            val grants = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            assertEquals(grants, data.flags and grants)
            assertTrue(data.clipData == null)
            val uri = requireNotNull(data.data)
            assertEquals("com.android.externalstorage.documents", uri.authority)
            assertEquals("primary:Documents/MulinExportQa/renamed-$name", DocumentsContract.getDocumentId(uri))
            return uri
        }

        fun deliver() {
            val response = requireNotNull(result.getAndSet(null))
            check(activityResultRegistry.dispatchResult(requireNotNull(request.getAndSet(null)), response.resultCode, response.data))
        }

        fun unregister() {
            if (::launcher.isInitialized) launcher.unregister()
        }
    }

    private class SavePicker : ActivityResultRegistryOwner {
        val request = AtomicReference<Int>()

        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int,
                contract: ActivityResultContract<I, O>,
                input: I,
                options: ActivityOptionsCompat?,
            ) {
                check(contract is ActivityResultContracts.CreateDocument)
                request.set(requestCode)
            }
        }

        fun deliver(uri: Uri) {
            check(activityResultRegistry.dispatchResult(requireNotNull(request.getAndSet(null)), uri))
        }
    }
}
