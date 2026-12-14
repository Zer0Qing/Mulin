package io.zer0.muse.channel

import kotlinx.serialization.Serializable

@Serializable
data class ChannelMessageAnchor(
    val messageId: String,
    val deliveryEventId: String = "",
    val senderId: String = "",
    val platformTimeMillis: Long? = null,
    val expiresAtMillis: Long? = null,
    val topicId: String = "",
    val replyToId: String = "",
)

internal object ChannelReplyWindow {
    private const val MINUTE = 60_000L
    private const val MAX_FUTURE_SKEW = MINUTE
    private const val UNTIMED_REPLY_WINDOW = 2 * MINUTE
    private const val QQ_C2C_TEXT = 60 * MINUTE
    private const val QQ_GROUP_CONSERVATIVE_TEXT = 5 * MINUTE

    fun deadline(inbound: ChannelInbox.Inbound): Long {
        return when (inbound.platform) {
            ChannelPlatform.QQ.name -> {
                val anchor = inbound.anchor ?: return inbound.timestamp
                val platformTime = anchor.platformTimeMillis?.takeIf {
                    it > 0 && it <= inbound.timestamp + MAX_FUTURE_SKEW
                }
                val window = if (inbound.isGroup || inbound.from.startsWith("group:")) QQ_GROUP_CONSERVATIVE_TEXT else QQ_C2C_TEXT
                platformTime?.coerceAtMost(inbound.timestamp)?.plus(window)
                    ?: (inbound.timestamp + UNTIMED_REPLY_WINDOW)
            }
            ChannelPlatform.DINGTALK.name -> inbound.anchor?.expiresAtMillis ?: inbound.timestamp
            else -> inbound.anchor?.expiresAtMillis ?: Long.MAX_VALUE
        }
    }

    fun expired(inbound: ChannelInbox.Inbound, nowMillis: Long): Boolean = nowMillis >= deadline(inbound)
}
