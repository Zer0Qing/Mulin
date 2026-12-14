package io.zer0.muse.asr.local

import android.content.ContentResolver
import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.SystemClock
import kotlinx.coroutines.ensureActive
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.coroutines.coroutineContext
import kotlin.math.roundToInt

internal class RecordingAudioDecoder {
    suspend fun read(
        context: Context,
        uri: Uri,
        onPcm: ((ShortArray, Int) -> Unit)? = null,
        onSegment: suspend (RecordingPcmSegment) -> Unit,
        onProgress: suspend (processedMs: Long, durationMs: Long?) -> Unit,
    ) {
        require(uri.scheme == ContentResolver.SCHEME_CONTENT || uri.scheme == ContentResolver.SCHEME_FILE)
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(context, uri, null)
            val track = (0 until extractor.trackCount).firstOrNull { index ->
                extractor.getTrackFormat(index).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: error("The file contains no audio track")
            extractor.selectTrack(track)
            val format = extractor.getTrackFormat(track)
            val mime = checkNotNull(format.getString(MediaFormat.KEY_MIME))
            val duration = if (format.containsKey(MediaFormat.KEY_DURATION)) {
                (format.getLong(MediaFormat.KEY_DURATION) / 1000).takeIf { it > 0L }
            } else {
                null
            }
            val timeline = DecoderTimeline(onSegment, onPcm) { processedUs -> onProgress(processedUs / 1000, duration) }
            if (mime == MediaFormat.MIMETYPE_AUDIO_RAW) {
                readRaw(extractor, PcmFormat.from(format), timeline)
            } else {
                format.setInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                readCompressed(extractor, format, mime, timeline)
            }
            timeline.finish()
        } finally {
            extractor.release()
        }
    }

    private suspend fun readRaw(extractor: MediaExtractor, pcm: PcmFormat, timeline: DecoderTimeline) {
        val buffer = ByteBuffer.allocateDirect(RAW_BUFFER_BYTES)
        while (true) {
            coroutineContext.ensureActive()
            buffer.clear()
            val length = extractor.readSampleData(buffer, 0)
            if (length < 0) break
            buffer.position(0)
            buffer.limit(length)
            timeline.accept(extractor.sampleTime.coerceAtLeast(0), pcm, buffer)
            if (!extractor.advance()) break
        }
    }

    private suspend fun readCompressed(extractor: MediaExtractor, format: MediaFormat, mime: String, timeline: DecoderTimeline) {
        val codec = MediaCodec.createDecoderByType(mime)
        try {
            codec.configure(format, null, null, 0)
            codec.start()
            val info = MediaCodec.BufferInfo()
            var outputFormat: PcmFormat? = null
            var inputEnded = false
            var lastActivity = SystemClock.elapsedRealtime()
            while (true) {
                coroutineContext.ensureActive()
                if (!inputEnded) {
                    val input = codec.dequeueInputBuffer(IO_TIMEOUT_US)
                    if (input >= 0) {
                        inputEnded = writeInput(extractor, codec, input)
                        lastActivity = SystemClock.elapsedRealtime()
                    }
                }
                when (val output = codec.dequeueOutputBuffer(info, IO_TIMEOUT_US)) {
                    MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        outputFormat = PcmFormat.from(codec.outputFormat)
                        lastActivity = SystemClock.elapsedRealtime()
                    }
                    MediaCodec.INFO_TRY_AGAIN_LATER -> {
                        check(SystemClock.elapsedRealtime() - lastActivity < IDLE_TIMEOUT_MS) { "Audio decoder stopped producing samples" }
                    }
                    else -> if (output >= 0) {
                        val timestamp = info.presentationTimeUs.coerceAtLeast(0)
                        val eos = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                        val pcm = outputFormat ?: PcmFormat.from(codec.getOutputFormat(output))
                        val samples = try {
                            if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                                val bytes = checkNotNull(codec.getOutputBuffer(output))
                                bytes.position(info.offset)
                                bytes.limit(info.offset + info.size)
                                pcm.toMono(bytes)
                            } else {
                                null
                            }
                        } finally {
                            codec.releaseOutputBuffer(output, false)
                        }
                        if (samples != null) timeline.accept(timestamp, pcm, samples)
                        lastActivity = SystemClock.elapsedRealtime()
                        if (eos) break
                    }
                }
            }
        } finally {
            codec.release()
        }
    }

    private fun writeInput(extractor: MediaExtractor, codec: MediaCodec, index: Int): Boolean {
        val buffer = checkNotNull(codec.getInputBuffer(index))
        buffer.clear()
        val length = extractor.readSampleData(buffer, 0)
        if (length < 0) {
            codec.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            return true
        }
        val sampleFlags = extractor.sampleFlags
        require(sampleFlags and MediaExtractor.SAMPLE_FLAG_ENCRYPTED == 0)
        val codecFlags = if (sampleFlags and MediaExtractor.SAMPLE_FLAG_PARTIAL_FRAME != 0) {
            MediaCodec.BUFFER_FLAG_PARTIAL_FRAME
        } else {
            0
        }
        codec.queueInputBuffer(index, 0, length, extractor.sampleTime.coerceAtLeast(0), codecFlags)
        extractor.advance()
        return false
    }

    private companion object {
        const val IO_TIMEOUT_US = 10_000L
        const val IDLE_TIMEOUT_MS = 25_000L
        const val RAW_BUFFER_BYTES = 1_048_576
    }
}

private class DecoderTimeline(
    private val onSegment: suspend (RecordingPcmSegment) -> Unit,
    private val onPcm: ((ShortArray, Int) -> Unit)?,
    private val onProgress: suspend (Long) -> Unit,
) {
    private var current: RecordingSpeechSegments? = null
    private var previousRate = 0
    private var reportedUs = -1_000_000L

    suspend fun accept(timestamp: Long, format: PcmFormat, bytes: ByteBuffer) = accept(timestamp, format, format.toMono(bytes))

    suspend fun accept(timestamp: Long, format: PcmFormat, samples: ShortArray) {
        if (samples.isEmpty()) return
        if (onPcm != null) {
            onPcm(samples, format.rate)
            return
        }
        val previous = current
        val end = previous?.nextSampleUs ?: 0L
        val segmenter = if (previous == null || previousRate != format.rate || timestamp > end + 120_000L) {
            previous?.finish(onSegment)
            RecordingSpeechSegments(format.rate, maxOf(timestamp, end)).also {
                current = it
                previousRate = format.rate
            }
        } else {
            previous
        }
        segmenter.push(samples, onSegment)
        val processed = segmenter.nextSampleUs
        if (processed - reportedUs >= 1_000_000L) {
            reportedUs = processed
            onProgress(processed)
        }
    }

    suspend fun finish() {
        val segmenter = current ?: return
        segmenter.finish(onSegment)
        onProgress(segmenter.nextSampleUs)
    }
}

private data class PcmFormat(val rate: Int, val channels: Int, val encoding: Int) {
    private val sampleBytes = when (encoding) {
        AudioFormat.ENCODING_PCM_8BIT -> 1
        AudioFormat.ENCODING_PCM_16BIT -> 2
        AudioFormat.ENCODING_PCM_FLOAT -> 4
        else -> error("Unsupported decoder PCM encoding")
    }

    init {
        require(rate in 8_000..192_000 && channels in 1..8)
    }

    fun toMono(bytes: ByteBuffer): ShortArray {
        bytes.order(ByteOrder.nativeOrder())
        return ShortArray(bytes.remaining() / (channels * sampleBytes)) {
            var sum = 0
            repeat(channels) {
                sum += when (encoding) {
                    AudioFormat.ENCODING_PCM_8BIT -> ((bytes.get().toInt() and 0xFF) - 128) shl 8
                    AudioFormat.ENCODING_PCM_FLOAT -> (
                        bytes.float.takeIf(Float::isFinite)
                            ?.coerceIn(-1f, 1f)?.times(Short.MAX_VALUE) ?: 0f
                        ).roundToInt()
                    else -> bytes.short.toInt()
                }
            }
            (sum / channels).toShort()
        }
    }

    companion object {
        fun from(format: MediaFormat): PcmFormat = PcmFormat(
            format.getInteger(MediaFormat.KEY_SAMPLE_RATE),
            format.getInteger(MediaFormat.KEY_CHANNEL_COUNT),
            if (format.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                format.getInteger(MediaFormat.KEY_PCM_ENCODING)
            } else {
                AudioFormat.ENCODING_PCM_16BIT
            },
        )
    }
}
