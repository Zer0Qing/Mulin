package io.zer0.muse.data.assistant

import android.icu.text.BreakIterator
import io.zer0.ai.core.UIMessage
import io.zer0.common.AppJson
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.util.Locale

internal data class AssistantTextChange(val field: AssistantTextField, val expected: String, val draft: String)

internal enum class AssistantTextField {
    NAME,
    AVATAR,
    SUMMARY,
    TOP_P,
    MAX_TOKENS,
    PERSONA,
    THINKING,
    SYSTEM_PROMPT,
    MESSAGE_TEMPLATE,
    PRESET_MESSAGES,
    HEADERS,
    BODY,
    TAGS,
    ;

    fun stored(assistant: AssistantEntity): String = when (this) {
        NAME -> assistant.name
        AVATAR -> assistant.avatarEmoji
        SUMMARY -> assistant.summary
        TOP_P -> assistant.topP?.toString().orEmpty()
        MAX_TOKENS -> assistant.maxTokens?.toString().orEmpty()
        PERSONA -> assistant.personaDefinition
        THINKING -> assistant.thinkingChain
        SYSTEM_PROMPT -> assistant.systemPrompt
        MESSAGE_TEMPLATE -> assistant.messageTemplate
        PRESET_MESSAGES -> assistant.presetMessagesJson
        HEADERS -> assistant.customHeadersJson
        BODY -> assistant.customBodiesJson
        TAGS -> assistant.tagsJson
    }

    fun forEditor(stored: String): String = when (this) {
        TAGS -> if (stored.isBlank()) {
            ""
        } else {
            runCatching {
                AppJson.decodeFromString(ListSerializer(String.serializer()), stored).joinToString(", ")
            }.getOrDefault(stored)
        }
        else -> stored
    }

    fun normalize(draft: String): String? = when (this) {
        NAME -> draft.takeIf(String::isNotBlank)
        AVATAR -> firstGrapheme(draft.trim())
        TOP_P -> if (draft.isBlank()) {
            ""
        } else {
            draft.trim().replace(',', '.').toFloatOrNull()
                ?.takeIf { it in 0f..1f }?.toString()
        }
        MAX_TOKENS -> if (draft.isBlank()) "" else draft.trim().toIntOrNull()?.takeIf { it > 0 }?.toString()
        PRESET_MESSAGES -> draft.takeIf { runCatching { decodePresetMessages(it) }.isSuccess }
        HEADERS -> draft.takeIf {
            it.isBlank() || parseObject(it)?.values?.all { value ->
                value is JsonPrimitive && value.isString
            } == true
        }
        BODY -> draft.takeIf { it.isBlank() || parseObject(it) != null }
        TAGS -> AppJson.encodeToString(
            ListSerializer(String.serializer()),
            draft.split(',', '，').map(String::trim).filter(String::isNotEmpty),
        )
        SUMMARY, PERSONA, THINKING, SYSTEM_PROMPT, MESSAGE_TEMPLATE -> draft
    }

    fun withValue(assistant: AssistantEntity, normalized: String): AssistantEntity = when (this) {
        NAME -> assistant.copy(name = normalized)
        AVATAR -> assistant.copy(avatarEmoji = normalized)
        SUMMARY -> assistant.copy(summary = normalized)
        TOP_P -> assistant.copy(topP = normalized.toFloatOrNull())
        MAX_TOKENS -> assistant.copy(maxTokens = normalized.toIntOrNull())
        PERSONA -> assistant.copy(personaDefinition = normalized)
        THINKING -> assistant.copy(thinkingChain = normalized)
        SYSTEM_PROMPT -> assistant.copy(systemPrompt = normalized)
        MESSAGE_TEMPLATE -> assistant.copy(messageTemplate = normalized)
        PRESET_MESSAGES -> assistant.copy(presetMessagesJson = normalized)
        HEADERS -> assistant.copy(customHeadersJson = normalized)
        BODY -> assistant.copy(customBodiesJson = normalized)
        TAGS -> assistant.copy(tagsJson = normalized)
    }
}

private fun parseObject(text: String): JsonObject? = runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull()

private fun firstGrapheme(text: String): String {
    if (text.isEmpty()) return text
    val iterator = BreakIterator.getCharacterInstance(Locale.ROOT)
    iterator.setText(text)
    return text.take(iterator.next())
}

internal fun decodePresetMessages(text: String): List<UIMessage> {
    if (text.isBlank()) return emptyList()
    val array = AppJson.parseToJsonElement(text) as? JsonArray ?: throw IllegalArgumentException("Expected a message array")
    val normalized = JsonArray(
        array.map { entry ->
            val message = entry as? JsonObject ?: return@map entry
            val role = (message["role"] as? JsonPrimitive)?.takeIf { it.isString } ?: return@map message
            JsonObject(message + ("role" to JsonPrimitive(role.content.uppercase(Locale.ROOT))))
        },
    )
    return AppJson.decodeFromJsonElement(ListSerializer(UIMessage.serializer()), normalized)
}
