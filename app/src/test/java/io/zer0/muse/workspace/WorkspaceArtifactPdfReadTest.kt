package io.zer0.muse.workspace

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.mockk.coEvery
import io.mockk.mockk
import io.zer0.common.Hashing
import io.zer0.muse.data.artifact.ArtifactDao
import io.zer0.muse.data.artifact.ArtifactEntity
import io.zer0.muse.data.artifact.ArtifactRepository
import io.zer0.muse.data.artifact.WORKSPACE_FILE_ARTIFACT_TYPE
import io.zer0.muse.data.artifact.WorkspaceFileArtifact
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class WorkspaceArtifactPdfReadTest {
    private val dao = mockk<ArtifactDao>()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val workspace = WorkspaceManager(context, ArtifactRepository(dao))
    private val original = "%PDF-fixture-one".encodeToByteArray()
    private val next = "%PDF-fixture-two".encodeToByteArray()
    private val file = WorkspaceFileArtifact(
        "fixture.pdf",
        "fixture.pdf",
        "application/pdf",
        original.size.toLong(),
        contentSha256 = Hashing.sha256Hex(original),
    )
    private val card = ArtifactEntity("card", "session", "message", "Fixture", WORKSPACE_FILE_ARTIFACT_TYPE, file.encode())

    @Test
    fun replacementWithEqualLengthDoesNotChangePreviouslyVerifiedBytes() = runTest {
        val source = source(original)
        val snapshot = checkNotNull(workspace.readArtifactPdf(card, file, 1024))
        source.writeBytes(next)

        assertArrayEquals(original, snapshot.bytes)
        assertNull(workspace.readArtifactPdf(card, file, 1024))
    }

    @Test
    fun removedCardAndRevokedSessionScopeBlockSending() = runTest {
        source(original)
        coEvery { dao.getById(card.id) } returns card
        val snapshot = checkNotNull(workspace.readArtifactPdf(card, file, 1024))
        assertTrue(workspace.canSendArtifactPdf(snapshot))

        coEvery { dao.getById(card.id) } returns null
        assertFalse(workspace.canSendArtifactPdf(snapshot))

        coEvery { dao.getById(card.id) } returns card
        assertTrue(workspace.replaceSessionMountScope(card.sessionId, emptySet()))
        assertFalse(workspace.canSendArtifactPdf(snapshot))
        assertNull(workspace.readArtifactPdf(card, file, 1024))
    }

    @Test
    fun oversizedUnhashedAndUnavailableFilesDoNotProduceSnapshots() = runTest {
        assertNull(workspace.readArtifactPdf(card, file, 1024))
        source(original)
        assertNull(workspace.readArtifactPdf(card, file, original.size - 1))
        assertNull(workspace.readArtifactPdf(card, file.copy(contentSha256 = null), 1024))
    }

    private fun source(bytes: ByteArray): File = File(workspace.rootDir, file.path).also { it.writeBytes(bytes) }
}
