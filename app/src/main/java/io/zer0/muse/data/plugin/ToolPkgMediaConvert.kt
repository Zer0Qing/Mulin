package io.zer0.muse.data.plugin

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Build
import android.os.SystemClock
import androidx.annotation.RequiresApi
import io.zer0.common.Logger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer

internal object ToolPkgMediaConvert {
    fun info(): JsonObject = buildJsonObject {
        put("engine", "android")
        put("ffmpegAvailable", false)
        put("command", "")
        put("returnCode", 0)
        put("output", "Android media conversion: PCM WAV to 16-bit WAV. Android 9+ also supports compatible track remux to MP4 or M4A.")
        put("duration", 0)
        put("videoStreams", buildJsonArray {})
        put("audioStreams", buildJsonArray {})
    }

    suspend fun convert(access: ToolPkgDeviceAccess, files: ToolPkgFiles, params: JsonObject): JsonObject {
        params.onlyDeviceFields("op", "inputPath", "outputPath", "options")
        val inputPath = requireNotNull(params.deviceString("inputPath"))
        val outputPath = requireNotNull(params.deviceString("outputPath"))
        val options = ToolPkgMediaConvertOptions.parse(
            if ("options" in params) {
                requireNotNull(
                    params["options"] as? JsonObject,
                ) { "Expected conversion options" }
            } else {
                JsonObject(emptyMap())
            },
        )
        return withContext(Dispatchers.IO) {
            try {
                convertFile(files, inputPath, outputPath, options, checkCurrent = access::recheck)
            } catch (failure: IOException) {
                Logger.w("ToolPkgMedia", "Media file operation failed (${failure.javaClass.simpleName})")
                error("Could not read or publish the private media file")
            }
        }
    }

    internal suspend fun convertFile(
        files: ToolPkgFiles,
        inputPath: String,
        outputPath: String,
        options: ToolPkgMediaConvertOptions,
        now: () -> Long = SystemClock::elapsedRealtime,
        checkCurrent: suspend () -> Unit,
    ): JsonObject = withTimeout(18_000) {
        checkCurrent()
        val input = files.mediaInput(inputPath)
        val output = files.mediaOutput(outputPath)
        val extension = output.extension.lowercase()
        require(extension in setOf("wav", "mp4", "m4a")) { "Use WAV, MP4 or M4A output" }
        require(options.bitrate == null) { "FFmpeg is unavailable. Android conversion cannot change bitrate." }
        val started = now()
        val temporary = File.createTempFile(".media-", ".part", output.parentFile)
        try {
            val streams = if (extension == "wav") {
                require(options.video == null && options.resolution == null && options.audio in setOf(null, "pcm", "wav")) {
                    "Use PCM WAV input and WAV or PCM output without video options"
                }
                val normalized = ToolPkgMediaWave.normalize(input, temporary, checkCurrent)
                listOf(Stream(0, "audio", "pcm", normalized.rate.toString(), normalized.channels))
            } else {
                check(
                    Build.VERSION.SDK_INT >= 28,
                ) { "MP4 and M4A conversion requires Android 9 or later. PCM WAV conversion is available." }
                remux(input, temporary, extension, options, checkCurrent)
            }
            check(temporary.length() in 1..ToolPkgFiles.MEDIA_LIMIT) { "Converted file is empty or exceeds 32 MiB" }
            files.publishMedia(temporary, outputPath, checkCurrent)
            buildJsonObject {
                put("engine", "android")
                put("command", "")
                put("returnCode", 0)
                put("output", "Converted package media to $extension")
                put("outputPath", outputPath)
                put("duration", now() - started)
                put("videoStreams", buildJsonArray { streams.filter { it.type == "video" }.forEach { add(it.json()) } })
                put("audioStreams", buildJsonArray { streams.filter { it.type == "audio" }.forEach { add(it.json()) } })
            }
        } finally {
            if (temporary.exists() && !temporary.delete()) Logger.w("ToolPkgMedia", "Could not remove conversion staging file")
        }
    }

    private data class Stream(val index: Int, val type: String, val codec: String, val rate: String?, val channels: Int?) {
        fun json() = buildJsonObject {
            put("index", index)
            put("type", type)
            put("codec", codec)
            rate?.let { put(if (type == "audio") "sampleRate" else "frameRate", it) }
            channels?.let { put("channels", it) }
        }
    }

    private data class Track(val id: Int, val format: MediaFormat, val stream: Stream)

    @RequiresApi(28)
    private suspend fun remux(
        input: File,
        output: File,
        extension: String,
        options: ToolPkgMediaConvertOptions,
        checkCurrent: suspend () -> Unit,
    ): List<Stream> {
        val extractor = MediaExtractor()
        try {
            input.inputStream().use { source -> extractor.setDataSource(source.fd) }
            val tracks = selectTracks(extractor, extension, options)
            RandomAccessFile(output, "rw").use { sink ->
                val muxer = MediaMuxer(sink.fd, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                try {
                    val target = tracks.associate { track ->
                        extractor.selectTrack(track.id)
                        track.id to muxer.addTrack(track.format)
                    }
                    val rotation = tracks.firstOrNull { it.stream.type == "video" }?.format?.intValue(MediaFormat.KEY_ROTATION)
                    if (rotation in setOf(0, 90, 180, 270)) muxer.setOrientationHint(requireNotNull(rotation))
                    muxer.start()
                    copySamples(extractor, muxer, target, checkCurrent)
                    muxer.stop()
                } finally {
                    muxer.release()
                }
            }
            return tracks.map(Track::stream)
        } finally {
            extractor.release()
        }
    }

    private fun selectTracks(extractor: MediaExtractor, extension: String, options: ToolPkgMediaConvertOptions): List<Track> {
        require(extractor.trackCount in 1..16) { "Unsupported media track count" }
        val formats = (0 until extractor.trackCount).associateWith(extractor::getTrackFormat)
        val chosen = formats.entries.filter { (_, format) ->
            val mime = format.getString(MediaFormat.KEY_MIME).orEmpty()
            mime.startsWith("audio/") || (extension == "mp4" && mime.startsWith("video/"))
        }
        require(
            chosen.isNotEmpty() && chosen.count { it.value.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true } <= 1 &&
                chosen.count { it.value.getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true } <= 1,
        ) {
            "Use media with at most one audio track and one video track"
        }
        val tracks = chosen.mapIndexed { index, (id, format) ->
            val codec = when (format.getString(MediaFormat.KEY_MIME)) {
                MediaFormat.MIMETYPE_VIDEO_AVC -> "h264"
                MediaFormat.MIMETYPE_VIDEO_HEVC -> "hevc"
                MediaFormat.MIMETYPE_AUDIO_AAC -> "aac"
                else -> error("Android remux requires H.264 or HEVC video and AAC audio. Use an external converter to re-encode.")
            }
            val stream = if (codec == "aac") {
                require(options.audio == null || options.audio == codec) { "Android remux cannot re-encode audio" }
                Stream(
                    index,
                    "audio",
                    codec,
                    format.intValue(MediaFormat.KEY_SAMPLE_RATE)?.toString(),
                    format.intValue(MediaFormat.KEY_CHANNEL_COUNT),
                )
            } else {
                require(options.video == null || options.video == codec) { "Android remux cannot re-encode video" }
                require(
                    options.resolution == null || options.resolution ==
                        (format.intValue(MediaFormat.KEY_WIDTH) to format.intValue(MediaFormat.KEY_HEIGHT)),
                ) { "Android remux cannot resize video" }
                Stream(index, "video", codec, format.intValue(MediaFormat.KEY_FRAME_RATE)?.toString(), null)
            }
            Track(id, format, stream)
        }
        require((options.video == null && options.resolution == null) || tracks.any { it.stream.type == "video" }) { "No video track" }
        require(options.audio == null || tracks.any { it.stream.type == "audio" }) { "No audio track" }
        return tracks
    }

    private fun MediaFormat.intValue(key: String): Int? = if (containsKey(key)) getInteger(key) else null

    internal fun muxerSampleFlags(extractorFlags: Int): Int = when (extractorFlags) {
        0 -> 0
        MediaExtractor.SAMPLE_FLAG_SYNC -> MediaCodec.BUFFER_FLAG_KEY_FRAME
        // Remux only writes complete, unencrypted samples.
        else -> throw IllegalArgumentException("Unsupported or oversized media sample")
    }

    @RequiresApi(28)
    private suspend fun copySamples(
        extractor: MediaExtractor,
        muxer: MediaMuxer,
        target: Map<Int, Int>,
        checkCurrent: suspend () -> Unit,
    ) {
        val buffer = ByteBuffer.allocate(4 * 1024 * 1024)
        val info = MediaCodec.BufferInfo()
        var bytes = 0L
        var samples = 0
        val written = mutableSetOf<Int>()
        while (extractor.sampleTrackIndex >= 0) {
            if (samples++ % 64 == 0) checkCurrent()
            val sampleSize = extractor.sampleSize
            val time = extractor.sampleTime
            require(sampleSize in 1..buffer.capacity().toLong() && time in 0..600_000_000 && samples <= 120_000) {
                "Unsupported or oversized media sample"
            }
            val flags = muxerSampleFlags(extractor.sampleFlags)
            bytes += sampleSize
            require(bytes <= ToolPkgFiles.MEDIA_LIMIT) { "Media exceeds 32 MiB" }
            buffer.clear()
            check(extractor.readSampleData(buffer, 0).toLong() == sampleSize) { "Truncated media sample" }
            info.set(0, sampleSize.toInt(), time, flags)
            val track = extractor.sampleTrackIndex
            muxer.writeSampleData(target.getValue(track), buffer, info)
            written += track
            extractor.advance()
        }
        check(written == target.keys) { "One or more selected media tracks are empty" }
    }
}
