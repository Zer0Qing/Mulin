package io.zer0.muse.data.plugin

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal class ToolPkgChatChunks(
    private val chatId: String,
    private val message: String,
    private val waifu: Boolean,
    private val emit: suspend (JsonObject) -> Unit,
) {
    private var index = 0
    private var received = 0
    private val buffer = StringBuilder()

    suspend fun start() = emit(event("start"))

    suspend fun add(delta: String) {
        buffer.append(delta)
        // Each progress read shares the invocation's existing bridge budget.
        if (index < 4 && !buffer.last().isHighSurrogate()) finish()
    }

    suspend fun finish() {
        if (buffer.isEmpty()) return
        val chunk = buffer.toString()
        buffer.clear()
        received += chunk.length
        emit(event("chunk", chunk, index++))
    }

    private fun event(type: String, chunk: String? = null, chunkIndex: Int = 0) = buildJsonObject {
        put("type", type)
        put("chatId", chatId)
        put("message", message)
        put("waifu", waifu)
        if (chunk != null) {
            put("chunk", chunk)
            put("chunkIndex", chunkIndex)
            put("receivedChars", received)
        }
    }
}
