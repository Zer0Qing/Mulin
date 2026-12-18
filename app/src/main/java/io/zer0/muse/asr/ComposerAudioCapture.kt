package io.zer0.muse.asr

import android.content.Context
import android.media.AudioRecord
import io.zer0.common.Logger
import io.zer0.muse.R
import io.zer0.muse.asr.AudioAmplitude.appendAmplitude
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicLong

internal class ComposerAudioCapture(
    private val context: Context,
    private val scope: CoroutineScope,
    private val openMic: (Int, String) -> AsrAudioCapture.Session? = AsrAudioCapture::create,
    private val stopPlayback: () -> Unit,
) {
    private class Recording(
        val sequence: Long,
        val recorder: AudioRecord,
        val config: AsrConfig,
        val isCurrent: () -> Boolean,
        val submit: (String) -> Boolean,
    ) {
        val pcm = ComposerPcm()
        lateinit var readJob: Job
        val maxBytes = config.sampleRate * 2 * 120
    }

    private val mutableState = MutableStateFlow(ASRState())
    private val sequence = AtomicLong()
    val state = mutableState.asStateFlow()
    private var current: Recording? = null
    private var finalization: Job? = null

    fun start(config: AsrConfig, isCurrent: () -> Boolean, submit: (String) -> Boolean): Boolean {
        if (current != null || finalization?.isActive == true || !isCurrent()) return false
        val rate = when (config.provider) {
            AsrProviderType.LOCAL_SENSEVOICE -> 16_000
            AsrProviderType.OPENAI_REALTIME -> 24_000
            else -> config.sampleRate
        }
        stopPlayback()
        val capture = openMic(rate, "ComposerAudio")
            ?: return fail(R.string.asr_error_mic_init_failed)
        val device = capture.recorder
        try {
            device.startRecording()
        } catch (error: RuntimeException) {
            Logger.w("ComposerAudio", "Could not start microphone capture", error)
            device.release()
            return fail(R.string.asr_error_recording_start_failed)
        }
        val clip = Recording(sequence.incrementAndGet(), device, config.copy(sampleRate = rate), isCurrent, submit)
        current = clip
        mutableState.value = ASRState(status = ASRStatus.Listening, isAvailable = true)
        clip.readJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                withContext(Dispatchers.IO) {
                    val buffer = ByteArray(capture.bufferSize)
                    while (isActive && clip.pcm.size() < clip.maxBytes) {
                        val count = clip.pcm.read(buffer) {
                            device.read(buffer, 0, minOf(buffer.size, clip.maxBytes - clip.pcm.size()), AudioRecord.READ_NON_BLOCKING)
                        }
                        when {
                            count < 0 -> break
                            count == 0 -> delay(15)
                            else -> {
                                val amplitude = AudioAmplitude.calculateRmsAmplitude(buffer, count)
                                mutableState.update {
                                    if (sequence.get() == clip.sequence && it.status == ASRStatus.Listening) {
                                        it.copy(amplitudes = it.amplitudes.appendAmplitude(amplitude))
                                    } else {
                                        it
                                    }
                                }
                                delay(15)
                            }
                        }
                    }
                }
            } finally {
                withContext(NonCancellable + Dispatchers.IO) { releaseRecorder(device) }
                if (clip.pcm.failed && current === clip) {
                    current = null
                    fail(R.string.asr_error_capture_generic)
                }
            }
        }
        return true
    }

    fun commit() {
        val clip = current ?: return
        current = null
        mutableState.value = ASRState(status = ASRStatus.Stopping, isAvailable = true)
        finalization = scope.launch {
            clip.readJob.cancelAndJoin()
            if (sequence.get() != clip.sequence || !clip.isCurrent()) {
                if (sequence.get() == clip.sequence) mutableState.value = ASRState()
                return@launch
            }
            try {
                val bytes = clip.pcm.committedBytes()
                if (bytes == null) {
                    fail(R.string.asr_error_capture_generic)
                    return@launch
                }
                val text = AsrClientFactory.transcribeComposerAudio(clip.config, context, bytes)?.trim()
                if (!currentCoroutineContext().isActive || sequence.get() != clip.sequence || !clip.isCurrent()) return@launch
                if (text.isNullOrBlank()) {
                    fail(R.string.chat_voice_no_transcript)
                } else if (clip.submit(text)) {
                    mutableState.value = ASRState(isAvailable = true)
                } else {
                    fail(R.string.chat_voice_send_failed)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                Logger.w("ComposerAudio", "Could not transcribe the committed recording", failure)
                if (sequence.get() == clip.sequence && clip.isCurrent()) fail(R.string.chat_voice_no_transcript)
            } finally {
                if (sequence.get() == clip.sequence && mutableState.value.status == ASRStatus.Stopping) {
                    mutableState.value = ASRState()
                }
            }
        }
    }

    fun cancel() {
        sequence.incrementAndGet()
        val abandoned = current
        current = null
        abandoned?.readJob?.cancel()
        finalization?.cancel()
        finalization = null
        mutableState.value = ASRState()
    }

    private fun releaseRecorder(recorder: AudioRecord) {
        try {
            if (recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) recorder.stop()
        } catch (error: IllegalStateException) {
            Logger.w("ComposerAudio", "Microphone stopped before capture cleanup", error)
        } finally {
            recorder.release()
        }
    }

    private fun fail(message: Int): Boolean {
        mutableState.value = ASRState(status = ASRStatus.Error, errorMessage = context.getString(message))
        return false
    }
}

internal class ComposerPcm {
    private val data = ByteArrayOutputStream()
    var failed = false
        private set

    fun size() = data.size()

    fun read(buffer: ByteArray, receive: () -> Int): Int {
        val count = try {
            receive()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: RuntimeException) {
            Logger.w("ComposerAudio", "Microphone read failed", failure)
            -1
        }
        if (count < 0) {
            failed = true
            data.reset()
        } else if (!failed && count > 0) {
            data.write(buffer, 0, count)
        }
        return count
    }

    fun committedBytes(): ByteArray? = if (failed) null else data.toByteArray()
}
