package io.zer0.muse.data.groupchat

import io.zer0.common.AppJson
import io.zer0.common.Logger
import kotlinx.serialization.Serializable

/** Text-only group turns have no file attachments, so the message payload can describe their display layout. */
@Serializable
internal data class GroupUserBubbleLayout(val groupTextLengths: List<Int>) {
    fun encode(): String = AppJson.encodeToString(serializer(), this)

    fun bodies(body: String): List<String> {
        if (groupTextLengths.size < 2) return emptyList()
        var start = 0
        val pieces = groupTextLengths.mapIndexed { index, length ->
            if (length <= 0 || length > body.length - start) return emptyList()
            val end = start + length
            val part = body.substring(start, end)
            start = if (index < groupTextLengths.lastIndex) {
                if (!body.startsWith("\n\n", end)) return emptyList()
                end + 2
            } else {
                end
            }
            part
        }
        return pieces.takeIf { start == body.length }.orEmpty()
    }

    companion object {
        fun isLayout(payload: String): Boolean = payload.trimStart().startsWith("{\"groupTextLengths\":")

        fun decode(payload: String): GroupUserBubbleLayout? {
            if (!isLayout(payload)) return null
            return runCatching { AppJson.decodeFromString(serializer(), payload) }
                .onFailure { Logger.w("GroupUserBubbleLayout", "Could not restore group bubble layout", it) }
                .getOrNull()
        }
    }
}
