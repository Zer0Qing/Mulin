package io.zer0.muse.ui.settings

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.core.graphics.ColorUtils
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.R
import io.zer0.muse.data.ChatBackgroundSelection
import io.zer0.muse.data.ChatBackgroundTarget
import io.zer0.muse.data.ChatPreferences
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.ui.theme.ChatBodyTypography
import io.zer0.muse.ui.theme.MuseTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext

@RunWith(AndroidJUnit4::class)
class ChatAppearanceDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val settings get() = GlobalContext.get().get<SettingsRepository>()

    @Test
    fun previewFollowsAnUnfinishedDragAndTapCommitsBeforeLeaving() {
        val previous = readPreferences()
        var show by mutableStateOf(true)
        try {
            runBlocking {
                settings.updateChatPreferences { it.copy(messageFontScale = 1f, messageLetterSpacingEm = 0f, showUserAvatar = true) }
            }
            compose.setContent {
                MuseTheme {
                    val prefs by settings.chatPreferencesFlow.collectAsStateWithLifecycle(initialValue = ChatPreferences())
                    if (show) ChatTypographySection(prefs, rememberCoroutineScope(), settings::updateChatPreferences)
                }
            }
            val font = compose.onNodeWithContentDescription(label(R.string.settings_chat_message_font_size))
            val initialSize = previewTypography().fontSize.value
            font.performTouchInput {
                down(center)
                moveTo(Offset(width * 0.95f, center.y))
            }
            assertTrue(previewTypography().fontSize.value > initialSize)
            assertEquals(1f, readPreferences().messageFontScale)
            font.performTouchInput { up() }
            compose.waitUntil(10_000) { readPreferences().messageFontScale > 1f }

            val spacing = compose.onNodeWithContentDescription(label(R.string.settings_chat_letter_spacing))
            spacing.performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(0.10f)) }
            compose.waitUntil(10_000) { readPreferences().messageLetterSpacingEm == ChatBodyTypography.spacingRange.endInclusive }
            assertEquals(0.06f, previewTypography().letterSpacing.value, 0f)
            compose.onNodeWithText(label(R.string.settings_chat_reset_typography)).performClick()
            compose.waitUntil(10_000) {
                val prefs = readPreferences()
                prefs.messageFontScale == 1f && prefs.messageLetterSpacingEm == 0f
            }
            assertTrue(readPreferences().showUserAvatar)

            font.performTouchInput { click(Offset(width * 0.97f, center.y)) }
            compose.runOnUiThread { show = false }
            compose.waitUntil(10_000) { readPreferences().messageFontScale == 1.30f }
        } finally {
            runBlocking {
                settings.updateChatPreferences {
                    it.copy(
                        messageFontScale = previous.messageFontScale,
                        messageLetterSpacingEm = previous.messageLetterSpacingEm,
                        showUserAvatar = previous.showUserAvatar,
                    )
                }
            }
        }
    }

    @Test
    fun bubbleColorPickerSavesAndRestoresEachRoleIndependently() {
        val previous = readPreferences()
        try {
            runBlocking {
                settings.updateChatPreferences {
                    it.copy(userBubbleColorArgb = null, assistantBubbleColorArgb = null, assistantBubbleless = true)
                }
            }
            compose.setContent {
                MuseTheme {
                    val savedPrefs by settings.chatPreferencesFlow.collectAsStateWithLifecycle(initialValue = null)
                    Column(Modifier.verticalScroll(rememberScrollState())) { BubbleStyleSection(settings, savedPrefs) }
                }
            }
            val own = R.string.settings_bubble_color_own
            val assistant = R.string.settings_bubble_color_assistant
            fun selectColor(role: Int, hue: Float): Int {
                compose.onNodeWithText(label(role)).performScrollTo().performClick()
                compose.onNode(hasSetTextAction()).performScrollTo().performTextReplacement("hsl(${hue.toInt()} 60% 40%)")
                compose.onNodeWithText(label(R.string.common_save)).performClick()
                return ColorUtils.HSLToColor(floatArrayOf(hue, 0.6f, 0.4f))
            }
            val userColor = selectColor(own, 220f)
            compose.waitUntil(10_000) { readPreferences().userBubbleColorArgb == userColor }
            val assistantColor = selectColor(assistant, 28f)
            compose.waitUntil(10_000) { readPreferences().assistantBubbleColorArgb == assistantColor }
            compose.onNodeWithText(label(own)).performScrollTo().performClick()
            compose.onNodeWithText(label(R.string.settings_bubble_color_reset)).performClick()
            compose.onNodeWithText(label(R.string.common_save)).performClick()
            compose.waitUntil(10_000) { readPreferences().userBubbleColorArgb == null }
            assertEquals(assistantColor, readPreferences().assistantBubbleColorArgb)
            assertTrue(readPreferences().assistantBubbleless)
        } finally {
            runBlocking {
                settings.updateChatPreferences {
                    it.copy(
                        userBubbleColorArgb = previous.userBubbleColorArgb,
                        assistantBubbleColorArgb = previous.assistantBubbleColorArgb,
                        assistantBubbleless = previous.assistantBubbleless,
                    )
                }
            }
        }
    }

    @Test
    fun namedGradientChoicesExposeSelectionAndCanBeClearedWhileAWallpaperIsSet() {
        val previousGradient = runBlocking { settings.chatGradientFlow.first() }
        val previousWallpaper = runBlocking { settings.chatBackgroundFlow.first() }
        val wallpaper = "file:///chat_appearance_test.jpg"
        try {
            runBlocking {
                settings.saveChatGradient(null)
                settings.updateChatBackground(
                    ChatBackgroundSelection(ChatBackgroundTarget.Default, previousWallpaper, ProcessWriteGate.generation),
                    wallpaper,
                )
            }
            compose.setContent {
                MuseTheme { ChatBackgroundSection(settings, rememberCoroutineScope()) }
            }
            val morning = compose.onNodeWithText(label(R.string.settings_chat_gradient_morning))
            val none = compose.onNodeWithText(label(R.string.settings_chat_gradient_none))
            val wallpaperNotice = label(R.string.settings_chat_gradient_wallpaper_active)
            compose.waitUntil(10_000) { compose.onAllNodes(hasText(wallpaperNotice)).fetchSemanticsNodes().isNotEmpty() }
            awaitSelected(R.string.settings_chat_gradient_none)
            morning.performClick()
            compose.waitUntil(10_000) { runBlocking { settings.chatGradientFlow.first() } != null }
            awaitSelected(R.string.settings_chat_gradient_morning)
            none.assertIsNotSelected()
            none.performClick()
            compose.waitUntil(10_000) { runBlocking { settings.chatGradientFlow.first() } == null }
            awaitSelected(R.string.settings_chat_gradient_none)
            assertEquals(wallpaper, runBlocking { settings.chatBackgroundFlow.first() })
        } finally {
            runBlocking {
                settings.saveChatGradient(previousGradient)
                val current = settings.chatBackgroundFlow.first()
                settings.updateChatBackground(
                    ChatBackgroundSelection(ChatBackgroundTarget.Default, current, ProcessWriteGate.generation),
                    previousWallpaper,
                )
            }
        }
    }

    private fun awaitSelected(resource: Int) {
        val selected = hasText(label(resource)) and SemanticsMatcher.expectValue(SemanticsProperties.Selected, true)
        compose.waitUntil(10_000) { compose.onAllNodes(selected).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(label(resource)).assertIsSelected()
    }

    private fun previewTypography(): TextStyle {
        val layout = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(label(R.string.settings_preview_user_bubble)).performSemanticsAction(
            SemanticsActions.GetTextLayoutResult,
        ) { assertTrue(it(layout)) }
        return layout.single().layoutInput.style
    }

    private fun readPreferences() = runBlocking { settings.chatPreferencesFlow.first() }

    private fun label(resource: Int) = context.getString(resource)
}
