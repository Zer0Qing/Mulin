package io.zer0.muse.ui.chat

import android.app.Application
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import coil.ImageLoader
import coil.compose.LocalImageLoader
import coil.decode.DataSource
import coil.intercept.Interceptor
import coil.request.SuccessResult
import io.zer0.muse.R
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository.Companion.BUILT_IN_ASSISTANT_ID
import io.zer0.muse.ui.common.media.AssistantAvatar
import io.zer0.muse.ui.theme.DarkInk
import io.zer0.muse.ui.theme.DarkSurface
import io.zer0.muse.ui.theme.DarkSurfaceSoft
import io.zer0.muse.ui.theme.Ink
import io.zer0.muse.ui.theme.LightSurface
import io.zer0.muse.ui.theme.LightSurfaceSoft
import io.zer0.muse.ui.theme.MuseTheme
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class, qualifiers = "en-rUS-w411dp-h891dp-notnight-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class Chat152ThemeComposeTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun appThemeSwitchRecolorsBuiltInPortraitAndComposerButKeepsPhotos() {
        val activity = compose.activity
        val systemNight = activity.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        val dark = mutableStateOf(false)
        val streaming = mutableStateOf(false)
        var stopClicks = 0
        val red = 0xFFE45A34.toInt()
        val cyan = 0xFF24A4BE.toInt()
        val assistantPhoto = "content://chat152.synthetic/assistant"
        val userPhoto = "content://chat152.synthetic/user"
        val tile = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        tile.setPixels(IntArray(64 * 64) { if (it % 64 < 32) red else cyan }, 0, 64, 0, 0, 64, 64)
        val builtIn = AssistantEntity(id = BUILT_IN_ASSISTANT_ID, name = "Synthetic assistant")
        val custom = AssistantEntity(id = "synthetic-custom", name = "Synthetic custom photo", avatarImageUrl = assistantPhoto)

        val fixtureLoader = ImageLoader.Builder(activity).components {
            add(Interceptor { chain ->
                check(chain.request.data.toString() in setOf(assistantPhoto, userPhoto))
                SuccessResult(
                    drawable = BitmapDrawable(activity.resources, tile),
                    request = chain.request,
                    dataSource = DataSource.MEMORY,
                )
            })
        }.build()

        compose.setContent {
            CompositionLocalProvider(LocalImageLoader provides fixtureLoader) {
                MuseTheme(darkTheme = dark.value) {
                    Surface(Modifier.fillMaxSize()) {
                        Column {
                            Row {
                                AssistantAvatar(builtIn, Modifier.testTag("empty-portrait"), 64.dp)
                                AssistantAvatar(builtIn, Modifier.testTag("history-portrait"), 64.dp)
                                AssistantAvatar(custom, Modifier.testTag("custom-photo"), 64.dp)
                                Box(Modifier.testTag("user-photo")) { ChatUserAvatar(userPhoto, "U") }
                            }
                            Box(Modifier.testTag("composer")) {
                                InputBar(
                                    state = MuseInputState(autoFocus = false, isStreaming = streaming.value),
                                    callbacks = InputBarCallbacks(onStop = { stopClicks++ }),
                                    useTonalContainer = true,
                                )
                            }
                        }
                    }
                }
            }
        }

        val photosWithWrongPixels = mutableListOf<String>()
        for ((index, appDark) in listOf(false, true, false).withIndex()) {
            compose.runOnIdle { dark.value = appDark }
            assertEquals(systemNight, activity.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK)
            val avatarBase = (if (appDark) DarkSurface else LightSurface).toArgb()
            val avatarInk = (if (appDark) DarkInk else Ink).toArgb()
            for (tag in listOf("empty-portrait", "history-portrait")) {
                val portrait = capture(tag)
                assertTrue("$tag at phase $index has no base color", portrait.contains(avatarBase))
                assertTrue("$tag at phase $index has no silhouette color", portrait.contains(avatarInk))
            }
            for (tag in listOf("custom-photo", "user-photo")) {
                try {
                    compose.waitUntil(timeoutMillis = 1_000) {
                        val photo = capture(tag)
                        photo.contains(red) && photo.contains(cyan)
                    }
                } catch (timeout: androidx.compose.ui.test.ComposeTimeoutException) {
                    saveBitmap("photo-mismatch-$index-$tag", capture(tag))
                    photosWithWrongPixels += "$tag at phase $index"
                }
            }
            val composerColor = (if (appDark) DarkSurfaceSoft else LightSurfaceSoft).toArgb()
            assertTrue("No tonal composer fill at phase $index", capture("composer").contains(composerColor))
            saveFrame("0${index + 1}-app-${if (appDark) "dark" else "light"}")
        }

        compose.runOnIdle { streaming.value = true }
        val stop = compose.onNodeWithContentDescription(activity.getString(R.string.chat_stop_generation_cd))
        stop.assertIsDisplayed().performTouchInput { click(center) }
        compose.runOnIdle { assertEquals(1, stopClicks) }
        saveFrame("04-stop")
        assertEquals(emptyList<String>(), photosWithWrongPixels)
    }

    private fun capture(tag: String): Bitmap = compose.drawChat152Frame(tag)

    private fun Bitmap.contains(argb: Int): Boolean {
        val pixels = IntArray(width * height)
        getPixels(pixels, 0, width, 0, 0, width, height)
        return argb in pixels
    }

    private fun saveFrame(name: String) = saveBitmap(name, compose.drawChat152Frame())

    private fun saveBitmap(name: String, bitmap: Bitmap) {
        val output = System.getenv("MULIN_CHAT152_EVIDENCE") ?: return
        val dir = File(output, javaClass.simpleName)
        check(dir.exists() || dir.mkdirs())
        File(dir, "$name.png").outputStream().use {
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
    }
}
