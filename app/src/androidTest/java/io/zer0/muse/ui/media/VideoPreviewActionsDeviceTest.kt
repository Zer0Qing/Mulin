package io.zer0.muse.ui.media

import android.content.ContentUris
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.core.content.FileProvider
import androidx.core.content.IntentCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import io.zer0.muse.R
import io.zer0.muse.ui.theme.MuseTheme
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.ceil
import kotlin.math.floor
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class VideoPreviewActionsDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun openingALocalVideoGrantsAnExternalPlayerReadAccess() {
        withVideoFile { context, file, bytes ->
            val launched = AtomicReference<Intent>()
            showVideo(Uri.fromFile(file).toString(), launched)
            click(R.string.action_more)
            compose.onNode(hasText(label(R.string.media_studio_open_external_player)) and isEnabled()).performClick()

            val intent = requireNotNull(launched.get())
            assertEquals(Intent.ACTION_VIEW, intent.action)
            assertEquals("video/mp4", intent.type)
            val uri = requireNotNull(intent.data)
            assertEquals("content", uri.scheme)
            assertTrue(intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
            assertArrayEquals(bytes, read(context, uri))
        }
    }

    @Test
    @SdkSuppress(minSdkVersion = 29)
    fun documentVideoCanBeSharedAndPublishedToTheGallery() {
        withVideoFile { context, file, bytes ->
            val launched = AtomicReference<Intent>()
            val collection = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            val existing = galleryEntries(context, collection, bytes.size)
            val source = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            try {
                showVideo(source.toString(), launched)
                click(R.string.common_share)
                compose.waitUntil(10_000) { launched.get() != null }
                val chooser = requireNotNull(launched.get())
                assertEquals(Intent.ACTION_CHOOSER, chooser.action)
                val send = requireNotNull(IntentCompat.getParcelableExtra(chooser, Intent.EXTRA_INTENT, Intent::class.java))
                assertEquals("video/mp4", send.type)
                val shared = requireNotNull(IntentCompat.getParcelableExtra(send, Intent.EXTRA_STREAM, Uri::class.java))
                assertArrayEquals(bytes, read(context, shared))

                click(R.string.media_studio_save_to_gallery)
                compose.waitUntil(15_000) {
                    (galleryEntries(context, collection, bytes.size) - existing).any { uri ->
                        read(context, uri).contentEquals(bytes)
                    }
                }
            } finally {
                val added = galleryEntries(context, collection, bytes.size) - existing
                added.filter { read(context, it).contentEquals(bytes) }.forEach {
                    context.contentResolver.delete(it, null, null)
                }
            }
        }
    }

    @Test
    fun darkPlayerShowsReadableControlsAndCanRetryAMissingLocalVideo() {
        withVideoFile { context, file, bytes ->
            check(file.delete())
            val launched = AtomicReference<Intent>()
            val deletions = AtomicInteger()
            compose.setContent {
                val density = LocalDensity.current
                val widthScale = LocalConfiguration.current.screenWidthDp / 320f
                CompositionLocalProvider(
                    LocalDensity provides Density(density.density * widthScale.coerceAtLeast(1f), fontScale = 1.5f),
                ) {
                    MuseTheme(darkTheme = true) {
                        var favorite by remember { mutableStateOf(false) }
                        RecordVideoIntents(launched) {
                            MuseVideoPlayerDialog(
                                Uri.fromFile(file).toString(),
                                onDismiss = {},
                                isFavorite = favorite,
                                onToggleFavorite = { favorite = !favorite },
                                onDelete = { deletions.incrementAndGet() },
                            )
                        }
                    }
                }
            }
            val failure = hasText(label(R.string.media_local_file_unavailable))
            val close = hasContentDescription(label(R.string.common_close)) and isEnabled()
            await(failure)
            compose.onNode(failure).assertIsDisplayed()
            capture("dark-missing", failure, close)

            val retry = hasText(label(R.string.common_retry)) and isEnabled()
            file.writeText("Video decoder failure fixture")
            compose.onNode(retry).performClick()
            val playbackFailure = hasText(label(R.string.media_studio_video_prepare_failed))
            await(playbackFailure)
            capture("dark-decode-failed", playbackFailure)

            file.writeBytes(bytes)
            compose.onNode(retry).performClick()
            val share = hasContentDescription(label(R.string.common_share)) and isEnabled()
            await(share)
            compose.onNode(failure).assertDoesNotExist()
            compose.onNode(playbackFailure).assertDoesNotExist()
            compose.onNode(close).assertIsDisplayed()
            compose.onNode(hasContentDescription(label(R.string.media_studio_save_to_gallery)) and isEnabled()).assertIsDisplayed()
            compose.onNode(hasContentDescription(label(R.string.action_more)) and isEnabled()).assertIsDisplayed()
            capture("dark-recovered", share, close)
            compose.onNode(share).performClick()
            compose.waitUntil(10_000) { launched.get() != null }
            val chooser = requireNotNull(launched.get())
            val send = requireNotNull(IntentCompat.getParcelableExtra(chooser, Intent.EXTRA_INTENT, Intent::class.java))
            val uri = requireNotNull(IntentCompat.getParcelableExtra(send, Intent.EXTRA_STREAM, Uri::class.java))
            assertArrayEquals(bytes, read(context, uri))

            click(R.string.action_more)
            compose.onNode(hasText(label(R.string.chat_favorite_add)) and isEnabled()).performClick()
            click(R.string.action_more)
            compose.onNode(hasText(label(R.string.chat_favorite_remove)) and isEnabled()).assertIsDisplayed()
            compose.onNode(hasText(label(R.string.media_studio_delete_asset_cd)) and isEnabled()).performClick()
            assertEquals(1, deletions.get())
        }
    }

    @Test
    fun inMemoryReviewKeepsExportAndFileActionsUnavailable() {
        withVideoFile { _, _, bytes ->
            compose.setContent {
                MuseTheme(darkTheme = false) { MuseVideoPlayerDialog("", onDismiss = {}, reviewBytes = bytes) }
            }
            val close = hasContentDescription(label(R.string.common_close)) and isEnabled()
            await(close)
            compose.onNode(hasContentDescription(label(R.string.common_share))).assertDoesNotExist()
            compose.onNode(hasContentDescription(label(R.string.media_studio_save_to_gallery))).assertDoesNotExist()
            compose.onNode(hasContentDescription(label(R.string.action_more))).assertDoesNotExist()
            capture("light-review", close)
        }
    }

    private fun showVideo(source: String, launched: AtomicReference<Intent>) {
        compose.setContent {
            MuseTheme { RecordVideoIntents(launched) { MuseVideoPlayerDialog(source, onDismiss = {}) } }
        }
    }

    @Composable
    private fun RecordVideoIntents(launched: AtomicReference<Intent>, content: @Composable () -> Unit) {
        val base = LocalContext.current
        val receiver = remember(base) {
            object : ContextWrapper(base) {
                override fun startActivity(intent: Intent) {
                    launched.set(intent)
                }
            }
        }
        CompositionLocalProvider(LocalContext provides receiver, content = content)
    }

    private fun click(resource: Int) {
        val button = hasContentDescription(label(resource)) and isEnabled()
        await(button)
        compose.onNode(button).performClick()
    }

    private fun label(id: Int): String = compose.activity.getString(id)

    private fun await(matcher: SemanticsMatcher) {
        compose.waitUntil(15_000) { compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun hasReadablePixels(bitmap: Bitmap, bounds: Rect): Boolean {
        val left = floor(bounds.left).toInt().coerceIn(0, bitmap.width)
        val top = floor(bounds.top).toInt().coerceIn(0, bitmap.height)
        val width = ceil(bounds.right).toInt().coerceIn(0, bitmap.width) - left
        val height = ceil(bounds.bottom).toInt().coerceIn(0, bitmap.height) - top
        if (width <= 0 || height <= 0) return false
        val background = Color(bitmap.getPixel(left, top)).luminance() + 0.05f
        val colors = IntArray(width * height)
        bitmap.getPixels(colors, 0, width, left, top, width, height)
        return colors.any {
            val light = Color(it).luminance() + 0.05f
            maxOf(light, background) / minOf(light, background) >= 4.5f
        }
    }

    private fun capture(name: String, vararg matchers: SemanticsMatcher) {
        val nodes = matchers.map { compose.onNode(it).fetchSemanticsNode() }
        val regions = compose.runOnIdle {
            nodes.map { node ->
                val coordinates = node.layoutInfo.coordinates
                val windowOffset = coordinates.localToScreen(Offset.Zero) - coordinates.localToWindow(Offset.Zero)
                node.boundsInWindow.translate(windowOffset)
            }
        }
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        // Capture the composed windows together so Android's separate video surface does not stall PixelCopy.
        compose.waitUntil(15_000) {
            val screenshot = automation.takeScreenshot() ?: return@waitUntil false
            try {
                val readable = regions.all { hasReadablePixels(screenshot, it) }
                if (readable) {
                    File(compose.activity.cacheDir, "muse-video-$name.png").outputStream().use {
                        assertTrue(screenshot.compress(Bitmap.CompressFormat.PNG, 100, it))
                    }
                }
                readable
            } finally {
                screenshot.recycle()
            }
        }
    }

    private fun withVideoFile(action: (Context, File, ByteArray) -> Unit) {
        val context = compose.activity
        val fixture = InstrumentationRegistry.getInstrumentation().context.assets.open("media/video-preview.mp4")
        val bytes = fixture.use { it.readBytes() }
        val file = File(context.cacheDir, "video # ${UUID.randomUUID()}.mp4")
        try {
            file.writeBytes(bytes)
            action(context, file, bytes)
        } finally {
            file.delete()
        }
    }

    private fun galleryEntries(context: Context, collection: Uri, size: Int): Set<Uri> =
        context.contentResolver.query(
            collection,
            arrayOf(MediaStore.MediaColumns._ID),
            "${MediaStore.MediaColumns.RELATIVE_PATH} = ? AND ${MediaStore.MediaColumns.SIZE} = ? AND " +
                "${MediaStore.MediaColumns.IS_PENDING} = 0",
            arrayOf("Movies/Muse/", size.toString()),
            null,
        )?.use { cursor ->
            buildSet {
                while (cursor.moveToNext()) add(ContentUris.withAppendedId(collection, cursor.getLong(0)))
            }
        }.orEmpty()

    private fun read(context: Context, uri: Uri): ByteArray =
        requireNotNull(context.contentResolver.openInputStream(uri)).use { it.readBytes() }
}
