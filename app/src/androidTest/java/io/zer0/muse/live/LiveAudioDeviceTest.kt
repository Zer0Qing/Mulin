package io.zer0.muse.live

import android.Manifest
import android.content.Context
import android.os.Build
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = Build.VERSION_CODES.P)
class LiveAudioDeviceTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun recordsPcmAndInterruptsQueuedPlayback() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        InstrumentationRegistry.getInstrumentation().uiAutomation.grantRuntimePermission(
            context.packageName,
            Manifest.permission.RECORD_AUDIO,
        )
        compose.setContent {}
        compose.waitForIdle()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        val captured = CompletableDeferred<Int>()
        val captureCount = AtomicInteger()
        val failed = CompletableDeferred<Unit>()
        val played = CompletableDeferred<LiveAudioItem>()
        val audible = CompletableDeferred<LiveAudioItem>()
        val audio = LiveAudio(
            context,
            scope,
            failed = { failed.complete(Unit) },
            audible = { audible.complete(it) },
        ) { item, _ -> played.complete(item) }
        try {
            withContext(Dispatchers.Main) {
                assertTrue(audio.acquireFocus())
                audio.record {
                    captureCount.incrementAndGet()
                    captured.complete(it.size)
                }
            }
            val bytes = withTimeout(8_000) { captured.await() }
            assertTrue(bytes > 0 && bytes % 2 == 0)
            val item = LiveAudioItem("first", 0)
            repeat(4) { assertTrue(audio.offer(item, ByteArray(LIVE_SAMPLE_RATE))) }
            assertTrue(audio.seal(item))
            val playback = awaitPlayback(audio)
            assertEquals(item, withTimeout(2_000) { audible.await() })
            val heard = audio.interrupt(playback)
            assertNotNull(heard)
            assertEquals(item, heard?.first)
            assertTrue(checkNotNull(heard).second in 0L until 2_000L)
            assertFalse(played.isCompleted)
            assertNull(audio.interrupt(playback))

            val following = LiveAudioItem("next", 0)
            val capturesBeforeNext = captureCount.get()
            repeat(4) { assertTrue(audio.offer(following, ByteArray(LIVE_SAMPLE_RATE))) }
            val nextPlayback = awaitPlayback(audio)
            assertNull(audio.interrupt(playback))
            assertEquals(following, audio.interrupt(nextPlayback)?.first)
            withTimeout(3_000) {
                while (captureCount.get() <= capturesBeforeNext) delay(20)
            }
            assertFalse(failed.isCompleted)
        } finally {
            val released = CompletableDeferred<Boolean>()
            try {
                withContext(Dispatchers.Main) { audio.close { released.complete(it) } }
                assertTrue(withTimeout(3_000) { released.await() })
                assertFalse(audio.offer(LiveAudioItem("closed", 0), ByteArray(LIVE_SAMPLE_RATE)))
            } finally {
                scope.cancel()
            }
        }
    }

    private suspend fun awaitPlayback(audio: LiveAudio): Long = withTimeout(2_000) {
        var playback = audio.audiblePlayback()
        while (playback == null) {
            delay(20)
            playback = audio.audiblePlayback()
        }
        playback
    }
}
