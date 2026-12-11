package io.zer0.muse.channel

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

private const val TOPIC_SEPARATOR = "#topic:"

internal fun telegramDestination(chatId: Long, threadId: Long?): String =
    if (threadId != null && threadId > 0L) "$chatId$TOPIC_SEPARATOR$threadId" else chatId.toString()

internal fun telegramChatId(destination: String): String = destination.substringBefore(TOPIC_SEPARATOR)

internal fun telegramTopicId(destination: String): Long? =
    destination.substringAfter(TOPIC_SEPARATOR, "").toLongOrNull()?.takeIf { it > 0L }

internal fun telegramBotMentioned(text: String, entities: JsonArray?, botHandle: String, botId: String): Boolean =
    entities?.any { value ->
        val entity = value as? JsonObject ?: return@any false
        when (entity.field("type")) {
            "mention", "bot_command" -> {
                val offset = entity.field("offset").toIntOrNull() ?: return@any false
                val length = entity.field("length").toIntOrNull() ?: return@any false
                if (offset !in text.indices || length !in 1..(text.length - offset)) return@any false
                val token = text.substring(offset, offset + length)
                val handle = botHandle.removePrefix("@")
                handle.isNotBlank() && token.substringAfter('@', "").equals(handle, ignoreCase = true)
            }
            "text_mention" -> botId.isNotBlank() && (entity["user"] as? JsonObject)?.field("id") == botId
            else -> false
        }
    } == true

internal data class TelegramInboundAttachment(val kind: String, val fileId: String, val name: String, val placeholder: String)

internal fun telegramInboundAttachment(message: JsonObject): TelegramInboundAttachment? {
    val field = listOf("document", "video", "voice", "audio").firstOrNull { message[it] is JsonObject } ?: return null
    val file = message[field] as? JsonObject ?: return null
    val id = file.field("file_id").takeIf(String::isNotBlank) ?: return null
    return when (field) {
        "video" -> TelegramInboundAttachment("video", id, file.field("file_name").ifBlank { "video.mp4" }, "[视频]")
        "voice" -> TelegramInboundAttachment("voice", id, "voice.ogg", "[语音]")
        "audio" -> TelegramInboundAttachment("audio", id, file.field("file_name").ifBlank { "audio" }, "[音频]")
        else -> TelegramInboundAttachment("file", id, file.field("file_name"), "[附件]")
    }
}

private fun JsonObject.field(key: String): String = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
