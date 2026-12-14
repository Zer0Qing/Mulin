package io.zer0.muse.ui.theme

import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.os.FileObserver
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.IntSize
import io.zer0.muse.data.ChatGradient
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ChatWallpaperTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun solidWallpapersUseTheirOwnLightnessAndCompositeTransparency() {
        assertEquals(false, sampleChatWallpaper(bitmap(Color.White), IntSize(32, 32), Color.Black))
        assertEquals(true, sampleChatWallpaper(bitmap(Color.Black), IntSize(32, 32), Color.White))
        assertEquals(false, sampleChatWallpaper(bitmap(Color(0xFF999999)), IntSize(32, 32), Color.Black))
        assertEquals(true, sampleChatWallpaper(bitmap(Color.Transparent), IntSize(32, 32), Color.Black))
    }

    @Test
    fun sampleUsesTheVisibleCropAndRejectsMixedContrast() {
        val wallpaper = bitmap(Color.Black, width = 120, height = 40)
        Canvas(wallpaper).drawRect(40f, 0f, 80f, 40f, Paint().apply { color = Color.White.toArgb() })

        assertEquals(false, sampleChatWallpaper(wallpaper, IntSize(40, 40), Color.Black))
        assertNull(sampleChatWallpaper(wallpaper, IntSize(120, 40), Color.Black))
    }

    @Test
    fun missingUnsupportedOrRecycledBitmapsHaveUnknownLightness() {
        val wallpaper = ChatWallpaper("synthetic", null)
        wallpaper.onImageResult(drawable(Color.White))
        wallpaper.onImageResult(ColorDrawable(Color.Black.toArgb()))
        assertNull(wallpaper.bitmap)
        wallpaper.onImageResult(drawable(Color.Black))
        wallpaper.onImageResult(null)
        assertNull(wallpaper.bitmap)

        val recycled = bitmap(Color.Black).apply { recycle() }
        assertNull(sampleChatWallpaper(recycled, IntSize(32, 32), Color.Black))
        assertNull(sampleChatWallpaper(bitmap(Color.Black), IntSize.Zero, Color.Black))
    }

    @Test
    fun gradientsAndSolidCanvasSelectReadableTextOrReportMixedContrast() {
        assertEquals(false, chatGradientIsDark(null, Color.White))
        assertEquals(true, chatGradientIsDark(null, Color.Black))
        assertEquals(false, chatGradientIsDark(ChatGradient(0xFFE0E0E0, 0xFFFFFFFF), Color.Black))
        assertEquals(true, chatGradientIsDark(ChatGradient(0xFF000000, 0xFF303030), Color.White))
        assertNull(chatGradientIsDark(ChatGradient(0xFF000000, 0xFFFFFFFF), Color.White))
    }

    @Test
    fun samePathWritesAndAtomicReplacementsInvalidateOnlyTheSelectedFile() {
        val name = "synthetic.jpg"
        assertTrue(changesWallpaperFile(FileObserver.CLOSE_WRITE, name, name))
        assertTrue(changesWallpaperFile(FileObserver.MOVED_TO, name, name))
        assertTrue(changesWallpaperFile(FileObserver.DELETE, name, name))
        assertFalse(changesWallpaperFile(FileObserver.CLOSE_WRITE, "other.jpg", name))
        assertFalse(changesWallpaperFile(FileObserver.OPEN, name, name))
    }

    @Test
    fun revisionAndConversationChangesIgnoreCallbacksFromDiscardedLoads() {
        val revision = mutableLongStateOf(0)
        val path = mutableStateOf("synthetic-a")
        val conversation = mutableStateOf("conversation-a")
        val switching = mutableStateOf(false)
        val selectedLoad = AtomicReference<ChatWallpaper>()
        val observed = AtomicReference<Boolean?>()
        val sampling = TestCoroutineScheduler()
        val dispatcher = StandardTestDispatcher(sampling)
        compose.setContent {
            MaterialTheme(colorScheme = lightColorScheme(background = Color.White)) {
                val wallpaper = rememberChatWallpaperLoad(path.value, null, revision.longValue)
                val darkness = rememberChatWallpaperIsDark(
                    wallpaper,
                    null,
                    conversation.value,
                    switching = switching.value,
                    samplingDispatcher = dispatcher,
                )
                CompositionLocalProvider(LocalChatWallpaperIsDark provides darkness) {
                    val current = LocalChatWallpaperIsDark.current
                    SideEffect {
                        selectedLoad.set(wallpaper)
                        observed.set(current)
                    }
                }
            }
        }
        val white = drawable(Color.White)
        val original = compose.runOnIdle { selectedLoad.get() }
        updateAfterIdle { original.display(drawable(Color.White)) }
        compose.runOnIdle { assertNull(observed.get()) }
        sampling.runCurrent()
        compose.runOnIdle { assertEquals(false, observed.get()) }

        updateAfterIdle { revision.longValue++ }
        val replacement = compose.runOnIdle {
            assertNotSame(original, selectedLoad.get())
            assertNull(observed.get())
            selectedLoad.get()
        }
        updateAfterIdle { original.display(white) }
        compose.runOnIdle { assertNull(observed.get()) }
        sampling.runCurrent()
        compose.runOnIdle { assertNull(observed.get()) }

        updateAfterIdle { replacement.display(drawable(Color.Black)) }
        compose.waitForIdle()
        sampling.runCurrent()
        compose.runOnIdle { assertEquals(true, observed.get()) }

        updateAfterIdle { conversation.value = "conversation-b" }
        compose.runOnIdle {
            assertSame(replacement, selectedLoad.get())
            assertNull(observed.get())
        }
        sampling.runCurrent()
        compose.runOnIdle { assertEquals(true, observed.get()) }

        updateAfterIdle { replacement.display(white) }
        compose.runOnIdle { assertNull(observed.get()) }
        updateAfterIdle { switching.value = true }
        compose.runOnIdle { assertNull(observed.get()) }
        updateAfterIdle {
            path.value = "synthetic-b"
            conversation.value = "conversation-c"
            switching.value = false
        }
        updateAfterIdle { replacement.display(drawable(Color.Black)) }
        compose.waitForIdle()
        sampling.runCurrent()
        compose.runOnIdle {
            assertNotSame(replacement, selectedLoad.get())
            assertNull(observed.get())
        }
    }

    private fun updateAfterIdle(update: () -> Unit) {
        compose.runOnIdle { Snapshot.withMutableSnapshot(update) }
    }

    private fun ChatWallpaper.display(drawable: BitmapDrawable) {
        viewport = IntSize(32, 32)
        onImageResult(drawable)
        assertSame(requireNotNull(drawable.bitmap), bitmap)
    }

    private fun drawable(color: Color): BitmapDrawable = BitmapDrawable(Resources.getSystem(), bitmap(color))

    private fun bitmap(color: Color, width: Int = 32, height: Int = 32): Bitmap =
        Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply { eraseColor(color.toArgb()) }
}
