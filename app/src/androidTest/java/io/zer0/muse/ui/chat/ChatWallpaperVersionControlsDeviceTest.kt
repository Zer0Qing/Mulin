package io.zer0.muse.ui.chat

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.IntSize
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.muse.R
import io.zer0.muse.ui.theme.ChatWallpaperLuminance
import io.zer0.muse.ui.theme.Ink
import io.zer0.muse.ui.theme.LocalChatWallpaperLuminance
import io.zer0.muse.ui.theme.sampleChatWallpaperLuminance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ChatWallpaperVersionControlsDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun versionsAndRecoveryStayReachableAcrossWallpaperChanges() {
        var wallpaper by mutableStateOf<ChatWallpaperLuminance?>(null)
        var version by mutableIntStateOf(0)
        var recoveryClicks = 0
        var actionColor = Color.Unspecified
        val navy = Color(0xFF101C3D).luminance()
        val resources = compose.activity.resources
        val recovery = resources.getString(R.string.chat_reply_missing_retry)
        compose.setContent {
            MaterialTheme(colorScheme = lightColorScheme(onSurfaceVariant = Ink)) {
                CompositionLocalProvider(LocalChatWallpaperLuminance provides wallpaper) {
                    val color = chatWallpaperActionColor()
                    SideEffect { actionColor = color }
                    Column {
                        BranchSelector(version, 5, onPrevious = { version-- }, onNext = { version++ })
                        ChatWallpaperTextAction(recovery) { recoveryClicks++ }
                    }
                }
            }
        }
        compose.runOnIdle {
            assertEquals(Ink, actionColor)
            wallpaper = ChatWallpaperLuminance(navy, navy)
        }
        val previous = compose.onNodeWithContentDescription(resources.getString(R.string.branch_previous))
        val next = compose.onNodeWithContentDescription(resources.getString(R.string.branch_next))
        previous.assertIsNotEnabled()
        next.assertIsEnabled()
        compose.runOnIdle { assertTrue((actionColor.luminance() + 0.05f) / (navy + 0.05f) >= 4.5f) }
        for (position in 1..5) {
            val versionDescription = resources.getString(R.string.ux89_wall_version_position, position, 5)
            compose.onNodeWithContentDescription(versionDescription).assertIsDisplayed()
            compose.onNodeWithText("$position/5").assertIsDisplayed()
            if (position < 5) next.performClick()
        }
        next.assertIsNotEnabled()
        compose.runOnIdle { wallpaper = ChatWallpaperLuminance.Unknown }
        compose.onNodeWithText(recovery).assertIsDisplayed().performClick()
        previous.performClick()
        compose.onNodeWithText("4/5").assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(1, recoveryClicks)
            wallpaper = null
        }
        compose.runOnIdle { assertEquals(Ink, actionColor) }
    }

    @Test
    fun cropIgnoresInvisibleEdgesButRetainsOnePixelPatternInTheVisibleImage() {
        val bitmap = Bitmap.createBitmap(96, 32, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(Color.Black.toArgb())
            for (y in 0 until bitmap.height) {
                for (x in 32 until 64) bitmap.setPixel(x, y, Color.White.toArgb())
            }
            val square = IntSize(32, 32)
            assertEquals(false, sampleChatWallpaperLuminance(bitmap, square, Color.Black)?.darkness())
            assertNull(requireNotNull(sampleChatWallpaperLuminance(bitmap, IntSize(96, 32), Color.Black)).darkness())
            bitmap.setPixel(50, 16, Color.Black.toArgb())
            assertNull(requireNotNull(sampleChatWallpaperLuminance(bitmap, square, Color.Black)).darkness())
        } finally {
            bitmap.recycle()
        }
    }
}
