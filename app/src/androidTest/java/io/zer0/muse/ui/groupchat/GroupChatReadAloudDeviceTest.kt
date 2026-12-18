package io.zer0.muse.ui.groupchat

import android.app.ActivityManager
import android.content.Context
import android.os.SystemClock
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Density
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.zer0.common.AppJson
import io.zer0.muse.R
import io.zer0.muse.data.MediaConfig
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.assistant.AssistantRoleSpeechVoice
import io.zer0.muse.data.assistant.AssistantRoleVoiceSettings
import io.zer0.muse.data.groupchat.GroupChatRepository
import io.zer0.muse.ui.speech.CloudTtsService
import io.zer0.muse.ui.speech.MediaPlayerVoiceAudioPlayer
import io.zer0.muse.ui.speech.PlaybackStatus
import io.zer0.muse.ui.speech.ReadAloudAction
import io.zer0.muse.ui.speech.ReadAloudControl
import io.zer0.muse.ui.speech.ReadAloudPlaybackService
import io.zer0.muse.ui.speech.TtsControllerWidget
import io.zer0.muse.ui.speech.TtsManager
import io.zer0.muse.ui.chat.TtsAudioPlayer
import io.zer0.muse.ui.theme.MuseTheme
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext

@RunWith(AndroidJUnit4::class)
class GroupChatReadAloudDeviceTest {
    @get:Rule val compose = createComposeRule()
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun readingUsesMessageTextAndIsolatesVoiceStopAndLeavingTheGroup() {
        val requests = CopyOnWriteArrayList<Pair<String, String>>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val body = Buffer().also { request.body?.writeTo(it) }.readUtf8()
            requests += request.url.encodedPath to body
            val bytes = silentWav(if ("Short notice" in body) 3 else 18)
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(bytes.toResponseBody("audio/wav".toMediaType())).build()
        }.build()
        val tts = TtsManager(context, CloudTtsService(client))
        onMain {
            tts.applyConfig(MediaConfig(ttsEngine = "elevenlabs", ttsApiKey = "fixture", ttsVoice = "global-fixture"))
        }
        val koin = GlobalContext.get()
        val assistantRepository = koin.get<AssistantRepository>()
        val groups = koin.get<GroupChatRepository>()
        val assistant = AssistantEntity(
            id = UUID.randomUUID().toString(),
            name = "Narrator fixture",
            roleVoiceSettingsJson = AppJson.encodeToString(
                AssistantRoleVoiceSettings.serializer(),
                AssistantRoleVoiceSettings(speech = AssistantRoleSpeechVoice("elevenlabs", "clone-fixture")),
            ),
        )
        val groupId = runBlocking { groups.createChat("Reading fixture", listOf(assistant.id)) }
        try {
            runBlocking {
                assistantRepository.upsert(assistant)
                groups.sendMessage(groupId, "assistant", assistant.id, assistant.name, "First message for voice playback")
                groups.sendMessage(groupId, "user", "local", "Reader", "Second message for voice playback")
                groups.sendMessage(groupId, "user", "local", "Reader", "Short notice")
            }
            var visible by mutableStateOf(true)
            compose.setContent {
                MuseTheme {
                    if (visible) GroupChatDetailScreen(groupId, onBack = { visible = false }, ttsManager = tts)
                }
            }
            playMessage("First message for voice playback")
            waitForPlaying(tts)
            val first = requireNotNull(tts.playbackState.value.utteranceId)
            assertTrue(requests.any { (path, body) -> path.endsWith("/clone-fixture") && "First message for voice playback" in body })
            compose.onNodeWithContentDescription(label(R.string.chat_tts_stop)).assertIsDisplayed()

            playMessage("Second message for voice playback")
            compose.waitUntil(10_000) { tts.playbackState.value.utteranceId != first && tts.playbackState.value.durationMs > 0 }
            assertTrue(requests.any { (path, body) -> path.endsWith("/global-fixture") && "Second message for voice playback" in body })
            compose.onNodeWithContentDescription(label(R.string.chat_tts_stop)).performClick()
            compose.waitUntil(10_000) { tts.playbackState.value.status == PlaybackStatus.Idle && !serviceRunning() }

            playMessage("Short notice")
            waitForPlaying(tts)
            compose.waitUntil(10_000) { serviceRunning(foreground = true) }
            compose.waitUntil(10_000) { tts.playbackState.value.status == PlaybackStatus.Ended && !serviceRunning() }
            compose.onNodeWithContentDescription(label(R.string.chat_tts_stop)).assertDoesNotExist()

            playMessage("First message for voice playback")
            waitForPlaying(tts)
            compose.runOnIdle { visible = false }
            compose.waitUntil(10_000) { tts.playbackState.value.status == PlaybackStatus.Idle && !serviceRunning() }

            compose.runOnIdle { visible = true }
            playMessage("Second message for voice playback")
            waitForPlaying(tts)
            val groupUtterance = requireNotNull(tts.playbackState.value.utteranceId)
            onMain { assertTrue(tts.speak("Other playback owner", "other-fixture")) }
            waitForPlaying(tts)
            assertNotEquals(groupUtterance, tts.playbackState.value.utteranceId)
            compose.runOnIdle { visible = false }
            compose.waitForIdle()
            assertEquals("other-fixture", tts.playbackState.value.utteranceId)
            assertEquals(PlaybackStatus.Playing, tts.playbackState.value.status)
        } finally {
            onMain(tts::shutdown)
            runBlocking {
                groups.deleteChat(groupId)
                assistantRepository.delete(assistant.id)
            }
            client.dispatcher.executorService.shutdown()
            client.connectionPool.evictAll()
        }
    }

    @Test
    fun pausingPreparationAndChangingSpeedOrSectionKeepsTheCorrectPlaybackPaused() {
        val holdFirst = CountDownLatch(1)
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            check(holdFirst.await(24, TimeUnit.SECONDS))
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(silentWav(18).toResponseBody("audio/wav".toMediaType())).build()
        }.build()
        val tts = TtsManager(context, CloudTtsService(client))
        try {
            compose.setContent {
                val scale = (LocalConfiguration.current.screenWidthDp / 320f).coerceAtLeast(1f)
                val density = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(density.density * scale, fontScale = 1.5f)) {
                    MuseTheme {
                        Column {
                            TtsAudioPlayer("first-reading", modifier = Modifier.testTag("bubble-reading"), ttsManager = tts)
                            TtsControllerWidget(modifier = Modifier.testTag("floating-reading"), ttsManager = tts)
                        }
                    }
                }
            }
            onMain {
                tts.applyConfig(MediaConfig(ttsEngine = "elevenlabs", ttsApiKey = "fixture", ttsVoice = "fixture"))
                assertTrue(tts.speak("A deliberately long read aloud sentence. ".repeat(12), "first-reading"))
            }
            waitForStatus(tts, PlaybackStatus.Preparing)
            val floating = hasAnyAncestor(hasTestTag("floating-reading"))
            val bubble = hasAnyAncestor(hasTestTag("bubble-reading"))
            compose.onNode(hasContentDescription(label(R.string.speech_pause_cd)) and floating).performClick()
            waitForStatus(tts, PlaybackStatus.Paused)
            holdFirst.countDown()
            compose.waitUntil(12_000) { tts.playbackState.value.durationMs > 0L }
            assertEquals(0L, tts.playbackState.value.positionMs)

            compose.onNode(hasContentDescription(label(R.string.common_expand)) and floating).performClick()
            compose.onNodeWithContentDescription(label(R.string.speech_previous_chunk_cd)).assertIsNotEnabled()
            val oldSpeed = context.getString(R.string.speech_playback_speed_cd, "1.0")
            val newSpeed = context.getString(R.string.speech_playback_speed_cd, "1.2")
            compose.onNode(hasContentDescription(oldSpeed) and bubble).performClick()
            compose.onNode(hasContentDescription(newSpeed) and floating).assertIsDisplayed()
            assertEquals(1.2f, tts.readingSpeed.value)
            assertUnmoving(tts)

            onMain {
                ReadAloudControl.emit(ReadAloudAction.PAUSE)
                ReadAloudControl.emit(ReadAloudAction.RESUME)
            }
            assertUnmoving(tts)

            compose.onNodeWithContentDescription(label(R.string.speech_next_chunk_cd)).performClick()
            compose.waitUntil(12_000) {
                val reading = tts.playbackState.value
                reading.currentChunkIndex == 1 && reading.durationMs > 0L
            }
            assertUnmoving(tts)
            compose.onNodeWithContentDescription(label(R.string.speech_seek_forward_5s_cd)).performClick()
            compose.waitUntil(10_000) { tts.playbackState.value.positionMs >= 4_000L }
            compose.onNode(hasContentDescription(label(R.string.speech_resume_cd)) and floating).performClick()
            waitForPlaying(tts)

            val oldPlayback = tts.playbackState.value
            onMain {
                assertTrue(tts.speak("New playback owner", "second-reading"))
                tts.toggleReadAloud(oldPlayback)
                tts.stopReadAloud(oldPlayback)
                tts.seekReadAloud(oldPlayback, 10_000L)
            }
            waitForPlaying(tts)
            assertEquals("second-reading", tts.playbackState.value.utteranceId)
            compose.onNode(hasTestTag("bubble-reading")).assertDoesNotExist()
        } finally {
            holdFirst.countDown()
            onMain(tts::shutdown)
            client.dispatcher.executorService.shutdown()
            client.connectionPool.evictAll()
        }
    }

    @Test
    fun savedVoiceCanPauseBeforePreparationAndKeepsNewSpeedUntilResume() {
        val file = File.createTempFile("voice-controls-", ".wav", context.cacheDir)
        val player = MediaPlayerVoiceAudioPlayer()
        fun position(): Long {
            var value = 0L
            onMain { value = player.positionMs() }
            return value
        }
        try {
            file.writeBytes(silentWav(12))
            onMain {
                assertTrue(player.load(file, onCompletion = {}, onError = { throw AssertionError(it) }))
                player.pause()
                player.setSpeed(1.5f)
            }
            val opened = SystemClock.elapsedRealtime()
            compose.waitUntil(3_000) { SystemClock.elapsedRealtime() - opened >= 750L }
            assertEquals(0L, position())
            onMain { player.start() }
            compose.waitUntil(10_000) { position() >= 500L }
            onMain {
                player.pause()
                player.setSpeed(2.0f)
            }
            val pausedPosition = position()
            val pausedAt = SystemClock.elapsedRealtime()
            compose.waitUntil(3_000) { SystemClock.elapsedRealtime() - pausedAt >= 400L }
            assertTrue(position() - pausedPosition < 100L)
            onMain { player.start() }
            compose.waitUntil(10_000) { position() > pausedPosition + 250L }
        } finally {
            onMain(player::release)
            file.delete()
        }
    }

    private fun assertUnmoving(tts: TtsManager) {
        val before = tts.playbackState.value.positionMs
        val time = SystemClock.elapsedRealtime()
        compose.waitUntil(3_000) { SystemClock.elapsedRealtime() - time >= 350L }
        assertEquals(PlaybackStatus.Paused, tts.playbackState.value.status)
        assertEquals(before, tts.playbackState.value.positionMs)
    }

    private fun waitForStatus(tts: TtsManager, status: PlaybackStatus) {
        compose.waitUntil(10_000) { tts.playbackState.value.status == status }
    }

    private fun playMessage(text: String) {
        compose.waitUntil(10_000) { compose.onAllNodes(hasText(text), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(text, useUnmergedTree = true).performScrollTo().performTouchInput { doubleClick() }
        compose.onNodeWithText(label(R.string.chat_tts_play)).performScrollTo().performClick()
    }

    private fun waitForPlaying(tts: TtsManager) {
        compose.waitUntil(10_000) {
            val playback = tts.playbackState.value
            playback.status == PlaybackStatus.Playing && playback.durationMs > 0
        }
    }

    @Suppress("DEPRECATION")
    private fun serviceRunning(foreground: Boolean = false): Boolean = context.getSystemService(ActivityManager::class.java)
        ?.getRunningServices(Int.MAX_VALUE)
        .orEmpty()
        .any { it.service.className == ReadAloudPlaybackService::class.java.name && (!foreground || it.foreground) }

    private fun label(resource: Int) = context.getString(resource)

    private fun onMain(block: () -> Unit) = InstrumentationRegistry.getInstrumentation().runOnMainSync(block)

    private fun silentWav(seconds: Int): ByteArray {
        val sampleRate = 8_000
        val dataBytes = seconds * sampleRate * 2
        return ByteBuffer.allocate(44 + dataBytes).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".encodeToByteArray())
            putInt(36 + dataBytes)
            put("WAVEfmt ".encodeToByteArray())
            putInt(16)
            putShort(1)
            putShort(1)
            putInt(sampleRate)
            putInt(sampleRate * 2)
            putShort(2)
            putShort(16)
            put("data".encodeToByteArray())
            putInt(dataBytes)
        }.array()
    }
}
