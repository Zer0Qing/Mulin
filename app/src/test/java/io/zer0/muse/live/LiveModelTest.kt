package io.zer0.muse.live

import io.zer0.ai.core.Model
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.ProviderType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveModelTest {
    private val voice = Model("team/realtime-a", providerId = "speech")
    private val provider = ProviderConfig(
        id = "speech", displayName = "Voice", type = ProviderType.OPENAI,
        baseUrl = "https://gateway.example/edge/v1", apiKey = "test-only", models = listOf(voice),
    )

    @Test
    fun callUsesOnlyTheChosenModelAndProvider() {
        val selected = provider.liveModels().single()
        val request = requireNotNull(selected.provider.liveRequest(selected.model.id))
        assertEquals("gateway.example", request.url.host)
        assertEquals("/edge/v1/realtime", request.url.encodedPath)
        assertEquals(voice.id, request.url.queryParameter("model"))
        assertNull(provider.liveRequest("other"))
        assertTrue(provider.copy(apiKey = "").liveModels().isEmpty())
        assertTrue(provider.copy(enabled = false).liveModels().isEmpty())
        assertTrue(provider.copy(hiddenModelIds = setOf(voice.id)).liveModels().isEmpty())
        assertTrue(provider.copy(baseUrl = "http://gateway.example/v1").liveModels().isEmpty())
        assertTrue(provider.copy(baseUrl = "https://chatgpt.com/backend-api/codex").liveModels().isEmpty())
    }

    @Test
    fun audioMustBeBidirectionalOrARealtimeConversationModel() {
        val speech = voice.copy(id = "bidirectional", inputModalities = setOf("audio"), outputModalities = setOf("audio"))
        val models = listOf(
            speech, voice.copy(id = "gpt-realtime-whisper"), voice.copy(id = "text"),
            voice.copy(id = "tts"), voice.copy(id = "realtime", supportsStreaming = false),
            speech.copy(id = "wrong", providerId = "other"),
        )
        assertEquals(listOf(speech), provider.copy(models = models).callModels())
    }
}
