package io.zer0.muse.data.`import`

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

internal enum class RikkaHubArchiveKind { SETTINGS_ONLY, HISTORY_PRESENT, INVALID }

internal fun recognizeRikkaHubArchive(paths: List<String>, settingsPath: String): RikkaHubArchiveKind {
    val roots = paths.filter { it.substringAfterLast('/') == "settings.json" }
    if (roots.singleOrNull() != settingsPath) return RikkaHubArchiveKind.INVALID
    val database = settingsPath.removeSuffix("settings.json") + "rikka_hub.db"
    val history = paths.filter {
        it.substringAfterLast('/') in setOf("rikka_hub.db", "rikka_hub.db-wal", "rikka_hub.db-shm")
    }
    if (history.isEmpty()) return RikkaHubArchiveKind.SETTINGS_ONLY
    if (history.distinct().size != history.size || database !in history ||
        history.any { it != database && it != "$database-wal" && it != "$database-shm" }
    ) {
        return RikkaHubArchiveKind.INVALID
    }
    return RikkaHubArchiveKind.HISTORY_PRESENT
}

internal sealed interface RikkaHubConfiguration {
    data object Unrecognized : RikkaHubConfiguration
    data object Empty : RikkaHubConfiguration
    data object Malformed : RikkaHubConfiguration
    data class Ready(val providers: JsonArray?, val assistants: JsonArray?) : RikkaHubConfiguration {
        val kinds: Set<ImportConfigurationKind> = setOfNotNull(
            ImportConfigurationKind.Provider.takeIf { providers.orEmpty().isNotEmpty() },
            ImportConfigurationKind.Assistant.takeIf { assistants.orEmpty().isNotEmpty() },
        )
    }
}

internal fun validateRikkaHubConfiguration(root: JsonObject): RikkaHubConfiguration {
    val sections = listOfNotNull(root["providers"], root["assistants"])
    if (sections.isEmpty()) return RikkaHubConfiguration.Unrecognized
    if (sections.any { it !is JsonArray || it.any { record -> record !is JsonObject } }) {
        return RikkaHubConfiguration.Malformed
    }
    val providers = root["providers"] as? JsonArray
    val assistants = root["assistants"] as? JsonArray
    if (providers.orEmpty().isEmpty() && assistants.orEmpty().isEmpty()) return RikkaHubConfiguration.Empty
    val recognizedProvider = providers.orEmpty().filterIsInstance<JsonObject>().any(::isRikkaHubProviderRecord)
    val recognizedAssistant = assistants.orEmpty().filterIsInstance<JsonObject>().any(::isRikkaHubAssistantRecord)
    return if (recognizedProvider || recognizedAssistant) {
        RikkaHubConfiguration.Ready(providers?.withoutEmptyObjects(), assistants?.withoutEmptyObjects())
    } else {
        RikkaHubConfiguration.Unrecognized
    }
}

private fun JsonArray.withoutEmptyObjects(): JsonArray =
    JsonArray(filterNot { it is JsonObject && it.isEmpty() })

internal fun RikkaHubConfiguration.Ready.isStandaloneRikkaHubSettings(root: JsonObject): Boolean {
    if (root["settings"] is JsonObject || "indexedDB" in root || "database" in root || "localStorage" in root) return false
    if (assistants.orEmpty().filterIsInstance<JsonObject>().none(::isRikkaHubAssistantRecord)) return false
    val providerObjects = providers.orEmpty().filterIsInstance<JsonObject>()
    return providerObjects.any { it.text("type") in rikkaHubProviderTypes } && providerObjects.none { provider ->
        provider.hasText("apiHost") || provider.hasText("endpoint") ||
            (!provider.hasText("apiKey") && provider.hasText("key")) ||
            (provider["models"] as? JsonArray).orEmpty().any { model ->
                model is JsonPrimitive || model is JsonObject && model.hasText("id")
            }
    }
}

private fun isRikkaHubAssistantRecord(assistant: JsonObject): Boolean =
    assistant.hasText("id") || assistant.hasText("name") || assistant.hasText("systemPrompt")

internal fun isRikkaHubProviderRecord(provider: JsonObject): Boolean {
    val type = provider.text("type")
    return if (type == null) {
        provider.hasText("baseUrl") || provider["models"] is JsonArray
    } else {
        type in rikkaHubProviderTypes
    }
}

private val rikkaHubProviderTypes = setOf("openai", "google", "claude", "chatgpt", "grok")

private fun JsonObject.hasText(key: String): Boolean = text(key) != null

private fun JsonObject.text(key: String): String? =
    (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.takeIf { it.isNotBlank() }
