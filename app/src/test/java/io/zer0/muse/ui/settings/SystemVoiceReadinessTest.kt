package io.zer0.muse.ui.settings

import android.app.Application
import android.speech.tts.Voice
import androidx.activity.ComponentActivity
import androidx.compose.material3.Text
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import io.mockk.every
import io.mockk.mockk
import io.zer0.muse.ui.speech.TtsManager
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class SystemVoiceReadinessTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun systemVoicesRefreshWhilePageRemainsVisible() {
        val manager = mockk<TtsManager>()
        val ready = MutableStateFlow(false)
        val voice = mockk<Voice>()
        every { voice.name } returns "Fixture"
        every { manager.isReady } returns ready
        every { manager.getAvailableVoices() } returns listOf(voice)
        compose.setContent { Text(rememberSystemVoices(manager).firstOrNull()?.name ?: "loading") }
        compose.onNodeWithText("loading").assertIsDisplayed()
        compose.runOnIdle { ready.value = true }
        compose.onNodeWithText("Fixture").assertIsDisplayed()
    }
}
