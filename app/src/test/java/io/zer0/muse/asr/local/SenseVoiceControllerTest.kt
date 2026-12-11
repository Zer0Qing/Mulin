package io.zer0.muse.asr.local

import android.content.Context
import android.media.AudioRecord
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import io.zer0.muse.asr.ASRStatus
import io.zer0.muse.asr.AsrAudioCapture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SenseVoiceControllerTest {
    @Test
    fun releasingBeforeRecorderCreationFinishesClosesItWithoutStarting() = runBlocking {
        val context = mockk<Context>()
        val creating = CountDownLatch(1)
        val completeCreation = CountDownLatch(1)
        val recorder = mockk<AudioRecord>(relaxed = true)
        mockkObject(LocalModelStore, AsrAudioCapture)
        every { LocalModelStore.isReady(context) } returns true
        every { AsrAudioCapture.create(16_000, any()) } answers {
            creating.countDown()
            check(completeCreation.await(5, TimeUnit.SECONDS))
            AsrAudioCapture.Session(recorder, 4096)
        }
        Dispatchers.setMain(StandardTestDispatcher())
        val controller = SenseVoiceController(context)
        try {
            controller.start()
            assertTrue(creating.await(5, TimeUnit.SECONDS))
            controller.stop()
            completeCreation.countDown()
            withTimeout(5_000) { controller.state.first { it.status == ASRStatus.Idle } }
            verify(exactly = 0) { recorder.startRecording() }
            verify(exactly = 1) { recorder.release() }
        } finally {
            completeCreation.countDown()
            controller.dispose()
            unmockkObject(LocalModelStore, AsrAudioCapture)
            Dispatchers.resetMain()
        }
    }
}
