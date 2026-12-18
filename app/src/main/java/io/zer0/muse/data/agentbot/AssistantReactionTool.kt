package io.zer0.muse.data.agentbot

import io.zer0.ai.core.ChatStopReason
import io.zer0.ai.core.ToolDefinition
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.UUID

internal object AssistantReactionTool {
    const val NAME = "react_message"
    private val emojis = listOf("👌", "👍", "❤️", "👀", "🤔", "🎉", "😊", "🤗", "🙌", "👏", "😂", "😮", "😢", "✅", "✨")

    val turnDefinition = ToolDefinition(
        name = NAME,
        description = "Optionally add one emoji reaction to the user message. Use this at most once. " +
            "Answer questions and requests in your visible reply, even when you react. " +
            "A brief reply is fine. Use only a reaction when the user asks for an emoji-only response or allows silence.",
        parametersJsonSchema = buildJsonObject {
            put("type", "object")
            put(
                "properties",
                buildJsonObject {
                    put(
                        "emoji",
                        buildJsonObject {
                            put("type", "string")
                            put("enum", buildJsonArray { emojis.forEach { add(JsonPrimitive(it)) } })
                        },
                    )
                },
            )
            put("required", buildJsonArray { add(JsonPrimitive("emoji")) })
        }.toString(),
    )

    fun parse(arguments: String): String? {
        if (arguments.length > 128) return null
        val value = try {
            Json.parseToJsonElement(arguments) as? JsonObject
        } catch (e: SerializationException) {
            return null // Invalid model arguments are ignored without affecting the reply.
        }
        if (value == null || value.keys != setOf("emoji")) return null
        val emoji = (value["emoji"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        return emojis.firstOrNull { it.removeSuffix("\uFE0F") == emoji?.removeSuffix("\uFE0F") }
    }

    fun acceptsFinish(reason: String?): Boolean = ChatStopReason.isNormalCompletion(reason) || ChatStopReason.isToolCallStop(reason)
}

/** The request owns all target fields. The model supplies only the emoji. */
internal data class AssistantReaction(
    val messageId: String,
    val contentHash: String,
    val assistantId: String,
    val emoji: String,
) {
    fun toAnnotation(scopeId: String) = BotAnnotationEntity(
        id = UUID.nameUUIDFromBytes("reaction:$scopeId:$messageId:$assistantId".encodeToByteArray()).toString(),
        botId = assistantId,
        originSessionId = scopeId,
        targetMessageId = messageId,
        targetContentHash = contentHash,
        kind = AnnotationKind.REACTION,
        assetRef = emoji,
        createdAt = System.currentTimeMillis(),
    )
}

internal fun groupReactionScope(chatId: String) = "group:$chatId"

internal fun List<BotAnnotationEntity>.visibleAssistantReactions(content: String): List<BotAnnotationEntity> {
    if (isEmpty()) return emptyList()
    val hash = BotAnnotationService.hashOf(content)
    return filter {
        it.actorType == BotAnnotationEntity.ACTOR_BOT && it.kind == AnnotationKind.REACTION &&
            it.status == AnnotationStatus.ACTIVE && it.assetRef.isNotBlank() && it.targetContentHash == hash
    }.distinctBy { it.botId }
}
