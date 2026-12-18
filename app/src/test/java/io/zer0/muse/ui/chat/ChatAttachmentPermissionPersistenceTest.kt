package io.zer0.muse.ui.chat

import android.app.Application
import android.content.ContentResolver
import android.content.Context
import android.content.ContextWrapper
import android.database.MatrixCursor
import android.net.Uri
import android.provider.OpenableColumns
import androidx.test.core.app.ApplicationProvider
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.zer0.common.Hashing
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.doc.DocumentParser
import io.zer0.muse.workspace.WorkspaceManager
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ChatAttachmentPermissionPersistenceTest {

    private val source = Uri.parse("content://picker/selected-id")
    private val selectedName = "recording.mp3"
    private val resolver = mockk<ContentResolver>()
    private val context = object : ContextWrapper(ApplicationProvider.getApplicationContext<Context>()) {
        override fun getContentResolver(): ContentResolver = resolver
    }
    private val workspace = mockk<WorkspaceManager>()
    private val accessor = InMemoryChatStateAccessor()
    private val coordinator = ChatDocumentCoordinator(
        accessor,
        mockk<DocumentParser>(),
        mockk<SettingsRepository>(),
        workspaceProvider = { workspace },
    )

    init {
        every { resolver.getType(source) } returns "audio/mpeg"
        every { resolver.query(source, null, null, null, null) } answers {
            MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME)).apply { addRow(arrayOf(selectedName)) }
        }
        coEvery { workspace.mkdir("attachments") } returns WorkspaceManager.OpResult.Success
    }

    @Test
    fun `selected URI uses the new workspace path even when there is a same named file`() = runTest {
        val storedPath = "attachments/recording (1).mp3"
        coEvery { workspace.importFile(source, "attachments", selectedName) } returns
            WorkspaceManager.FileImportResult.Success(storedPath, 23L)
        val errors = mutableListOf<String>()

        coordinator.importAttachment(source, context, errors::add)

        val document = accessor.snapshot.pendingDocuments.single()
        assertEquals(storedPath, document.workspacePath)
        assertEquals("audio/mpeg", document.mimeType)
        assertEquals(23L, document.sizeBytes)
        assertTrue(document.content.contains(storedPath))
        assertTrue(errors.isEmpty())
        coVerify(exactly = 1) { workspace.importFile(source, "attachments", selectedName) }
    }

    @Test
    fun `unreadable selection reports a failure and does not produce a pending attachment`() = runTest {
        coEvery { workspace.importFile(source, "attachments", selectedName) } returns
            WorkspaceManager.FileImportResult.Error("无法读取所选文件")
        val errors = mutableListOf<String>()

        coordinator.importAttachment(source, context, errors::add)

        assertEquals(1, errors.size)
        assertTrue(accessor.snapshot.pendingDocuments.isEmpty())
        assertTrue(accessor.snapshot.pendingImages.isEmpty())
    }

    @Test
    fun `copy completed after the original composer changed is cleared without adding the attachment`() = runTest {
        val storedPath = "attachments/recording (1).mp3"
        var current = true
        coEvery { workspace.importFile(source, "attachments", selectedName) } coAnswers {
            current = false
            WorkspaceManager.FileImportResult.Success(storedPath, 23L)
        }
        coEvery { workspace.delete(storedPath) } returns WorkspaceManager.OpResult.Success
        val errors = mutableListOf<String>()

        coordinator.importAttachment(source, context, errors::add, isRecipientCurrent = { current })

        assertTrue(accessor.snapshot.pendingDocuments.isEmpty())
        assertTrue(errors.isEmpty())
        coVerify(exactly = 1) { workspace.delete(storedPath) }
    }

    @Test
    fun `video removal clears only its attached frames after another image was removed`() {
        val firstVideo = PendingDocument(
            name = "first.mp4",
            content = "first",
            charCount = 5,
            persistWithDraft = true,
            videoFrames = listOf(PendingVideoFrame(1, Hashing.sha256Hex("frame-a"))),
        )
        val secondVideo = PendingDocument(
            name = "second.mp4",
            content = "second",
            charCount = 6,
            persistWithDraft = true,
            videoFrames = listOf(PendingVideoFrame(2, Hashing.sha256Hex("frame-b"))),
        )
        val input = ChatUiState(
            inputState = ChatInputState(
                pendingImages = listOf("first image", "frame-a", "frame-b", "another image"),
                pendingDocuments = listOf(firstVideo, secondVideo),
            ),
        )

        val shifted = input.withoutPendingImages(setOf(0))
        val remaining = shifted.withoutPendingDocument(shifted.pendingDocuments.first())

        assertEquals(listOf("frame-b", "another image"), remaining.pendingImages)
        assertEquals(listOf(PendingVideoFrame(0, Hashing.sha256Hex("frame-b"))), remaining.pendingDocuments.single().videoFrames)
        val brokenRestore = remaining.copy(pendingImages = listOf("another image"))
        assertEquals(listOf("another image"), brokenRestore.withoutPendingDocument(remaining.pendingDocuments.single()).pendingImages)
    }
}
