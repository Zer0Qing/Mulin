package io.zer0.muse.ui.artifact

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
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
import io.zer0.muse.R
import io.zer0.muse.data.artifact.ArtifactEntity
import io.zer0.muse.data.artifact.ArtifactRepository
import io.zer0.muse.data.session.SessionDao
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.ui.theme.MuseTheme
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext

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
