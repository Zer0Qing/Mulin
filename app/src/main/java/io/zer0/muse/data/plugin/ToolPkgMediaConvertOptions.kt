package io.zer0.muse.data.plugin

import kotlinx.serialization.json.JsonObject

internal data class ToolPkgMediaConvertOptions(
    val video: String?,
    val audio: String?,
    val resolution: Pair<Int, Int>?,
    val bitrate: Int?,
) {
    companion object {
        private val dimensions = Regex("([1-9][0-9]{0,3})x([1-9][0-9]{0,3})")
        private val rate = Regex("([1-9][0-9]{0,4})([kM])")
        private val videoCodecs = setOf("h264", "hevc", "vp8", "vp9", "av1", "libx265", "libvpx", "libaom", "mpeg4", "mjpeg", "prores")
        private val audioCodecs = setOf("aac", "mp3", "opus", "vorbis", "flac", "pcm", "wav", "ac3", "eac3")

        fun parse(params: JsonObject): ToolPkgMediaConvertOptions {
            params.onlyDeviceFields("video_codec", "audio_codec", "resolution", "bitrate")
            val video = params.deviceString("video_codec")?.also { require(it in videoCodecs) { "Invalid video codec" } }
            val audio = params.deviceString("audio_codec")?.also { require(it in audioCodecs) { "Invalid audio codec" } }
            val size = params.deviceString("resolution")?.let {
                val match = requireNotNull(dimensions.matchEntire(it)) { "Invalid resolution" }
                val (width, height) = match.destructured
                (width.toInt() to height.toInt()).also { (w, h) ->
                    require(w <= 7680 && h <= 4320) { "Resolution exceeds the supported limit" }
                }
            }
            val bitrate = params.deviceString("bitrate")?.let {
                val match = requireNotNull(rate.matchEntire(it)) { "Use a bitrate such as 1000k or 2M" }
                val (count, unit) = match.destructured
                val bps = count.toLong() * if (unit == "k") 1_000 else 1_000_000
                require(bps <= 80_000_000) { "Bitrate exceeds the supported limit" }
                bps.toInt()
            }
            return ToolPkgMediaConvertOptions(video, audio, size, bitrate)
        }
    }
}
