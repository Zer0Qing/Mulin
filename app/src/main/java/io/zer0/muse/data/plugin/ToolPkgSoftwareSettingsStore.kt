package io.zer0.muse.data.plugin

import android.content.Context
import io.zer0.ai.core.ProviderConfig
import io.zer0.common.Hashing
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.routing.UtilityModelBinding
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive

internal class ToolPkgSoftwareSettingsStore(
    context: Context,
    private val assistants: AssistantRepository,
    private val settings: SettingsRepository,
) : ToolPkgSettingsCardStore {
    private val reviewed = context.getSharedPreferences("toolpkg_reviewed_cards", Context.MODE_PRIVATE)
    private val mutations = Mutex()

    override suspend fun list() = assistants.getAll().filter(::matchesReview)
    override suspend fun find(id: String) = assistants.getById(id)?.takeIf(::matchesReview)
    override suspend fun activeId() = settings.getDefaultAssistantId()
    override suspend fun defaultCard() = assistants.getById("default")?.takeIf { it.enabled }

    override suspend fun insert(card: AssistantEntity, authorize: suspend () -> Unit) {
        mutations.withLock {
            assistants.insertToolPkgCard(card, authorize)
            recordReview(card)
        }
    }

    override suspend fun replace(before: AssistantEntity, after: AssistantEntity, authorize: suspend () -> Unit) {
        mutations.withLock {
            requireSettings(matchesReview(before)) { "Character card changed while awaiting approval" }
            assistants.replaceToolPkgCard(before, after, authorize)
            recordReview(after)
        }
    }

    override suspend fun delete(card: AssistantEntity, authorize: suspend () -> Unit) {
        mutations.withLock {
            requireSettings(matchesReview(card)) { "Character card changed while awaiting approval" }
            assistants.deleteUnusedToolPkgCard(card, authorize)
            reviewed.edit().remove(card.id).apply()
        }
    }

    override suspend fun select(expected: String, target: AssistantEntity, authorize: suspend () -> Unit) =
        assistants.selectToolPkgCard(expected, target, authorize)

    private fun matchesReview(card: AssistantEntity): Boolean =
        card.id.startsWith("tp-") && reviewed.getString(card.id, null) == fingerprint(card)

    private suspend fun recordReview(card: AssistantEntity) {
        // A card without a matching digest stays editable in the app and unavailable to plugins.
        checkToolPkgSettingsCommit()
        requireSettings(reviewed.edit().putString(card.id, fingerprint(card)).commit()) {
            "Character card saved without a plugin readback receipt"
        }
    }

    private fun fingerprint(card: AssistantEntity): String = Hashing.sha256Hex(
        JsonArray(
            listOf(
                card.name,
                card.summary,
                card.personaDefinition,
                card.messageTemplate,
                card.systemPrompt,
                card.tagsJson,
            ).map(::JsonPrimitive),
        ).toString(),
    )
}

internal class ToolPkgSoftwareSettingsModelStore(private val settings: SettingsRepository) : ToolPkgSettingsModelStore {
    override suspend fun configs() = settings.providersFlow.first()
    override suspend fun bindings() = settings.toolPkgModelBindings()
    override suspend fun insert(draft: ProviderConfig) = settings.importProviderIfAbsent(draft)
    override suspend fun update(before: ProviderConfig, after: ProviderConfig) =
        settings.saveProviderAndDefault(after, modelId = null, expected = before)
    override suspend fun delete(draft: ProviderConfig) = settings.deleteToolPkgProviderDraft(draft)
    override suspend fun select(purpose: ToolPkgModelPurpose, config: ProviderConfig, modelId: String, previous: UtilityModelBinding?) =
        settings.selectToolPkgModel(purpose, config, modelId, previous)
}
