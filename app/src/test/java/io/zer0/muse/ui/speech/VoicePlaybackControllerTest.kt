package io.zer0.muse.ui.speech

import android.content.Context
import android.media.AudioManager
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

class VoicePlaybackControllerTest {

    @Before
    fun setUp() {
        Dispatchers.setMain(StandardTestDispatcher())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun lateCallbackFromOldPlayerDoesNotStopNewPlayback() {
        val first = FakePlayer()
        val second = FakePlayer()
        var factoryCalls = 0
        val controller = VoicePlaybackController(
            playerFactory = { if (factoryCalls++ == 0) first else second },
        )
        val file = File.createTempFile("voice", ".mp3").apply { deleteOnExit() }

        controller.toggle("voice-a", file)
        assertEquals("voice-a", controller.state.uri)
        controller.toggle("voice-b", file)
        assertEquals("voice-b", controller.state.uri)
        assertTrue(controller.state.isPlaying)

        // 旧播放器在 release 之后迟到的完成/错误回调不能停掉新播放。
        first.complete()
        first.error(IllegalStateException("old error"))
        assertEquals("voice-b", controller.state.uri)
        assertTrue(controller.state.isPlaying)

        second.complete()
        assertEquals(null, controller.state.uri)
        assertFalse(controller.state.isPlaying)
    }

    @Test
    fun missingAudioFocusDoesNotCreateAPlayerOrMarkMessageAsPlayed() {
        val context = mockk<Context>()
        every { context.getSystemService(AudioManager::class.java) } returns null
        val controller = VoicePlaybackController(appContext = context, playerFactory = {
            error("Player must not load without audio focus")
        })

        controller.toggle("voice-a", File("voice-a.mp3"))

        assertEquals(null, controller.state.uri)
        assertFalse(controller.state.isPlaying)
        assertTrue(controller.state.playedUris.isEmpty())
    }

    @Test
    fun changingRouteWhilePausedReopensWithTheNewRouteAndSavedPosition() {
        val first = FakePlayer().apply { position = 310L }
        val second = FakePlayer()
        val players = ArrayDeque(listOf(first, second))
        val controller = VoicePlaybackController(playerFactory = players::removeFirst)
        val file = File("voice-a.mp3")
        controller.toggle("voice-a", file)
        controller.toggle("voice-a", file)

        controller.toggleEarpiece(file)
        controller.toggle("voice-a", file)

        assertTrue(second.earpiece)
        assertEquals(310L, second.position)
        assertTrue(controller.state.isPlaying)
        controller.stop()
    }

    @Test
    fun rejectedEarpieceDoesNotRestartOnSpeakerOrTrapSubsequentPlayback() {
        for (paused in listOf(true, false)) {
            var loads = 0
            val controller = VoicePlaybackController(
                requestEarpiece = { false },
                playerFactory = {
                    loads++
                    FakePlayer().apply { position = 273L }
                },
            )
            val file = File("voice-a.mp3")
            controller.toggle("a", file)
            if (paused) controller.toggle("a", file)
            controller.toggleEarpiece(file)
            if (paused) controller.toggle("a", file)
            assertFalse(controller.state.isPlaying)
            assertFalse(controller.state.earpieceMode)
            assertEquals("a", controller.state.uri)
            assertEquals(273L, controller.state.positionMs)
            assertEquals(1, loads)
            controller.toggle("a", file)
            assertTrue(controller.state.isPlaying)
            controller.toggle("b", file)
            assertEquals("b", controller.state.uri)
            assertTrue(controller.state.isPlaying)
            controller.stop()
        }
    }

    private class FakePlayer : VoiceAudioPlayer {
        var position = 0L
        var earpiece = false
        private var completion: (() -> Unit)? = null
        private var error: ((Throwable) -> Unit)? = null
        override fun load(file: File, onCompletion: () -> Unit, onError: (Throwable) -> Unit): Boolean {
            completion = onCompletion
            error = onError
            return true
        }
        fun complete() {
            completion?.invoke()
        }

        fun error(cause: Throwable) {
            error?.invoke(cause)
        }

        override fun start() = Unit

        override fun pause() = Unit
        override fun positionMs(): Long = position
        override fun seekTo(positionMs: Long) {
            position = positionMs
        }
        override fun setEarpieceMode(earpiece: Boolean) {
            this.earpiece = earpiece
        }
        override fun release() = Unit
    }
}
