package io.zer0.muse.ui.artifact

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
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
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.common.Hashing
import io.zer0.muse.R
import io.zer0.muse.data.artifact.ArtifactEntity
import io.zer0.muse.data.artifact.ArtifactRepository
import io.zer0.muse.data.artifact.WORKSPACE_FILE_ARTIFACT_TYPE
import io.zer0.muse.data.artifact.WorkspaceFileArtifact
import io.zer0.muse.data.session.SessionDao
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.theme.MuseTheme
import io.zer0.muse.workspace.WorkspaceManager
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class ArtifactLibraryRemovalDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val repository get() = GlobalContext.get().get<ArtifactRepository>()
    private val workspace get() = GlobalContext.get().get<WorkspaceManager>()

    @Test
    fun removingAReferenceKeepsTheWorkspaceFileReadable() = withArtifact { card, file ->
        openRemoval(card)
        compose.onNodeWithText(context.getString(R.string.ux89_artifact_reference_consequence)).assertIsDisplayed()
        confirm(card)
        awaitReceipt(R.string.ux89_artifact_reference_removed)
        assertNull(runBlocking { repository.getById(card.id) })
        assertEquals(FIXTURE, file.readText())
        assertEquals(
            FIXTURE,
            runBlocking { workspace.readBytes(file.name, workspace.sessionMountIds(card.sessionId)) }
                ?.decodeToString(),
        )
    }

    @Test
    fun independentArtifactUsesItsOwnDeleteActionAndReceipt() = withArtifact(reference = false) { card, _ ->
        openRemoval(card)
        compose.onNodeWithText(context.getString(R.string.ux89_artifact_delete_consequence)).assertIsDisplayed()
        confirm(card)
        awaitReceipt(R.string.ux89_artifact_artifact_deleted)
        assertNull(runBlocking { repository.getById(card.id) })
    }

    @Test
    fun replacingAReferenceWhileItsDialogIsOpenLeavesTheNewRowIntact() = withArtifact { card, file ->
        openRemoval(card)
        val replacement = card.copy(content = WorkspaceFileArtifact("another.txt", "another.txt", "text/plain", 4).encode())
        runBlocking { repository.upsert(replacement) }
        confirm(card)
        awaitDialogText(R.string.ux89_artifact_entry_changed)
        compose.onNode(confirmMatcher(card)).assertDoesNotExist()
        assertEquals(replacement, runBlocking { repository.getById(card.id) })
        assertEquals(FIXTURE, file.readText())
    }

    @Test
    fun aMissingReferenceCannotReportRemovalAgain() = withArtifact { card, file ->
        openRemoval(card)
        check(runBlocking { repository.delete(card.id) })
        confirm(card)
        awaitDialogText(R.string.ux89_artifact_reference_missing)
        compose.onNode(confirmMatcher(card)).assertDoesNotExist()
        assertEquals(FIXTURE, file.readText())
    }

    @Test
    fun revokedSourceAccessIsReportedAndRemovingTheReferenceKeepsTheFile() = withArtifact { card, file ->
        check(runBlocking { workspace.replaceSessionMountScope(card.sessionId, emptySet()) })
        openRemoval(card)
        awaitDialogText(R.string.ux89_artifact_source_access_lost)
        confirm(card)
        awaitReceipt(R.string.ux89_artifact_reference_removed, R.string.ux89_artifact_source_access_lost)
        assertNull(runBlocking { repository.getById(card.id) })
        assertEquals(FIXTURE, file.readText())
    }

    @Test
    fun accessRevokedAfterOpeningTheDialogIsReflectedInTheReceipt() = withArtifact { card, file ->
        openRemoval(card)
        check(runBlocking { workspace.replaceSessionMountScope(card.sessionId, emptySet()) })
        confirm(card)
        awaitReceipt(R.string.ux89_artifact_reference_removed, R.string.ux89_artifact_source_access_lost)
        assertNull(runBlocking { repository.getById(card.id) })
        assertEquals(FIXTURE, file.readText())
    }

    @Test
    fun missingFileShowsUnavailableAndStillAllowsCatalogRemoval() = withArtifact { card, file ->
        check(file.delete())
        openRemoval(card)
        awaitDialogText(R.string.ux89_artifact_source_unavailable)
        confirm(card)
        awaitReceipt(R.string.ux89_artifact_reference_removed, R.string.ux89_artifact_source_unavailable)
        assertNull(runBlocking { repository.getById(card.id) })
    }

    @Test
    fun bytesReplacedAtTheSamePathAreLeftIntact() = withArtifact { card, file ->
        openRemoval(card)
        file.writeText("Replacement bytes")
        confirm(card)
        awaitReceipt(R.string.ux89_artifact_reference_removed, R.string.ux89_artifact_source_unavailable)
        assertNull(runBlocking { repository.getById(card.id) })
        assertEquals("Replacement bytes", file.readText())
    }

    private fun withArtifact(reference: Boolean = true, test: (ArtifactEntity, File) -> Unit) {
        val sessions = GlobalContext.get().get<SessionDao>()
        val id = UUID.randomUUID().toString()
        val file = File(workspace.rootDir, "removal-$id.txt")
        val card = if (reference) {
            val bytes = FIXTURE.encodeToByteArray()
            val source = WorkspaceFileArtifact(
                file.name,
                file.name,
                "text/plain",
                bytes.size.toLong(),
                contentSha256 = Hashing.sha256Hex(bytes),
            )
            ArtifactEntity(id, id, "", file.name, WORKSPACE_FILE_ARTIFACT_TYPE, source.encode())
        } else {
            ArtifactEntity(id, id, "", file.name, "markdown", FIXTURE)
        }
        try {
            runBlocking {
                val now = System.currentTimeMillis()
                sessions.insert(SessionEntity(id, card.title, now, now))
                if (reference) file.writeText(FIXTURE)
                repository.upsert(card)
            }
            compose.setContent { MuseTheme { ArtifactCenterScreen(onBack = {}, repository = repository) } }
            compose.waitUntil(10_000) { compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().size == 1 }
            compose.onNode(hasSetTextAction()).performTextReplacement(card.title)
            test(card, file)
        } finally {
            runBlocking { sessions.deleteById(id) }
            if (file.exists()) check(file.delete())
        }
    }

    private fun openRemoval(card: ArtifactEntity) {
        val more = if (card.type == WORKSPACE_FILE_ARTIFACT_TYPE) {
            context.getString(R.string.ux89_artifact_reference_more, card.title)
        } else {
            context.getString(R.string.settings_mcp_more)
        }
        compose.waitUntil(10_000) {
            compose.onAllNodes(hasContentDescription(more)).fetchSemanticsNodes().size == 1 &&
                compose.onAllNodes(hasText(card.title) and !hasSetTextAction()).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithContentDescription(more).performClick()
        compose.onNodeWithText(action(card)).performClick()
    }

    private fun action(card: ArtifactEntity) = context.getString(
        if (card.type == WORKSPACE_FILE_ARTIFACT_TYPE) {
            R.string.ux89_artifact_remove_reference
        } else {
            R.string.ux89_artifact_delete_artifact
        },
    )

    private fun confirmMatcher(card: ArtifactEntity) = hasText(action(card)) and hasAnyAncestor(isDialog()) and
        SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)

    private fun confirm(card: ArtifactEntity) {
        compose.runOnIdle { MuseToast.clear() }
        compose.onNode(confirmMatcher(card)).performClick()
    }

    private fun awaitDialogText(resource: Int) {
        val message = context.getString(resource)
        compose.waitUntil(10_000) { compose.onAllNodes(hasText(message)).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(message).assertIsDisplayed()
    }

    private fun awaitReceipt(vararg resources: Int) {
        val message = resources.joinToString("\n") { context.getString(it) }
        compose.waitUntil(10_000) { MuseToast.message.value?.text == message }
    }

    private companion object {
        const val FIXTURE = "Workspace file fixture"
    }
}
