package io.zer0.muse.ui.media

import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.zer0.muse.R
import io.zer0.muse.data.media.MediaAssetStorage
import io.zer0.muse.data.media.MediaGenAssetEntity
import io.zer0.muse.data.media.MediaGenDao
import io.zer0.muse.data.media.MediaGenTaskEntity
import io.zer0.muse.data.media.MediaGenerationManager
import io.zer0.muse.ui.theme.MuseTheme
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext

@RunWith(AndroidJUnit4::class)
class MediaStudioImagePreviewDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun taskSearchOnlyBrowsesItsImagesAndSharesTheSelectedRowWhenTheFileIsShared() {
        val context = compose.activity
        val dao = GlobalContext.get().get<MediaGenDao>()
        val manager = GlobalContext.get().get<MediaGenerationManager>()
        val storage = GlobalContext.get().get<MediaAssetStorage>()
        val sharedMime = AtomicReference<String>()
        val taskId = UUID.randomUUID().toString()
        val time = System.currentTimeMillis()
        val task = MediaGenTaskEntity(
            id = taskId,
            kind = MediaGenTaskEntity.KIND_IMAGE,
            status = MediaGenTaskEntity.STATUS_SUCCEEDED,
            prompt = "Task preview fixture",
            providerId = "fixture",
            modelId = "fixture-long-provider-model-name-that-must-fit-in-the-photo-details-and-not-overlap-the-close-button",
            createdAt = time,
            updatedAt = time,
        )
        val file = File.createTempFile("gallery-preview-", ".png", context.cacheDir)
        val first = MediaGenAssetEntity(
            id = "$taskId-first",
            taskId = taskId,
            kind = task.kind,
            localPath = file.absolutePath,
            mimeType = "image/png",
            prompt = "Task preview first image",
            modelId = task.modelId,
            providerId = task.providerId,
            createdAt = time,
        )
        val second = first.copy(id = "$taskId-second", mimeType = "image/jpeg", prompt = "Task preview second image")
        val other = first.copy(id = "$taskId-other", taskId = "other-$taskId", prompt = "Unrelated image")
        try {
            val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
            file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            bitmap.recycle()
            val selected = runBlocking {
                dao.upsertTask(task)
                dao.insertAssets(listOf(first, second))
                requireNotNull(dao.getTaskWithAssets(taskId)).assets.last()
            }
            compose.setContent {
                val base = LocalContext.current
                val recordingContext = remember(base) {
                    object : ContextWrapper(base) {
                        override fun startActivity(intent: Intent) {
                            check(intent.action == Intent.ACTION_CHOOSER)
                            val share = intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                            sharedMime.set(requireNotNull(share).type)
                        }
                    }
                }
                val density = LocalDensity.current
                val widthScale = LocalConfiguration.current.screenWidthDp / 320f
                CompositionLocalProvider(
                    LocalContext provides recordingContext,
                    LocalDensity provides Density(density.density * widthScale.coerceAtLeast(1f), fontScale = 1.5f),
                ) {
                    MuseTheme(darkTheme = true) {
                        MediaStudioGalleryTab(
                            tasks = listOf(task),
                            assets = listOf(other, first, second),
                            storage = storage,
                            manager = manager,
                            scope = rememberCoroutineScope(),
                            onGoCreateImage = {},
                            onGoCreateVideo = {},
                            onReuseImageParams = {},
                            onUseImageForVideo = {},
                        )
                    }
                }
            }
            compose.onNode(hasSetTextAction()).performTextReplacement(taskId)
            val tile = hasText(selected.prompt) and hasClickAction() and isEnabled()
            compose.waitUntil(10_000) {
                compose.onAllNodes(tile).fetchSemanticsNodes().isNotEmpty() &&
                    compose.onAllNodes(hasText(other.prompt)).fetchSemanticsNodes().isEmpty()
            }
            compose.onNode(tile).performClick()
            val inPreview = hasAnyAncestor(isDialog())
            compose.onNode(hasText(selected.prompt) and inPreview).assertIsDisplayed()
            compose.onNode(hasText("2 / 2") and inPreview).assertIsDisplayed()
            val share = hasContentDescription(context.getString(R.string.common_share)) and isEnabled() and inPreview
            compose.waitUntil(10_000) { compose.onAllNodes(share).fetchSemanticsNodes().isNotEmpty() }
            val favorite = hasContentDescription(context.getString(R.string.chat_favorite_add)) and isEnabled() and inPreview
            val delete = hasContentDescription(context.getString(R.string.media_studio_delete_asset_cd)) and isEnabled() and inPreview
            compose.onNode(favorite).assertIsDisplayed()
            compose.onNode(delete).assertIsDisplayed()
            compose.onNode(hasContentDescription(context.getString(R.string.common_close)) and isEnabled() and inPreview)
                .assertIsDisplayed()
            compose.onNode(hasText(selected.modelId) and inPreview).assertIsDisplayed()
            val screenshot = requireNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot())
            try {
                File(context.cacheDir, "muse-image-dark-gallery.png").outputStream().use {
                    check(screenshot.compress(Bitmap.CompressFormat.PNG, 100, it))
                }
            } finally {
                screenshot.recycle()
            }
            compose.onNode(share).performClick()
            compose.waitUntil(10_000) { sharedMime.get() != null }
            assertEquals(selected.mimeType, sharedMime.get())
            sharedMime.set(null)
            val selectedImage = hasContentDescription(context.getString(R.string.chat_image_page_cd, 2, 2)) and inPreview
            compose.onNode(selectedImage).performTouchInput { swipeRight() }
            val firstPage = hasText("1 / 2") and inPreview
            compose.waitUntil(10_000) {
                compose.onAllNodes(firstPage).fetchSemanticsNodes().isNotEmpty() &&
                    compose.onAllNodes(share).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNode(share).performClick()
            compose.waitUntil(10_000) { sharedMime.get() != null }
            val previous = listOf(first, second).single { it.id != selected.id }
            assertEquals(previous.mimeType, sharedMime.get())

            compose.onNode(favorite).performClick()
            compose.waitUntil(10_000) { runBlocking { dao.getAssetById(previous.id)?.favorite == true } }
            assertEquals(false, runBlocking { dao.getAssetById(selected.id)?.favorite })

            compose.onNode(delete).performClick()
            val target = hasText(context.getString(R.string.common_confirm_delete_message, previous.prompt)) and inPreview
            compose.waitUntil(10_000) { compose.onAllNodes(target).fetchSemanticsNodes().isNotEmpty() }
            compose.onNode(target).assertIsDisplayed()
            compose.onNode(hasText(context.getString(R.string.common_cancel)) and isEnabled() and inPreview).performClick()
        } finally {
            runBlocking {
                dao.deleteAsset(first.id, first.localPath, first.thumbnailPath, first.createdAt)
                dao.deleteAsset(second.id, second.localPath, second.thumbnailPath, second.createdAt)
                dao.deleteTask(taskId)
            }
            file.delete()
        }
    }
}
