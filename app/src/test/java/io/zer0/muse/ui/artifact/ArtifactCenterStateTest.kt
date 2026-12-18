package io.zer0.muse.ui.artifact

import androidx.compose.runtime.saveable.SaveableStateRegistry
import io.zer0.muse.data.artifact.ArtifactEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class ArtifactCenterStateTest {
    private val artifact = ArtifactEntity(
        id = "presentation:reply",
        sessionId = "session",
        messageId = "reply",
        type = "presentation",
        content = "{}",
        title = "Draft",
    )

    @Test
    fun restoredIdReloadsTheSameEditorWithoutAnInMemoryArtifact() = runTest {
        val state = SaveableStateRegistry(restoredValues = null, canBeSaved = { it is String })
        state.registerProvider("openedArtifactId") { artifact.id }
        val recreated = SaveableStateRegistry(state.performSave(), canBeSaved = { it is String })
        val recoveredId = recreated.consumeRestored("openedArtifactId") as? String
        val requestedIds = mutableListOf<String>()

        val opened = restoreOpenedArtifact(recoveredId) { id ->
            requestedIds += id
            artifact.takeIf { it.id == id }
        }.first()

        assertEquals(listOf(artifact.id), requestedIds)
        assertEquals(OpenArtifactState.Ready(artifact), opened)
        assertEquals(OpenArtifactState.Missing, restoreOpenedArtifact("deleted") { null }.first())
    }

    @Test
    fun confirmedEmptyLibraryAndNoSearchMatchAreDistinct() {
        assertEquals(ArtifactLibraryState.Empty, artifactLibraryState(emptyList(), false, false))
        assertEquals(ArtifactLibraryState.NoMatch, artifactLibraryState(emptyList(), false, true))
        val items = listOf(LibraryItem.Artifact(artifact, null))
        assertEquals(ArtifactLibraryState.Content(items, true), artifactLibraryState(items, true, false))
    }
}
