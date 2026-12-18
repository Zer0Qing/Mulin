package io.zer0.muse.ui.settings

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import io.zer0.ai.core.Model
import io.zer0.ai.core.ProviderConfig
import io.zer0.muse.R
import io.zer0.muse.data.ResolvedSpeechEndpoint
import io.zer0.muse.data.SpeechEndpointSource
import io.zer0.muse.data.SpeechModelPurpose
import io.zer0.muse.data.SpeechProviderResolver
import io.zer0.muse.ui.speech.VoiceInfo
import io.zer0.muse.ui.theme.MuseTheme
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "en-w390dp-h840dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SpeechSettingsModelComposeTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun voiceRetryKeepsManualInputAndTheLastSuccessfulList() {
        var voice by mutableStateOf("user-typed-voice")
        var picked: String? = null
        var calls = 0
        val first = CompletableDeferred<List<VoiceInfo>>()
        val fixture = VoiceInfo(id = "fixture-voice", name = "Fixture voice")
        compose.setContent {
            MuseTheme {
                CloudTtsVoiceField(
                    engine = "elevenlabs",
                    connection = connection.copy(apiKey = "fixture"),
                    voice = voice,
                    onVoiceChange = { voice = it },
                    loadVoices = {
                        when (++calls) {
                            1 -> first.await()
                            3 -> listOf(fixture)
                            else -> emptyList()
                        }
                    },
                    onPickVoice = { picked = it },
                )
            }
        }

        val fetch = icon(R.string.settings_media_tts_voice_list_fetch)
        fetch.performClick()
        fetch.assertIsNotEnabled()
        status(R.string.settings_media_tts_voice_list_loading).assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(1, calls)
            first.completeExceptionally(IOException("fixture failure"))
        }
        status(R.string.settings_media_tts_voice_list_no_results).assertIsDisplayed()
        text(R.string.settings_provider_fill_api_key_first).assertDoesNotExist()
        val retry = icon(R.string.settings_media_tts_voice_list_retry)
        compose.onNode(hasSetTextAction()).performTextReplacement("edited-voice")
        retry.performClick()
        status(R.string.settings_media_tts_voice_list_no_results).assertIsDisplayed()
        retry.performClick()
        text(R.string.settings_media_tts_voice_list_no_results).assertDoesNotExist()

        fetch.performClick()
        status(R.string.settings_media_tts_voice_list_no_results).assertIsDisplayed()
        text(R.string.settings_media_tts_voice_pick).performClick()
        compose.onNode(hasText(fixture.name) and hasClickAction()).performClick()
        compose.runOnIdle {
            assertEquals(4, calls)
            assertEquals(fixture.id, picked)
            assertEquals("edited-voice", voice)
        }
    }

    @Test
    fun onlyAKnownMissingKeyDisplaysCredentialRecovery() {
        var engine by mutableStateOf("minimax")
        var resolved by mutableStateOf(connection)
        var calls = 0
        compose.setContent {
            MuseTheme {
                CloudTtsVoiceField(
                    engine = engine,
                    connection = resolved,
                    voice = "",
                    onVoiceChange = {},
                    loadVoices = {
                        ++calls
                        emptyList()
                    },
                    onPickVoice = {},
                )
            }
        }

        val fetch = icon(R.string.settings_media_tts_voice_list_fetch)
        fetch.performClick()
        status(R.string.settings_provider_fill_api_key_first).assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(0, calls)
            resolved = connection.copy(
                requiresReplacement = true,
                fallbackReason = SpeechProviderResolver.REASON_PROVIDER_DISABLED,
            )
        }
        fetch.performClick()
        status(R.string.settings_media_tts_voice_list_no_results).assertIsDisplayed()
        text(R.string.settings_provider_fill_api_key_first).assertDoesNotExist()

        compose.runOnIdle {
            resolved = connection.copy(
                requiresReplacement = true,
                fallbackReason = SpeechProviderResolver.REASON_CREDENTIALS_MISSING,
            )
        }
        fetch.performClick()
        status(R.string.settings_media_tts_voice_list_provider_key_missing).assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(1, calls)
            engine = "openai"
            resolved = connection
        }
        fetch.performClick()
        status(R.string.settings_media_tts_voice_list_no_results).assertIsDisplayed()
        compose.runOnIdle { assertEquals(2, calls) }
    }

    @Test
    fun playbackModelRowReadsCurrentValueAndKeepsProviderRecoveryAndManualEntry() {
        val model = Model(id = "voice-model", name = "Voice model", providerId = "fixture", outputModalities = setOf("audio"))
        var provider by mutableStateOf<ProviderConfig?>(
            ProviderConfig(id = "fixture", displayName = "Speech service", models = listOf(model)),
        )
        var value by mutableStateOf("")
        var providerOpens = 0
        val title = label(R.string.settings_media_tts_model)
        val unset = label(R.string.settings_speech_follow_unset)
        compose.setContent {
            MuseTheme {
                SpeechModelSection(
                    title = title,
                    currentModelId = value,
                    provider = provider,
                    purpose = SpeechModelPurpose.PLAYBACK,
                    emptyLabel = unset,
                    onPick = { value = it },
                    onOpenProviders = { ++providerOpens },
                )
            }
        }

        val row = compose.onNode(hasText(title) and isRole(Role.Button) and hasClickAction())
        row.assert(hasText(unset)).performClick()
        fun modelChoice() = compose.onNode(hasText(model.name) and isRole(Role.RadioButton))
        modelChoice().performClick()
        row.assert(hasText(model.name)).performClick()
        modelChoice().assertIsSelected()
        icon(R.string.common_close).performClick()
        text(R.string.settings_speech_model_hint).assertDoesNotExist()

        compose.runOnIdle { provider = provider?.copy(models = emptyList()) }
        row.assert(hasText(label(R.string.settings_speech_model_custom_prefix, model.id))).performClick()
        compose.onNode(hasText(label(R.string.settings_speech_model_open_providers)) and isRole(Role.Button)).performClick()
        compose.runOnIdle { assertEquals(1, providerOpens) }

        row.performClick()
        text(R.string.settings_speech_model_custom_entry).performClick()
        compose.onNode(hasSetTextAction()).performTextReplacement("  manual-model  ")
        text(R.string.common_save).performClick()
        row.assert(hasText(label(R.string.settings_speech_model_custom_prefix, "manual-model")))
        compose.runOnIdle { assertEquals("manual-model", value) }
    }

    @Test
    fun dictationContinuesToFilterAndWriteRecognitionModels() {
        val recognition = Model(id = "asr", name = "Dictation model", providerId = "fixture", inputModalities = setOf("audio"))
        val playback = Model(id = "tts", name = "Playback model", providerId = "fixture", outputModalities = setOf("audio"))
        var value by mutableStateOf("")
        val title = label(R.string.settings_asr_model)
        compose.setContent {
            MuseTheme {
                SpeechModelSection(
                    title = title,
                    currentModelId = value,
                    provider = ProviderConfig(id = "fixture", displayName = "Speech service", models = listOf(recognition, playback)),
                    purpose = SpeechModelPurpose.RECOGNITION,
                    emptyLabel = "Default dictation model",
                    onPick = { value = it },
                )
            }
        }

        val row = compose.onNode(hasText(title) and isRole(Role.Button))
        row.assert(hasText("Default dictation model")).performClick()
        compose.onNodeWithText(playback.name).assertDoesNotExist()
        compose.onNode(hasText(recognition.name) and isRole(Role.RadioButton)).performClick()
        row.assert(hasText(recognition.name))
        compose.runOnIdle { assertEquals(recognition.id, value) }
    }

    private val connection = ResolvedSpeechEndpoint("", "", "", SpeechEndpointSource.MANUAL)

    private fun label(id: Int, vararg args: String) = compose.activity.getString(id, *args)

    private fun text(id: Int) = compose.onNodeWithText(label(id))

    private fun icon(id: Int) = compose.onNodeWithContentDescription(label(id)).assert(isRole(Role.Button))

    private fun status(id: Int) = text(id).assert(
        SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite),
    )

    private fun isRole(role: Role) = SemanticsMatcher.expectValue(SemanticsProperties.Role, role)
}
