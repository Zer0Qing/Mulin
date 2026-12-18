package io.zer0.muse.ui.speech

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.TimeUnit

class VoiceCloningProviderRequestTest {
    @Test
    fun fishListsWorkspaceVoicesAndUsesTheKeyOfEachRequest() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(
                MockResponse().setBody("""{"items":[{"_id":"voice-a","type":"tts","state":"training"},{"_id":"song","type":"svc"}]}"""),
            )
            server.enqueue(MockResponse().setBody("""{"items":[{"_id":"voice-b","type":"tts","state":"trained"}]}"""))
            val service = VoiceCloningService(mapOf("fish" to FishAudioVoiceCloningProvider(OkHttpClient(), server.url("/").toString())))

            val first = service.listClonedVoices("fish", " account-a ").getOrThrow().single()
            val second = service.listClonedVoices("fish", "account-b").getOrThrow().single()
            val requests = List(2) { requireNotNull(server.takeRequest(5, TimeUnit.SECONDS)) }
            assertEquals(listOf("Bearer account-a", "Bearer account-b"), requests.map { it.getHeader("Authorization") })
            assertTrue(requests.all { it.requestUrl?.queryParameter("self") == "true" })
            assertEquals("voice-a", first.voiceId)
            assertEquals(VoiceCloneStatus.PROCESSING, first.status)
            assertEquals("voice-b", second.voiceId)
            assertEquals(VoiceCloneStatus.READY, second.status)
        }
    }

    @Test
    fun elevenLabsUploadsTheRealSampleTypeAndKeepsVerificationStatus() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("""{"voice_id":"verify-me","requires_verification":true}"""))
            server.enqueue(
                MockResponse().setBody(
                    """{"voices":[{"voice_id":"verify-me","category":"cloned","voice_verification":{"requires_verification":true,"is_verified":false}},{"voice_id":"someone-else","category":"cloned","is_owner":false}]}""",
                ),
            )
            val provider = ElevenLabsVoiceCloningProvider(OkHttpClient(), server.url("/v1").toString())
            val created = provider.cloneVoice(
                "fixture-key",
                "Draft",
                VoiceCloneSample(byteArrayOf(1, 2, 3), "draft.wav", "audio/wav"),
            ).getOrThrow()
            val listed = provider.listClonedVoices("fixture-key").getOrThrow().single()
            val upload = requireNotNull(server.takeRequest(5, TimeUnit.SECONDS))
            val body = upload.body.readUtf8()

            assertEquals("/v1/voices/add", upload.path)
            assertTrue(body.contains("filename=\"draft.wav\""))
            assertTrue(body.contains("Content-Type: audio/wav"))
            assertEquals(VoiceCloneStatus.VERIFICATION, created.status)
            assertEquals(created.voiceId, listed.voiceId)
            assertEquals(VoiceCloneStatus.VERIFICATION, listed.status)
        }
    }
}
