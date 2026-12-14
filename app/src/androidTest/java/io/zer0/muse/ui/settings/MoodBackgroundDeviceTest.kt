package io.zer0.muse.ui.settings

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.muse.R
import io.zer0.muse.data.ChatGradient
import io.zer0.muse.data.ChatSettingsStore
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.ui.chat.captureFeedback81Screenshot
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.theme.MuseTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext

@RunWith(AndroidJUnit4::class)
class MoodBackgroundDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun savedSwitchControlsBothPreviewsAcrossThemeChangesAndReentry() {
        val settings = GlobalContext.get().get<SettingsRepository>()
        val previous = runBlocking { settings.getChatPreferences().translucentMoodBackground }
        val wallpaperArgb = 0xFF112244
        var showSettings by mutableStateOf(true)
        var dark by mutableStateOf(false)
        try {
            runBlocking { settings.updateChatPreferences { it.copy(translucentMoodBackground = false) } }
            compose.setContent {
                MuseTheme(darkTheme = dark, highContrast = dark) {
                    if (showSettings) {
                        val scope = rememberCoroutineScope()
                        Column(Modifier.safeDrawingPadding()) {
                            CardGroup {
                                moodBackgroundItem(settings, scope, null, ChatGradient(wallpaperArgb, wallpaperArgb))
                            }
                        }
                    }
                }
            }
            val title = compose.activity.getString(R.string.settings_chat_mood_background)
            val moodSample = compose.activity.getString(R.string.settings_chat_mood_background_sample)
            val reasoningSample = compose.activity.getString(R.string.settings_chat_reasoning_background_sample)
            val reasoningTitle = compose.activity.getString(R.string.ux91_traceui_thinking)
            val changeBackground = compose.onNodeWithText(title)
            val moodPreview = compose.onNodeWithText(moodSample, substring = true)
            val reasoningPreview = compose.onNodeWithText(reasoningTitle)
            fun waitForSwitch() = compose.waitUntil(10_000) {
                compose.onAllNodes(hasText(title) and isEnabled()).fetchSemanticsNodes().isNotEmpty()
            }
            fun previewFill(preview: SemanticsNodeInteraction) =
                preview.captureToImage().toPixelMap().let { it[it.width / 2, it.height / 6].toArgb() }
            fun assertMatchingPreviews(): Int {
                val fill = previewFill(moodPreview)
                assertEquals(fill, previewFill(reasoningPreview))
                return fill
            }

            waitForSwitch()
            changeBackground.assertIsOff()
            assertEquals(wallpaperArgb.toInt(), assertMatchingPreviews())
            changeBackground.performClick().assertIsOn()
            waitForSwitch()
            val lightFill = assertMatchingPreviews()
            assertNotEquals(wallpaperArgb.toInt(), lightFill)
            compose.runOnIdle { dark = true }
            val darkFill = assertMatchingPreviews()
            assertNotEquals(lightFill, darkFill)
            assertNotEquals(wallpaperArgb.toInt(), darkFill)

            changeBackground.performClick().assertIsOff()
            waitForSwitch()
            compose.runOnIdle { showSettings = false }
            compose.onNodeWithText(title).assertDoesNotExist()
            compose.runOnIdle { showSettings = true }
            waitForSwitch()
            changeBackground.assertIsOff()
            assertEquals(wallpaperArgb.toInt(), assertMatchingPreviews())
            val reloaded = ChatSettingsStore(compose.activity.applicationContext)
            assertEquals(false, runBlocking { reloaded.getChatPreferences().translucentMoodBackground })

            moodPreview.performClick()
            compose.onNodeWithText(moodSample).assertIsDisplayed()
            reasoningPreview.performClick()
            compose.onNodeWithText(reasoningSample).assertIsDisplayed()
            captureFeedback81Screenshot(compose.activity, "shared-background")
            compose.onAllNodesWithText(reasoningTitle, useUnmergedTree = true).assertCountEquals(1)
            changeBackground.performClick().assertIsOn()
            waitForSwitch()
            assertNotEquals(wallpaperArgb.toInt(), assertMatchingPreviews())
            captureFeedback81Screenshot(compose.activity, "shared-background-on")
        } finally {
            runBlocking { settings.updateChatPreferences { it.copy(translucentMoodBackground = previous) } }
        }
    }
}
