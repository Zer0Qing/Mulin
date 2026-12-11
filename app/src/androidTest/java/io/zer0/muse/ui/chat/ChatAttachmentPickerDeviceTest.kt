package io.zer0.muse.ui.chat

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.core.app.ActivityOptionsCompat
import androidx.core.content.FileProvider
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.ui.theme.MuseTheme
import io.zer0.muse.workspace.WorkspaceManager
import java.io.File
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext

@RunWith(AndroidJUnit4::class)
class ChatAttachmentPickerDeviceTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun fileAndCameraResultsStayWithTheInputThatOpenedThem() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val koin = GlobalContext.get()
        val database = koin.get<MuseDb>()
        val workspace = koin.get<WorkspaceManager>()
        val viewModel = koin.get<ChatViewModel>()
        val settings = koin.get<SettingsRepository>()
        val pasteWasEnabled = runBlocking { settings.pasteAsFileEnabledFlow.first() }
        val previousSession = viewModel.snapshot.currentSessionId
        val original = UUID.randomUUID().toString()
        val other = UUID.randomUUID().toString()
        val picker = AttachmentPickerRegistry()
        val file = File.createTempFile("chat-attachment-fixture-", ".txt", context.cacheDir)
        file.writeText("Attachment selected through the editor")
        val fileUri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val video = File.createTempFile("chat-attachment-video-", ".mp4", context.cacheDir)
        InstrumentationRegistry.getInstrumentation().context.assets.open("media/video-preview.mp4").use { input ->
            video.outputStream().use { input.copyTo(it) }
        }
        val videoUri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", video)
        var importedPath: String? = null
        var importedVideoPath: String? = null
        var pastedPath: String? = null
        var newSession: String? = null

        fun switchTo(id: String) {
            compose.runOnIdle { viewModel.switchSession(id) }
            compose.waitUntil(15_000) {
                effectiveChatSessionId(viewModel.snapshot) == id && !viewModel.snapshot.isSwitchingSession
            }
        }
        fun tapAttachment(label: Int) {
            compose.onNodeWithContentDescription(context.getString(R.string.chat_tools_cd)).performClick()
            val item = compose.onNodeWithText(context.getString(label))
            compose.waitUntil(10_000) { item.isDisplayed() }
            item.performClick()
        }
        fun takePhoto(): Uri {
            tapAttachment(R.string.chat_tool_camera)
            compose.waitUntil(10_000) { picker.permission != null || picker.capture != null }
            compose.runOnIdle { picker.allowCameraIfRequested() }
            compose.waitUntil(10_000) { picker.capture != null }
            val destination = requireNotNull(picker.capture).second
            val bitmap = Bitmap.createBitmap(24, 24, Bitmap.Config.ARGB_8888)
            try {
                requireNotNull(context.contentResolver.openOutputStream(destination)).use { output ->
                    assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 90, output))
                }
            } finally {
                bitmap.recycle()
            }
            return destination
        }

        try {
            runBlocking {
                settings.savePasteAsFileEnabled(true)
                database.sessionDao().insert(SessionEntity(original, "Original attachment chat", 1, 1))
                database.sessionDao().insert(SessionEntity(other, "Other attachment chat", 1, 1))
            }
            compose.setContent {
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides picker) {
                    MuseTheme { ChatScreen(onOpenProviderSettings = {}, viewModel = viewModel) }
                }
            }
            switchTo(original)
            compose.waitUntil(10_000) { viewModel.snapshot.pasteAsFileEnabled }
            val fullPaste = "Full text line\n".repeat(3_000)
            val pasteDialog = compose.onNodeWithText(context.getString(R.string.chat_paste_as_file_title))
            compose.onNode(hasSetTextAction()).performTextReplacement(fullPaste)
            pasteDialog.assertExists()
            switchTo(other)
            pasteDialog.assertDoesNotExist()
            assertTrue(viewModel.snapshot.pendingDocuments.isEmpty())

            switchTo(original)
            compose.onNode(hasSetTextAction()).performTextReplacement(fullPaste)
            compose.onNodeWithText(context.getString(R.string.chat_paste_as_file_attach)).performClick()
            compose.waitUntil(15_000) { viewModel.snapshot.pendingDocuments.isNotEmpty() }
            val pastedFile = viewModel.snapshot.pendingDocuments.single()
            val savedPath = requireNotNull(pastedFile.workspacePath)
            pastedPath = savedPath
            assertEquals(WorkspaceManager.ReadResult.Success(fullPaste), runBlocking { workspace.readFile(savedPath) })
            assertEquals("", viewModel.snapshot.input)
            compose.runOnIdle { viewModel.removePendingDocument(pastedFile) }

            tapAttachment(R.string.chat_tool_attachment)
            compose.waitUntil(10_000) { picker.document != null }
            switchTo(other)
            compose.runOnIdle { picker.returnDocument(fileUri) }
            assertTrue(viewModel.snapshot.pendingDocuments.isEmpty())

            switchTo(original)
            assertTrue(viewModel.snapshot.pendingDocuments.isEmpty())
            tapAttachment(R.string.chat_tool_attachment)
            compose.waitUntil(10_000) { picker.document != null }
            compose.runOnIdle { picker.returnDocument(fileUri) }
            compose.waitUntil(15_000) { viewModel.snapshot.pendingDocuments.isNotEmpty() }
            importedPath = viewModel.snapshot.pendingDocuments.single().workspacePath
            assertTrue(requireNotNull(importedPath).startsWith("attachments/"))

            val discardedPhoto = takePhoto()
            switchTo(other)
            compose.runOnIdle { picker.returnPhoto() }
            assertTrue(viewModel.snapshot.pendingImages.isEmpty())
            assertTrue(!File(context.cacheDir, requireNotNull(discardedPhoto.lastPathSegment)).exists())

            switchTo(original)
            assertEquals(importedPath, viewModel.snapshot.pendingDocuments.single().workspacePath)
            val savedPhoto = takePhoto()
            compose.runOnIdle { picker.returnPhoto() }
            compose.waitUntil(15_000) {
                viewModel.snapshot.pendingImages.size == 1 &&
                    !File(context.cacheDir, requireNotNull(savedPhoto.lastPathSegment)).exists()
            }

            tapAttachment(R.string.chat_tool_photo)
            compose.waitUntil(10_000) { picker.gallery != null }
            compose.runOnIdle { picker.returnGallery(videoUri) }
            compose.waitUntil(15_000) { viewModel.snapshot.pendingDocuments.size == 2 }
            val videoAttachment = viewModel.snapshot.pendingDocuments.last()
            importedVideoPath = requireNotNull(videoAttachment.workspacePath)
            assertEquals(video.length(), videoAttachment.sizeBytes)
            assertTrue(videoAttachment.videoFrames.isNotEmpty())
            compose.runOnIdle { viewModel.removePendingDocument(videoAttachment) }
            assertEquals(1, viewModel.snapshot.pendingImages.size)

            compose.runOnIdle { viewModel.createNewSession() }
            compose.waitUntil(15_000) {
                effectiveChatSessionId(viewModel.snapshot) != original && !viewModel.snapshot.isSwitchingSession
            }
            newSession = effectiveChatSessionId(viewModel.snapshot)
            assertTrue(viewModel.snapshot.pendingDocuments.isEmpty())
            assertTrue(viewModel.snapshot.pendingImages.isEmpty())
            switchTo(original)
            assertEquals(1, viewModel.snapshot.pendingDocuments.size)
            assertEquals(1, viewModel.snapshot.pendingImages.size)
        } finally {
            compose.runOnIdle { previousSession?.let(viewModel::switchSession) }
            runBlocking {
                settings.savePasteAsFileEnabled(pasteWasEnabled)
                importedPath?.let { workspace.delete(it) }
                importedVideoPath?.let { workspace.delete(it) }
                pastedPath?.let { workspace.delete(it) }
                listOfNotNull(original, other, newSession).forEach { database.sessionDao().deleteById(it) }
            }
            file.delete()
            video.delete()
        }
    }

    private class AttachmentPickerRegistry : ActivityResultRegistryOwner {
        @Volatile var permission: Int? = null
        @Volatile var document: Int? = null
        @Volatile var gallery: Int? = null
        @Volatile var capture: Pair<Int, Uri>? = null

        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int,
                contract: ActivityResultContract<I, O>,
                input: I,
                options: ActivityOptionsCompat?,
            ) {
                when (contract) {
                    is ActivityResultContracts.RequestPermission -> permission = requestCode
                    is ActivityResultContracts.OpenDocument -> document = requestCode
                    is ActivityResultContracts.PickMultipleVisualMedia -> gallery = requestCode
                    is ActivityResultContracts.TakePicture -> capture = requestCode to requireNotNull(input as? Uri)
                    else -> error("Unexpected attachment picker")
                }
            }
        }

        fun allowCameraIfRequested() {
            val code = permission ?: return
            permission = null
            check(activityResultRegistry.dispatchResult(code, true))
        }

        fun returnDocument(uri: Uri) {
            val code = requireNotNull(document)
            document = null
            check(activityResultRegistry.dispatchResult(code, uri))
        }

        fun returnPhoto() {
            val code = requireNotNull(capture).first
            capture = null
            check(activityResultRegistry.dispatchResult(code, true))
        }

        fun returnGallery(uri: Uri) {
            val code = requireNotNull(gallery)
            gallery = null
            check(activityResultRegistry.dispatchResult(code, listOf(uri)))
        }
    }
}
