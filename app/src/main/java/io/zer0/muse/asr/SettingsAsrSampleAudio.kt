package io.zer0.muse.asr

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import io.zer0.common.Logger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.nio.ByteBuffer
import java.nio.ByteOrder

internal data class SettingsAsrSample(val pcm: ByteArray, val sampleRate: Int) {
    val durationMs: Long get() = pcm.size * 1_000L / (sampleRate * PCM_BYTES_PER_FRAME)
}

internal const val ASR_SAMPLE_SECONDS = 10
private const val PCM_BYTES_PER_FRAME = 2
private const val AUDIO_POLL_MS = 15L
private const val AUDIO_PLAYBACK_GRACE_MS = 3_000L
private const val TAG = "SettingsAsrSample"

internal fun AsrConfig.sampleCaptureRate(): Int = when (provider) {
    AsrProviderType.SYSTEM, AsrProviderType.LOCAL_SENSEVOICE -> 16_000
    AsrProviderType.OPENAI_REALTIME -> 24_000
    else -> sampleRate
}

internal suspend fun captureSettingsAsrSample(
    sampleRate: Int,
    finish: CompletableDeferred<Unit>,
): SettingsAsrSample? = withContext(Dispatchers.IO) {
    val capture = AsrAudioCapture.create(sampleRate, TAG) ?: return@withContext null
    val recorder = capture.recorder
    try {
        recorder.startRecording()
        check(recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING)
        val buffer = ByteArray(capture.bufferSize)
        val audio = ComposerPcm()
        val maxBytes = sampleRate * PCM_BYTES_PER_FRAME * ASR_SAMPLE_SECONDS
        while (!finish.isCompleted && audio.size() < maxBytes) {
            val count = audio.read(buffer) {
                val length = minOf(buffer.size, maxBytes - audio.size())
                recorder.read(buffer, 0, length, AudioRecord.READ_NON_BLOCKING)
            }
            if (count < 0) break
            delay(AUDIO_POLL_MS)
        }
        val pcm = audio.committedBytes()?.takeIf { it.isNotEmpty() && it.size % PCM_BYTES_PER_FRAME == 0 }
        pcm?.let { SettingsAsrSample(it, sampleRate) }
    } finally {
        try {
            if (recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) recorder.stop()
        } catch (failure: IllegalStateException) {
            Logger.w(TAG, "Microphone stopped before capture cleanup", failure)
        } finally {
            recorder.release()
        }
    }
}

internal suspend fun playSettingsAsrSample(sample: SettingsAsrSample): Boolean = withContext(Dispatchers.IO) {
    val track = AudioTrack.Builder()
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build(),
        )
        .setAudioFormat(
            AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(sample.sampleRate)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .build(),
        )
        .setBufferSizeInBytes(sample.pcm.size)
        .setTransferMode(AudioTrack.MODE_STATIC)
        .build()
    try {
        val samples = ShortArray(sample.pcm.size / PCM_BYTES_PER_FRAME)
        ByteBuffer.wrap(sample.pcm).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(samples)
        check(track.write(samples, 0, samples.size) == samples.size)
        track.play()
        withTimeoutOrNull(sample.durationMs + AUDIO_PLAYBACK_GRACE_MS) {
            while (track.playbackHeadPosition < samples.size) delay(AUDIO_POLL_MS)
            true
        } ?: false
    } finally {
        track.release()
    }
}
