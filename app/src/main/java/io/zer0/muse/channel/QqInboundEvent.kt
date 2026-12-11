package io.zer0.muse.channel

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.time.OffsetDateTime

internal data class QqInboundEvent(
    val source: ChannelInbox.Source,
    val text: String,
    val media: ChannelInbox.Media,
)

internal val qqConversationEvents = setOf("C2C_MESSAGE_CREATE", "GROUP_AT_MESSAGE_CREATE")

internal fun parseQqInbound(frame: JsonObject, config: ChannelConfig): QqInboundEvent? {
    val type = frame.text("t")
    if (type !in qqConversationEvents) return null
    val data = frame["d"] as? JsonObject ?: return null
    val author = data["author"] as? JsonObject
    val messageId = data.text("id")
    val group = type == "GROUP_AT_MESSAGE_CREATE"
    val sender = author?.text(if (group) "member_openid" else "user_openid").orEmpty()
    val target = if (group) data.text("group_openid") else sender
    if (messageId.isBlank() || target.isBlank()) return null

    val attachment = (data["attachments"] as? JsonArray)?.firstOrNull() as? JsonObject
    val contentType = attachment?.text("content_type").orEmpty()
    val kind = when {
        contentType.startsWith("image/") -> "image"
        contentType.startsWith("video/") -> "video"
        contentType == "voice" -> "voice"
        contentType.isNotBlank() -> "file"
        else -> ""
    }
    val text = data.text("content").trim().ifBlank {
        when (kind) {
            "image" -> "[图片]"
            "video" -> "[视频]"
            "voice" -> attachment?.text("asr_refer_text").orEmpty().ifBlank { "[语音]" }
            "file" -> "[附件]"
            else -> ""
        }
    }
    if (text.isBlank()) return null
    return QqInboundEvent(
        source = ChannelInbox.Source(
            platform = ChannelPlatform.QQ.name,
            from = if (group) "group:$target" else target,
            channelId = config.id,
            eventId = messageId,
            replyRouteId = config.replyRouteId,
            replyPolicyVersion = config.replyPolicyVersion,
            isGroup = group,
            isMentioned = group,
            anchor = ChannelMessageAnchor(
                messageId = messageId,
                deliveryEventId = frame.text("id").ifBlank { frame.text("event_id") },
                senderId = sender,
                platformTimeMillis = data.text("timestamp").takeIf(String::isNotBlank)?.let { platformTime ->
                    runCatching { OffsetDateTime.parse(platformTime).toInstant().toEpochMilli() }.getOrNull()
                },
            ),
        ),
        text = text,
        media = ChannelInbox.Media(kind = kind, qqImageUrl = ChannelImageFetcher.qqImageUrl(attachment).orEmpty()),
    )
}

private fun JsonObject.text(name: String): String = (get(name) as? JsonPrimitive)?.contentOrNull.orEmpty()
