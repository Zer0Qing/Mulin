package io.zer0.muse.ui.assistant

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.core.app.ActivityOptionsCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.muse.R
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.assistant.AvatarStorage
import io.zer0.muse.ui.theme.MuseTheme
import java.io.File
import java.io.RandomAccessFile
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext

@RunWith(AndroidJUnit4::class)
class AssistantAvatarDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val repo get() = GlobalContext.get().get<AssistantRepository>()

    @Test
    fun previewsBeforeReplacingAndRemovesOnlyTheUnsharedImage() {
        val id = UUID.randomUUID().toString()
        val cloneId = "$id-copy"
        val original = File(context.filesDir, "avatars/assistant_${id}_old.png")
        val selected = File(context.cacheDir, "$id-selected.png")
        val invalid = File(context.cacheDir, "$id-invalid.png")
        val oversized = File(context.cacheDir, "$id-oversized.png")
        val picker = Picker()
        var published: File? = null
        try {
            writeImage(original, Color.RED)
            writeImage(selected, Color.BLUE)
            invalid.writeText("not an image")
            RandomAccessFile(oversized, "rw").use {
                it.setLength(AvatarStorage.MAX_AVATAR_MIB * 1024L * 1024L + 1L)
            }
            runBlocking {
                repo.upsert(AssistantEntity(id, "Avatar fixture", avatarEmoji = "🌱", avatarImageUrl = original.absolutePath))
                repo.cloneAssistant(id, cloneId) { "$it copy" }
            }
            compose.runOnUiThread { compose.activity.enableEdgeToEdge() }
            compose.setContent {
                MuseTheme {
                    CompositionLocalProvider(LocalActivityResultRegistryOwner provides picker) {
                        AssistantBasicPage(id, onBack = {})
                    }
                }
            }

            pick(picker, invalid)
            awaitText(context.getString(R.string.assistant_avatar_unreadable))
            assertEquals(original.absolutePath, avatarPath(id))
            pick(picker, oversized)
            awaitText(context.getString(R.string.assistant_avatar_too_large, AvatarStorage.MAX_AVATAR_MIB))
            assertEquals(original.absolutePath, avatarPath(id))

            pick(picker, selected)
            awaitPreview()
            assertEquals(original.absolutePath, avatarPath(id))
            dialogButton(R.string.common_cancel).performClick()
            awaitNoDialog()
            assertEquals(original.absolutePath, avatarPath(id))

            pick(picker, selected)
            awaitPreview()
            dialogButton(R.string.assistant_avatar_apply).assertIsEnabled().performClick()
            compose.waitUntil(10_000) { avatarPath(id) != original.absolutePath }
            awaitNoDialog()
            published = File(avatarPath(id))
            assertArrayEquals(selected.readBytes(), published.readBytes())
            assertEquals(original.absolutePath, avatarPath(cloneId))
            assertTrue(original.isFile)

            clickPageButton(R.string.assistant_avatar_remove)
            awaitText(context.getString(R.string.assistant_avatar_remove_title))
            assertEquals(published.absolutePath, avatarPath(id))
            dialogButton(R.string.assistant_avatar_remove).performClick()
            awaitNoDialog()
            awaitText(context.getString(R.string.assistant_avatar_choose))
            assertEquals("", avatarPath(id))
            assertFalse(published.exists())
            assertTrue(original.isFile)
            runBlocking {
                repo.update(cloneId) { it.copy(avatarImageUrl = "") }
                repo.discardUnreferencedAvatar(Uri.fromFile(original).toString())
            }
            assertFalse(original.exists())
        } finally {
            runBlocking {
                repo.delete(id)
                repo.delete(cloneId)
            }
            listOfNotNull(original, selected, invalid, oversized, published).forEach { it.delete() }
        }
    }

    private fun pick(picker: Picker, file: File) {
        clickPageButton(R.string.assistant_avatar_replace)
        compose.waitUntil(10_000) { picker.requestCode.get() != 0 }
        compose.runOnUiThread { picker.deliver(Uri.fromFile(file)) }
    }

    private fun clickPageButton(resource: Int) {
        val caption = context.getString(resource)
        awaitText(caption)
        compose.onNodeWithText(caption).assertIsEnabled().performClick()
    }

    private fun awaitPreview() {
        awaitText(context.getString(R.string.assistant_avatar_preview))
        val ready = dialogLabel(R.string.assistant_avatar_apply) and isEnabled()
        compose.waitUntil(10_000) { compose.onAllNodes(ready).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun awaitText(caption: String) =
        compose.waitUntil(10_000) { compose.onAllNodes(hasText(caption), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }

    private fun awaitNoDialog() =
        compose.waitUntil(10_000) { compose.onAllNodes(isDialog(), useUnmergedTree = true).fetchSemanticsNodes().isEmpty() }

    private fun dialogLabel(resource: Int) = hasText(context.getString(resource)) and hasAnyAncestor(isDialog())

    private fun dialogButton(resource: Int) = compose.onNode(dialogLabel(resource))

    private fun avatarPath(id: String) = runBlocking { requireNotNull(repo.getById(id)).avatarImageUrl }

    private fun writeImage(file: File, color: Int) {
        file.parentFile?.mkdirs()
        val bitmap = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(color)
            file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally {
            bitmap.recycle()
        }
    }

    private class Picker : ActivityResultRegistryOwner {
        val requestCode = AtomicInteger()
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int,
                contract: ActivityResultContract<I, O>,
                input: I,
                options: ActivityOptionsCompat?,
            ) {
                assertEquals("image/*", input)
                this@Picker.requestCode.set(requestCode)
            }
        }

        fun deliver(image: Uri) {
            check(activityResultRegistry.dispatchResult(requestCode.getAndSet(0), image))
        }
    }
}
