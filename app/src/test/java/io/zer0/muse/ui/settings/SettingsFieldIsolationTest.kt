package io.zer0.muse.ui.settings

import android.app.Application
import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.core.app.ApplicationProvider
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import io.zer0.muse.R
import io.zer0.muse.data.ChatPreferences
import io.zer0.muse.data.MediaConfig
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.ui.common.surface.CardGroup
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "en-w320dp-h680dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SettingsFieldIsolationTest {
    @get:Rule val compose = createComposeRule()
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun controlsNavigateWithoutWritingThenEditOnlyTheirOwnSpeechField() {
        var active by mutableStateOf(SettingsSearchFocus.Pitch)
        val initial = MediaConfig(ttsSpeechRate = 0.8f, ttsPitch = 1.3f)
        var saved by mutableStateOf(initial)
        val settings = mockk<SettingsRepository> {
            every { saveSpeechControls(rate = any()) } answers {
                saved = saved.withSpeechControls(firstArg(), null)
            }
            every { saveSpeechControls(pitch = any()) } answers {
                saved = saved.withSpeechControls(null, secondArg())
            }
        }
        compose.setContent {
            CompositionLocalProvider(LocalSettingsSearchFocus provides active) {
                MaterialTheme {
                    CardGroup { speechControlRows(saved, settings) }
                }
            }
        }
        compose.onNodeWithTag("settings-search-target-Pitch").assertIsDisplayed()
        verify(exactly = 0) {
            settings.saveSpeechControls(rate = any())
            settings.saveSpeechControls(pitch = any())
        }
        compose.onNodeWithContentDescription(context.getString(R.string.settings_media_pitch))
            .performSemanticsAction(SemanticsActions.SetProgress) { it(1.6f) }
        compose.runOnIdle {
            assertEquals(initial.ttsSpeechRate, saved.ttsSpeechRate, 0f)
            assertEquals(1.6f, saved.ttsPitch, 0.001f)
            active = SettingsSearchFocus.SpeechRate
        }
        compose.onNodeWithTag("settings-search-target-SpeechRate").assertIsDisplayed()
        compose.onNodeWithContentDescription(context.getString(R.string.settings_media_speech_rate))
            .performSemanticsAction(SemanticsActions.SetProgress) { it(1.1f) }
        compose.runOnIdle {
            assertEquals(1.1f, saved.ttsSpeechRate, 0.001f)
            assertEquals(1.6f, saved.ttsPitch, 0.001f)
        }
        verify(exactly = 1) { settings.saveSpeechControls(null, any()) }
        verify(exactly = 1) { settings.saveSpeechControls(any(), null) }
    }

    @Test
    fun messageSizeDoesNotChangeSpacingOrInterfaceFont() {
        val initial = ChatPreferences(messageFontScale = 0.9f, messageLetterSpacingEm = 0.02f)
        var saved by mutableStateOf(initial)
        var writes = 0
        compose.setContent {
            val scope = rememberCoroutineScope()
            CompositionLocalProvider(LocalSettingsSearchFocus provides SettingsSearchFocus.MessageFontSize) {
                MaterialTheme {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        ChatTypographySection(saved, scope) { update ->
                            saved = update(saved)
                            writes++
                        }
                    }
                }
            }
        }
        compose.onNodeWithTag("settings-search-target-MessageFontSize").assertIsDisplayed()
        assertEquals(0, writes)
        compose.onNodeWithContentDescription(context.getString(R.string.settings_chat_message_font_size))
            .performSemanticsAction(SemanticsActions.SetProgress) { it(1.2f) }
        compose.runOnIdle {
            assertEquals(initial.copy(messageFontScale = 1.2f), saved)
            assertEquals(1, writes)
        }
    }
}
