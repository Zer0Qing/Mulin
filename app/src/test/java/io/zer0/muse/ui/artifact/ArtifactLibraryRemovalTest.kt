package io.zer0.muse.ui.artifact

import io.zer0.muse.data.artifact.ArtifactEntity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException

class ArtifactLibraryRemovalTest {
    private val reference = ArtifactEntity("entry", "session", "message", "Fixture", "workspace_file", "source.pdf")

    @Test
    fun exactReferenceRemovesOnlyItsRow() = runBlocking {
        val other = reference.copy(id = "second-reference")
        val rows = mutableMapOf(reference.id to reference, other.id to other)

        val outcome = removeConfirmedLibraryArtifact(reference, rows::get) { rows.remove(it) != null }

        assertEquals(ArtifactLibraryRemoval.REMOVED, outcome)
        assertEquals(mapOf(other.id to other), rows)
    }

    @Test
    fun exactIndependentArtifactKeepsTheDeleteOperation() = runBlocking {
        val artifact = reference.copy(type = "markdown", content = "Independent document")
        val rows = mutableMapOf(artifact.id to artifact)

        assertEquals(
            ArtifactLibraryRemoval.REMOVED,
            removeConfirmedLibraryArtifact(artifact, rows::get) {
                rows.remove(it) != null
            },
        )
        assertEquals(emptyMap<String, ArtifactEntity>(), rows)
    }

    @Test
    fun relinkedOrReplacedRowRequiresNewConfirmation() = runBlocking {
        val replacements = listOf(
            reference.copy(content = "replacement.pdf"),
            reference.copy(title = "Renamed"),
            reference.copy(type = "markdown"),
            reference.copy(createdAt = reference.createdAt + 1),
        )
        replacements.forEach { replacement ->
            assertEquals(
                ArtifactLibraryRemoval.CHANGED,
                removeConfirmedLibraryArtifact(reference, { replacement }) {
                    error("Changed row reached delete")
                },
            )
        }
    }

    @Test
    fun missingRowDoesNotAttemptADelete() = runBlocking {
        assertEquals(
            ArtifactLibraryRemoval.MISSING,
            removeConfirmedLibraryArtifact(reference, { null }) {
                error("Missing row reached delete")
            },
        )
    }

    @Test
    fun zeroAffectedRowsCannotReportSuccess() = runBlocking {
        assertEquals(ArtifactLibraryRemoval.MISSING, removeConfirmedLibraryArtifact(reference, { reference }) { false })
    }

    @Test
    fun writeFailureReachesTheCaller() {
        val failure = IOException("write failed")
        assertEquals(
            failure,
            assertThrows(IOException::class.java) {
                runBlocking { removeConfirmedLibraryArtifact(reference, { reference }) { throw failure } }
            },
        )
    }
}
