package io.zer0.muse.ui.settings

import io.zer0.muse.asr.AsrConfig
import io.zer0.muse.asr.AsrProviderType
import io.zer0.muse.data.MediaConfig
import io.zer0.muse.data.SpeechProviderResolver
import io.zer0.muse.ui.speech.TtsEngineSwitch
import io.zer0.muse.ui.speech.afterVoiceClone
import io.zer0.muse.ui.speech.keyForVoiceCloning
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioSettingsRecoveryTest {
    @Test
    fun onlyVisibleDraftGroupsRequireDiscardConfirmation() {
        val cloud = MediaConfig(ttsEngine = "elevenlabs")
        val connection = SpeechConnectionDraft(cloud)
        val advanced = AdvancedSpeechDraft(cloud)
        assertFalse(connection.dirty(cloud))
        assertFalse(advanced.dirty(cloud))
        connection.endpoint.value = "https://example.invalid"
        advanced.stability.value = 0.2f
        assertTrue(connection.dirty(cloud))
        assertTrue(advanced.dirty(cloud))
        val system = TtsEngineSwitch.apply(cloud, "system").config
        assertFalse(connection.dirty(system))
        assertFalse(advanced.dirty(system))
    }

    @Test
    fun recognitionSwitchRestoresOnlyTheSelectedEngine() {
        val original = AsrConfig(
            provider = AsrProviderType.OPENAI_WHISPER,
            apiKey = "fake-a",
            baseUrl = "https://example.invalid/v1",
            model = "custom",
            followProvider = true,
            providerId = "owner",
            modelId = "chosen",
        )
        val step = original.switchEngine(AsrProviderType.STEP)
        assertEquals("", step.apiKey)
        assertEquals("", step.baseUrl)
        assertEquals("", step.modelId)
        assertFalse(step.followProvider)
        assertEquals(step.defaultModel(), step.model)
        val fresh = step.copy(apiKey = "fake-b")
        assertEquals("", SpeechProviderResolver.resolveAsr(fresh, emptyList()).baseUrl)
        val restored = fresh.switchEngine(AsrProviderType.SYSTEM).switchEngine(original.provider)
        assertEquals(original, restored.copy(savedConnections = emptyMap()))
        assertEquals("fake-b", restored.switchEngine(AsrProviderType.STEP).apiKey)
    }

    @Test
    fun systemAndCloneCannotTransferCredentialsAcrossEngines() {
        val cloud = MediaConfig(
            ttsEngine = "openai",
            ttsApiKey = "fake-a",
            ttsModel = "custom",
            ttsFollowProvider = true,
            ttsProviderId = "owner",
            ttsModelId = "chosen",
        )
        val system = TtsEngineSwitch.apply(cloud, "system").config
        val fish = TtsEngineSwitch.apply(system, "fish").config
        assertEquals("", fish.keyForVoiceCloning("fish", emptyList()))
        assertEquals("", fish.ttsApiKey)
        assertEquals("", fish.ttsModel)
        assertEquals("", fish.ttsModelId)
        assertFalse(fish.ttsFollowProvider)
        val clone = fish.afterVoiceClone("elevenlabs", "v", "fake-b")
        val restored = TtsEngineSwitch.apply(clone, "openai").config
        assertEquals(cloud, restored.copy(savedConnections = emptyMap()))
        assertEquals("", restored.keyForVoiceCloning("elevenlabs", emptyList()))
        val again = TtsEngineSwitch.apply(restored, "elevenlabs").config
        assertEquals("fake-b", again.keyForVoiceCloning("elevenlabs", emptyList()))
    }

    @Test
    fun reselectRetainsTheModelAndChangingProvidersClearsIt() {
        val recognition = AsrConfig(providerId = "p", modelId = "one")
        val speech = MediaConfig(ttsProviderId = "p", ttsModelId = "two")
        assertSame(recognition, recognition.selectProvider("p"))
        assertSame(speech, speech.selectSpeechProvider("p"))
        assertEquals("", recognition.selectProvider("other").modelId)
        assertEquals("", speech.selectSpeechProvider("other").ttsModelId)
    }

    @Test
    fun slidersOnlyChangeTheirOwnFieldAcrossEngineSwitches() {
        val before = MediaConfig(ttsEngine = "openai", ttsApiKey = "fake")
        val switched = TtsEngineSwitch.apply(before.withSpeechControls(1.4f, null), "fish").config
        val after = switched.withSpeechControls(null, 1.6f)
        assertEquals(switched.copy(ttsPitch = 1.6f, ttsSpeechRate = 1.4f), after)
        assertEquals("fish", after.ttsEngine)
        assertEquals("", after.ttsApiKey)
    }

    @Test
    fun vadValidationRejectsMalformedInputWithoutReplacingIt() {
        val config = AsrConfig(provider = AsrProviderType.DASHSCOPE)
        for (level in listOf("2", "-0.1", "0..3", "NaN", "", "Infinity")) {
            assertNull(config.withVadInput(level, "1500"))
        }
        for (duration in listOf("", "0", "-1", "1.2", "999999999999999999999")) {
            assertNull(config.withVadInput("0.1", duration))
        }
        for (level in listOf(0f, 1f)) {
            assertEquals(config.copy(vadThreshold = level), config.withVadInput(level.toString(), "1500"))
        }
        assertTrue(config.supportsLocalVad())
        val step = config.switchEngine(AsrProviderType.STEP)
        assertFalse(step.supportsLocalVad())
        assertFalse(step.supportsHotwords())
        assertTrue(config.switchEngine(AsrProviderType.OPENAI_WHISPER).supportsHotwords())
    }
}
