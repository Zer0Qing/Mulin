package io.zer0.muse.data.plugin

import io.zer0.common.AppJson
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.CharacterCardImporter
import io.zer0.muse.data.assistant.SillyTavernCardV2
import io.zer0.muse.data.assistant.parseStringListSafe
import io.zer0.muse.data.assistant.serializeStringListSafe
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.security.MessageDigest
import java.util.UUID

internal class ToolPkgSettingsOwner(val packageId: String, contentIdentity: String, spaceId: String) {
    private val prefix = "tp-" + MessageDigest.getInstance("SHA-256")
        .digest(JsonArray(listOf(packageId, contentIdentity, spaceId).map(::JsonPrimitive)).toString().toByteArray())
        .take(12).joinToString("") { "%02x".format(it) } + "-"

    fun newId(): String = prefix + UUID.randomUUID()
    fun owns(id: String): Boolean = id.startsWith(prefix) && id.length == prefix.length + 36
}

internal interface ToolPkgSettingsCardStore {
    suspend fun list(): List<AssistantEntity>
    suspend fun find(id: String): AssistantEntity?
    suspend fun defaultCard(): AssistantEntity?
    suspend fun activeId(): String
    suspend fun insert(card: AssistantEntity, authorize: suspend () -> Unit)
    suspend fun replace(before: AssistantEntity, after: AssistantEntity, authorize: suspend () -> Unit)
    suspend fun delete(card: AssistantEntity, authorize: suspend () -> Unit)
    suspend fun select(expected: String, target: AssistantEntity, authorize: suspend () -> Unit)
}

internal class ToolPkgSoftwareSettingsCards(private val store: ToolPkgSettingsCardStore) {
    suspend fun call(
        method: ToolPkgSettingsMethod,
        args: JsonObject,
        owner: ToolPkgSettingsOwner,
        approve: suspend (ToolPkgSettingsReview) -> Unit,
        authorize: suspend () -> Unit,
    ): JsonObject {
        suspend fun target(): AssistantEntity {
            val id = args.requiredText("characterCardId")
            requireSettings(owner.owns(id)) { "Unknown character card" }
            return requireSettingsValue(store.find(id)) { "Unknown character card" }
        }
        suspend fun active() = store.activeId().takeIf(owner::owns)
        return when (method) {
            ToolPkgSettingsMethod.listCharacterCards -> {
                val cards = store.list().filter { owner.owns(it.id) }
                requireSettings(cards.size <= MAX_CARDS) { "Character card limit exceeded" }
                buildJsonObject {
                    put("totalCount", cards.size)
                    put("activeCharacterCardId", active())
                    put("cards", JsonArray(cards.map(::projection)))
                }
            }
            ToolPkgSettingsMethod.getCharacterCard -> {
                val card = target()
                receipt(card, active())
            }
            ToolPkgSettingsMethod.exportCharacterCardToTavernJson -> {
                val card = target()
                val tavern = SillyTavernCardV2.fromAssistantEntity(card.copy(avatarEmoji = "", id = ""))
                val safe = tavern.copy(
                    data = tavern.data.copy(
                        description = card.summary,
                        personality = card.personaDefinition,
                        postHistoryInstructions = "",
                    ),
                )
                buildJsonObject {
                    put("characterCardId", card.id)
                    put("tavernJson", AppJson.encodeToString(SillyTavernCardV2.serializer(), safe))
                }
            }
            ToolPkgSettingsMethod.createCharacterCard, ToolPkgSettingsMethod.importCharacterCardFromTavernJson -> {
                requireSettings(store.list().count { owner.owns(it.id) } < MAX_CARDS) { "Character card limit reached" }
                val importing = method == ToolPkgSettingsMethod.importCharacterCardFromTavernJson
                val options = args.settingsOptions()
                val fresh = AssistantEntity(
                    id = owner.newId(),
                    name = "",
                    memoryEnabled = false,
                    enablePinnedInjection = false,
                    enableRecentChatsReference = false,
                )
                val card = if (importing) importCard(fresh, args.requiredText("tavernJson", 65_536)) else edit(fresh, options)
                approve(ToolPkgSettingsReview(method, card.name, reviewContent(card)))
                store.insert(card) {
                    authorize()
                    requireSettings(store.list().count { owner.owns(it.id) } < MAX_CARDS) { "Character card limit reached" }
                }
                receipt(card, active(), if (importing) "imported" else "created", options.keys.takeUnless { importing })
            }
            ToolPkgSettingsMethod.updateCharacterCard -> {
                val before = target()
                val options = args.settingsOptions()
                requireSettings(options.isNotEmpty()) { "Supply at least one character card field" }
                val updated = edit(before, options)
                approve(ToolPkgSettingsReview(method, before.name).displayData(options))
                store.replace(before, updated, authorize)
                receipt(updated, active(), "updated", options.keys)
            }
            ToolPkgSettingsMethod.deleteCharacterCard -> {
                val card = target()
                approve(ToolPkgSettingsReview(method, card.name))
                store.delete(card, authorize)
                buildJsonObject {
                    put("deleted", true)
                    put("characterCardId", card.id)
                    put("activeCharacterCardId", active())
                }
            }
            ToolPkgSettingsMethod.setActiveCharacterCard -> {
                val card = target()
                val expected = store.activeId()
                approve(ToolPkgSettingsReview(method, card.name))
                store.select(expected, card, authorize)
                buildJsonObject { put("activeCharacterCardId", card.id) }
            }
            ToolPkgSettingsMethod.clearActiveCharacterCard -> {
                val current = active()
                if (current != null) {
                    val fallback = requireSettingsValue(store.defaultCard()) {
                        "Choose another assistant in Settings before clearing this selection"
                    }
                    approve(ToolPkgSettingsReview(method, fallback.name))
                    store.select(current, fallback, authorize)
                }
                buildJsonObject { put("activeCharacterCardId", JsonNull) }
            }
            else -> throw ToolPkgSettingsRejection("Unknown character card operation")
        }
    }

    private fun importCard(fresh: AssistantEntity, raw: String): AssistantEntity {
        val card = try {
            CharacterCardImporter.parseCardJson(raw)
        } catch (error: IllegalArgumentException) {
            throw ToolPkgSettingsRejection("Invalid Tavern JSON", error)
        }
        val converted = card.toAssistantEntity()
        return edit(
            fresh,
            buildJsonObject {
                put("name", card.data.name)
                put("description", card.data.description)
                put("character_setting", card.data.personality)
                put("opening_statement", converted.messageTemplate)
                put("advanced_custom_prompt", converted.systemPrompt)
                put("attached_tag_ids", JsonArray(card.data.tags.map(::JsonPrimitive)))
            },
        )
    }

    private fun edit(card: AssistantEntity, options: JsonObject): AssistantEntity {
        options.requireSettingsFields(EDITABLE)
        val tags = options["attached_tag_ids"]?.let { supplied ->
            val array = if (supplied is JsonPrimitive && supplied.isString) {
                requireSettings(supplied.content.length <= 8192) { "Invalid attached_tag_ids" }
                try {
                    AppJson.parseToJsonElement(supplied.content) as? JsonArray
                } catch (error: IllegalArgumentException) {
                    throw ToolPkgSettingsRejection("Invalid attached_tag_ids", error)
                }
            } else {
                supplied as? JsonArray
            }
            requireSettings(array != null && array.size <= 64) { "Invalid attached_tag_ids" }
            array.map {
                requireSettings(it is JsonPrimitive && it.isString && it.content.length <= 96) { "Invalid attached_tag_ids" }
                it.content.trim()
            }.filter(String::isNotEmpty).distinct()
        }
        return card.copy(
            name = (options.settingText("name", 100) ?: card.name).trim().also {
                requireSettings(it.isNotEmpty()) { "name is required" }
            },
            summary = options.settingText("description", 2048) ?: card.summary,
            personaDefinition = options.settingText("character_setting", 4096) ?: card.personaDefinition,
            messageTemplate = options.settingText("opening_statement", 2048) ?: card.messageTemplate,
            systemPrompt = options.settingText("advanced_custom_prompt", 4096) ?: card.systemPrompt,
            tagsJson = tags?.let(::serializeStringListSafe) ?: card.tagsJson,
            updatedAt = System.currentTimeMillis(),
        )
    }

    private fun projection(card: AssistantEntity): JsonObject = buildJsonObject {
        put("id", card.id)
        put("name", card.name)
        put("description", card.summary)
        put("characterSetting", card.personaDefinition)
        put("openingStatement", card.messageTemplate)
        put("advancedCustomPrompt", card.systemPrompt)
        put("attachedTagIds", JsonArray(parseStringListSafe(card.tagsJson).map(::JsonPrimitive)))
        put("isDefault", false)
        put("createdAt", card.createdAt)
        put("updatedAt", card.updatedAt)
    }

    private fun receipt(card: AssistantEntity, active: String?, flag: String? = null, fields: Set<String>? = null): JsonObject =
        buildJsonObject {
            flag?.let { put(it, true) }
            put("card", projection(card))
            put("activeCharacterCardId", active)
            fields?.let { put("changedFields", JsonArray(it.map(::JsonPrimitive))) }
        }

    private fun reviewContent(card: AssistantEntity): String = listOf(
        card.summary,
        card.personaDefinition,
        card.messageTemplate,
        card.systemPrompt,
        parseStringListSafe(card.tagsJson).joinToString(", "),
    ).filter(String::isNotBlank).joinToString("\n\n")

    private companion object {
        const val MAX_CARDS = 8
        val EDITABLE = setOf("name", "description", "character_setting", "opening_statement", "advanced_custom_prompt", "attached_tag_ids")
    }
}
