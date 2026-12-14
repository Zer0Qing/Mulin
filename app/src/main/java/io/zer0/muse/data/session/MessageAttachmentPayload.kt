package io.zer0.muse.data.session

import io.zer0.ai.core.AttachmentRef
import io.zer0.ai.core.UserBubblePart
import io.zer0.common.AppJson
import io.zer0.common.Logger
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer

/** The two lists share one payload so the display ranges always refer to the stored attachments. */
@Serializable
internal data class MessageAttachmentPayload(
    val attachments: List<AttachmentRef> = emptyList(),
    val userBubbles: List<UserBubblePart> = emptyList(),
) {
    fun encode(): String = if (userBubbles.isEmpty()) {
        AppJson.encodeToString(attachmentListSerializer, attachments)
    } else {
        AppJson.encodeToString(serializer(), this)
    }

    companion object {
        private val attachmentListSerializer = ListSerializer(AttachmentRef.serializer())

        fun decode(raw: String): MessageAttachmentPayload {
            if (raw.isBlank() || raw == "[]") return MessageAttachmentPayload()
            return runCatching {
                if (raw.trimStart().startsWith("[")) {
                    MessageAttachmentPayload(AppJson.decodeFromString(attachmentListSerializer, raw))
                } else {
                    AppJson.decodeFromString(serializer(), raw)
                }
            }.getOrElse { error ->
                Logger.w("MessageAttachmentPayload", "Could not restore message attachments", error)
                MessageAttachmentPayload()
            }
        }
    }
}
