package io.zer0.muse.data.plugin

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import java.io.File

internal data class ToolPkgMediaItem(val source: String, val file: File, val title: String?, val artist: String?)

internal data class ToolPkgMediaQueue(
    val items: List<ToolPkgMediaItem>,
    val index: Int,
    val position: Long,
    val loop: Boolean,
    val volume: Float,
) {
    companion object {
        private val audioExtensions = setOf("wav", "mp3", "m4a", "aac", "flac", "ogg", "opus")

        fun parse(options: JsonObject, files: ToolPkgFiles, queue: Boolean): ToolPkgMediaQueue {
            val items = if (queue) {
                options.onlyDeviceFields("items", "startIndex", "startPositionMs", "loop", "volume")
                requireNotNull(options["items"] as? JsonArray) { "Expected a playback queue" }
            } else {
                options.onlyDeviceFields("source", "sourceType", "title", "artist", "startPositionMs", "loop", "volume")
                listOf(JsonObject(options - setOf("startPositionMs", "loop", "volume")))
            }
            require(items.size in 1..16) { "Use a queue of 1 to 16 audio files" }
            val media = items.map { entry ->
                val item = requireNotNull(entry as? JsonObject) { "Invalid playback item" }
                item.onlyDeviceFields("source", "sourceType", "title", "artist")
                require(item.deviceString("sourceType") == "path") { "Import audio into the package and use sourceType path" }
                val source = requireNotNull(item.deviceString("source")) { "Audio path required" }
                val file = files.mediaInput(source)
                require(file.extension.lowercase() in audioExtensions) { "Unsupported audio file format" }
                ToolPkgMediaItem(source, file, item.label("title"), item.label("artist"))
            }
            val loop = if ("loop" in options) {
                requireNotNull((options["loop"] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull) { "Invalid loop" }
            } else {
                false
            }
            return ToolPkgMediaQueue(
                media,
                options.milliseconds("startIndex", media.lastIndex.toLong()).toInt(),
                options.milliseconds("startPositionMs"),
                loop,
                options.mediaVolume(),
            )
        }

        private fun JsonObject.label(key: String) = deviceString(key)?.also {
            require(it.length <= 120 && it.none(Char::isISOControl)) { "Invalid audio metadata" }
        }
    }
}

internal fun JsonObject.milliseconds(key: String, max: Long = 86_400_000): Long {
    val raw = deviceNumber(key) ?: return 0
    return requireNotNull(raw.toLongOrNull()?.takeIf { it in 0..max }) { "Invalid $key" }
}

internal fun JsonObject.mediaVolume(): Float {
    val raw = deviceNumber("volume") ?: return 1f
    return requireNotNull(raw.toDoubleOrNull()?.takeIf { it in 0.0..1.0 }?.toFloat()) { "Volume must be between 0 and 1" }
}
