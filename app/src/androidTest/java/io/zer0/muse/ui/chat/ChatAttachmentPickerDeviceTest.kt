package io.zer0.muse.ui.chat

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.view.View
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.core.app.ActivityOptionsCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.ui.theme.MuseTheme
import io.zer0.muse.workspace.WorkspaceManager
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class ChatAttachmentPickerDeviceTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun systemGalleryLaunchesAndCancelLeavesTheDraftEmpty() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val intent = OrderedVisualAttachmentContract().createIntent(context, true)
        val manager = context.packageManager
        val target = requireNotNull(intent.resolveActivity(manager))
        val gallery = Intent(Intent.ACTION_PICK).setDataAndType(android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "image/*")
        if (gallery.resolveActivity(manager) != null) assertTrue(intent.action != Intent.ACTION_OPEN_DOCUMENT)
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        fun focused(packageName: String): Boolean {
            if (automation.rootInActiveWindow?.packageName?.toString() == packageName) return true
            // 部分旧图库用独立渲染窗口，不向辅助服务提供根节点。
            return android.os.ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand("dumpsys window"))
                .bufferedReader().useLines { lines ->
                    lines.any { it.contains("mCurrentFocus=Window{") && it.contains(" $packageName/") }
                }
        }
        var picked = emptyList<Uri>()
        compose.setContent {
            val launch = rememberVisualAttachmentPicker({ "sample-chat" }) { _, uris -> picked = uris }
            androidx.compose.material3.TextButton(onClick = { launch(false, true) }) {
                androidx.compose.material3.Text(context.getString(R.string.native_chat_gallery))
            }
        }
        compose.onNodeWithText(context.getString(R.string.native_chat_gallery)).performClick()
        try {
            compose.waitUntil(10_000) { focused(target.packageName) }
            android.util.Log.i("GalleryRouteTest", "${intent.action} -> ${target.flattenToShortString()}")
        } finally {
            if (focused(target.packageName)) {
                automation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
            }
        }
        compose.waitUntil(10_000) { focused(context.packageName) }
        compose.runOnIdle { assertTrue(picked.isEmpty()) }
    }

    @Test
    fun fileAndCameraResultsStayWithTheInputThatOpenedThem() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val koin = GlobalContext.get()
        val database = koin.get<MuseDb>()
        val workspace = koin.get<WorkspaceManager>()
        val viewModel = koin.get<ChatViewModel>()
        val settings = koin.get<SettingsRepository>()
        val pasteWasEnabled = runBlocking { settings.pasteAsFileEnabledFlow.first() }
        val sessions = koin.get<SessionRepository>()
        val previousSession = runBlocking { settings.getViewedSessionId() }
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
        val authority = "${context.packageName}.fileprovider"
        val videoUri = FileProvider.getUriForFile(context, authority, video)
        val syntheticPhotos = (0 until 13).map { index ->
            File.createTempFile("chat-attachment-gallery-", ".jpg", context.cacheDir).also { file ->
                val bitmap = Bitmap.createBitmap(24, 24, Bitmap.Config.ARGB_8888)
                try {
                    bitmap.eraseColor(android.graphics.Color.rgb(index * 19, 120, index * 13))
                    file.outputStream().use { output -> assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 90, output)) }
                } finally {
                    bitmap.recycle()
                }
            }
        }
        val imageUris = syntheticPhotos.map { FileProvider.getUriForFile(context, authority, it) }.reversed()
        val unavailableUri = FileProvider.getUriForFile(context, authority, File(context.cacheDir, "${UUID.randomUUID()}.jpg"))
        val expectedImages = runBlocking { imageUris.map { readImageContentBase64(it, context) } }
        assertEquals(imageUris.size, expectedImages.filter(String::isNotBlank).distinct().size)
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
            val caption = context.getString(label)
            if (label == R.string.native_chat_gallery) {
                compose.onNodeWithTag(TOOL_SHEET_MEDIA_TAG).performScrollToNode(hasText(caption))
            }
            compose.tapChatSheetAction(caption)
        }
        fun takePhoto(): Uri {
            compose.onNodeWithContentDescription(context.getString(R.string.chat_tools_cd)).performClick()
            val camera = compose.onNodeWithText(context.getString(R.string.chat_tool_camera))
            val needsPermission = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) !=
                PackageManager.PERMISSION_GRANTED
            camera.assertIsDisplayed().performClick()
            if (needsPermission) {
                compose.waitUntil(10_000) { picker.permission != null }
                compose.runOnIdle { picker.allowCamera() }
            }
            compose.waitForIdle()
            assertEquals(null, picker.capture)
            // The first tap opens the preview even when permission was already granted.
            val rtl = context.resources.configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL
            compose.onNodeWithTag(TOOL_SHEET_MEDIA_TAG).assertIsDisplayed().performTouchInput {
                val inset = height / 2f
                click(Offset(if (rtl) width - inset else inset, center.y))
            }
            compose.runOnIdle {
                // A synthetic grant does not change the system permission checked by the capture launcher.
                if (picker.permission != null) picker.allowCamera()
            }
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
            val recipient = requireNotNull(viewModel.visualAttachmentRecipient())
            compose.runOnIdle { picker.returnDocument(fileUri) }
            compose.waitUntil(15_000) {
                check(viewModel.visualAttachmentRecipient() == recipient) { "Document recipient changed" }
                check(viewModel.snapshot.errors.isEmpty()) { viewModel.snapshot.errors.joinToString { it.message } }
                viewModel.snapshot.pendingDocuments.isNotEmpty()
            }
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

            tapAttachment(R.string.native_chat_gallery)
            compose.waitUntil(10_000) { picker.gallery != null }
            val cameraImage = viewModel.snapshot.pendingImages.single()
            compose.runOnIdle { picker.returnGallery(imageUris.take(6) + unavailableUri + imageUris.drop(6) + videoUri) }
            compose.waitUntil(15_000) {
                val current = viewModel.snapshot
                val videoFrames = current.pendingDocuments.lastOrNull()?.videoFrames.orEmpty().size
                current.pendingDocuments.size == 2 && current.pendingImages.size == expectedImages.size + 1 + videoFrames
            }
            val videoAttachment = viewModel.snapshot.pendingDocuments.last()
            importedVideoPath = requireNotNull(videoAttachment.workspacePath)
            assertEquals(video.length(), videoAttachment.sizeBytes)
            assertTrue(videoAttachment.videoFrames.isNotEmpty())
            compose.runOnIdle { viewModel.removePendingDocument(videoAttachment) }
            assertEquals(listOf(cameraImage) + expectedImages, viewModel.snapshot.pendingImages)

            tapAttachment(R.string.native_chat_gallery)
            compose.waitUntil(10_000) { picker.gallery != null }
            compose.runOnIdle { picker.returnGallery(listOf(imageUris.first())) }
            compose.waitUntil(15_000) { viewModel.snapshot.pendingImages.size == expectedImages.size + 2 }
            val appendedImages = listOf(cameraImage) + expectedImages + expectedImages.first()
            assertEquals(appendedImages, viewModel.snapshot.pendingImages)

            // A new chat can reuse a pre-existing empty conversation. Only remove test-owned IDs.
            val existing = runBlocking { database.sessionDao().listAllIds().toSet() }
            compose.runOnIdle { viewModel.createNewSession() }
            compose.waitUntil(15_000) {
                effectiveChatSessionId(viewModel.snapshot) != original && !viewModel.snapshot.isSwitchingSession
            }
            newSession = effectiveChatSessionId(viewModel.snapshot)?.takeUnless { it in existing }
            assertTrue(viewModel.snapshot.pendingDocuments.isEmpty())
            assertTrue(viewModel.snapshot.pendingImages.isEmpty())
            switchTo(original)
            assertEquals(1, viewModel.snapshot.pendingDocuments.size)
            assertEquals(appendedImages, viewModel.snapshot.pendingImages)
        } finally {
            // Finish saving the attachment draft before removing the synthetic chat and its files.
            if (effectiveChatSessionId(viewModel.snapshot) == original) switchTo(other)
            runBlocking {
                settings.savePasteAsFileEnabled(pasteWasEnabled)
                importedPath?.let { workspace.delete(it) }
                importedVideoPath?.let { workspace.delete(it) }
                pastedPath?.let { workspace.delete(it) }
                listOfNotNull(original, other, newSession).distinct().forEach { sessions.deleteSession(it) }
                settings.saveViewedSessionId(previousSession)
            }
            file.delete()
            video.delete()
            syntheticPhotos.forEach { it.delete() }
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
                    is ActivityResultContracts.RequestPermission -> {
                        check(input == Manifest.permission.CAMERA)
                        permission = requestCode
                    }
                    is ActivityResultContracts.OpenDocument -> document = requestCode
                    is OrderedVisualAttachmentContract -> {
                        val context = ApplicationProvider.getApplicationContext<Context>()
                        val launched = contract.createIntent(context, requireNotNull(input as? Boolean))
                        val galleryIntent = Intent(Intent.ACTION_PICK).setType("image/*")
                        if (galleryIntent.resolveActivity(context.packageManager) != null) {
                            assertTrue(launched.action != Intent.ACTION_OPEN_DOCUMENT)
                        }
                        gallery = requestCode
                    }
                    is ActivityResultContracts.TakePicture -> capture = requestCode to requireNotNull(input as? Uri)
                    else -> error("Unexpected attachment picker")
                }
            }
        }

        fun allowCamera() {
            val code = requireNotNull(permission)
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

        fun returnGallery(uris: List<Uri>) {
            val code = requireNotNull(gallery)
            gallery = null
            val intent = Intent().setData(uris.last()).apply {
                clipData = ClipData.newRawUri("Gallery result", uris.first()).apply {
                    uris.drop(1).forEach { addItem(ClipData.Item(it)) }
                }
            }
            check(activityResultRegistry.dispatchResult(code, Activity.RESULT_OK, intent))
        }
    }
}
