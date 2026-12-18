package io.zer0.muse.tools

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import io.mockk.every
import io.mockk.mockk
import io.zer0.muse.R
import io.zer0.muse.asr.local.parseWavPcm
import io.zer0.muse.ui.speech.PlaybackState
import io.zer0.muse.ui.speech.PlaybackStatus
import io.zer0.muse.ui.speech.awaitPlaybackReady
import io.zer0.muse.ui.speech.playReadingChunks
import io.zer0.muse.ui.translate.TranslationSpeechSource
import io.zer0.muse.ui.translate.translationSpeechAction
import io.zer0.muse.ui.translate.translationSpeechSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class AudioToolsRecoveryTest {
    @Test
    fun translationSpeechActionFollowsOwnedPlaybackIncludingPreparationAndPause() {
        val actions = mutableListOf<String>()
        val prefix = "translation:test:"
        val states = listOf(
            PlaybackState(),
            PlaybackState(status = PlaybackStatus.Playing, utteranceId = "other"),
            PlaybackState(status = PlaybackStatus.Preparing, utteranceId = "${prefix}SOURCE:one"),
            PlaybackState(status = PlaybackStatus.Paused, utteranceId = "${prefix}SOURCE:one"),
            PlaybackState(status = PlaybackStatus.Ended, utteranceId = "${prefix}SOURCE:one"),
            PlaybackState(status = PlaybackStatus.Failed, utteranceId = "${prefix}SOURCE:one"),
            PlaybackState(status = PlaybackStatus.Playing, utteranceId = "${prefix}RESULT:two"),
        )
        for (state in states) {
            val speaking = translationSpeechSource(state, prefix) == TranslationSpeechSource.SOURCE
            translationSpeechAction(speaking, { actions.add("read") }, { actions.add("stop") })()
        }
        assertEquals(listOf("read", "read", "stop", "stop", "read", "read", "read"), actions)
    }

    @Test
    fun bluetoothReportsHardwarePermissionAndReadErrorsSeparately() = runTest {
        val context = mockk<Context>()
        val manager = mockk<BluetoothManager>()
        val adapter = mockk<BluetoothAdapter>()
        every { context.getSystemService(BluetoothManager::class.java) } returns manager
        every { context.getString(any<Int>()) } answers { firstArg<Int>().toString() }
        every { manager.adapter } returns null
        val tools = SystemToolsImpl(context)
        assertEquals(R.string.tool_bluetooth_unsupported.toString(), tools.execToggleBluetooth(emptyMap()))
        every { manager.adapter } returns adapter
        every { context.checkSelfPermission(any()) } returns PackageManager.PERMISSION_DENIED
        assertEquals(R.string.audio_bluetooth_permission.toString(), tools.execGetBluetoothDevices(emptyMap()))
        every { context.checkSelfPermission(any()) } returns PackageManager.PERMISSION_GRANTED
        every { adapter.isEnabled } returns true
        every { adapter.bondedDevices } throws IllegalStateException()
        assertEquals(R.string.audio_bluetooth_failed.toString(), tools.execGetBluetoothDevices(emptyMap()))
        every { adapter.bondedDevices } returns emptySet()
        assertTrue(tools.execGetBluetoothDevices(emptyMap()).endsWith(R.string.tool_bluetooth_empty.toString()))
    }

    @Test
    @Config(sdk = [28])
    @Suppress("DEPRECATION")
    fun disableRefusalNeverClaimsSuccess() = runTest {
        val context = mockk<Context>()
        val manager = mockk<BluetoothManager>()
        val adapter = mockk<BluetoothAdapter>()
        every { context.getSystemService(BluetoothManager::class.java) } returns manager
        every { manager.adapter } returns adapter
        every { context.getString(R.string.audio_bluetooth_failed) } returns "failed"
        every { adapter.disable() } returns false
        assertEquals("failed", SystemToolsImpl(context).execToggleBluetooth(mapOf("action" to "off")))
    }

    @Test
    fun readAloudStopsAtFirstFailureAndCanResumeThere() = runTest {
        val chunks = mutableListOf<Int>()
        assertFalse(
            playReadingChunks(0, 3) {
                chunks.add(it)
                it != 1
            },
        )
        assertEquals(listOf(0, 1), chunks)
        assertTrue(playReadingChunks(1, 3) { chunks.add(it) })
        assertEquals(listOf(0, 1, 1, 2), chunks)
        assertFalse(awaitPlaybackReady(CompletableDeferred(false)))
        assertFalse(awaitPlaybackReady(CompletableDeferred()))
        assertTrue(awaitPlaybackReady(CompletableDeferred(true)))
    }

    @Test
    fun speechRejectsSyncAndAsyncFailureAndHonorsCancellation() = runTest {
        assertFalse(acceptedSpeech(-1, CompletableDeferred(true)))
        assertFalse(acceptedSpeech(0, CompletableDeferred(false)))
        assertTrue(acceptedSpeech(0, CompletableDeferred(true)))
        val job = launch { acceptedSpeech(0, CompletableDeferred()) }
        runCurrent()
        job.cancelAndJoin()
        assertTrue(job.isCancelled)
    }

    @Test
    fun decodedSamplesProduceBoundedMonoWave() {
        val wave = WorkspaceWave(52)
        assertNull(wave.finish())
        wave.append(shortArrayOf(1, -2), 16_000)
        wave.append(shortArrayOf(3, 4), 16_000)
        val (samples, rate) = checkNotNull(parseWavPcm(checkNotNull(wave.finish())))
        assertEquals(16_000, rate)
        assertArrayEquals(shortArrayOf(1, -2, 3, 4), samples)
        assertTrue(runCatching { wave.append(shortArrayOf(5), 16_000) }.isFailure)
    }
}
