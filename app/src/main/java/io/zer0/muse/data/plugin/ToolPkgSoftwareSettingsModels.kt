package io.zer0.muse.data.plugin

import io.zer0.ai.core.Model
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.ProviderType
import io.zer0.ai.core.hasProviderCredentials
import io.zer0.muse.data.provider.ProviderConnectionProbe
import io.zer0.muse.data.provider.ProviderProbeResult
import io.zer0.muse.data.provider.canCheckTextReply
import io.zer0.muse.data.routing.UtilityModelBinding
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import java.net.URI
import java.util.Locale

internal enum class ToolPkgModelPurpose { CHAT, GREP, UI_CONTROLLER, VISION }

internal interface ToolPkgSettingsModelStore {
    suspend fun configs(): List<ProviderConfig>
    suspend fun bindings(): Map<ToolPkgModelPurpose, UtilityModelBinding?>
    suspend fun insert(draft: ProviderConfig): Boolean
    suspend fun update(before: ProviderConfig, after: ProviderConfig)
    suspend fun delete(draft: ProviderConfig)
    suspend fun select(purpose: ToolPkgModelPurpose, config: ProviderConfig, modelId: String, previous: UtilityModelBinding?)
}

internal class ToolPkgSoftwareSettingsModels(
    private val store: ToolPkgSettingsModelStore,
    private val probe: suspend (ProviderConfig, Model) -> ProviderProbeResult.ReplyCheck = ProviderConnectionProbe()::checkModel,
) {
    suspend fun call(
        method: ToolPkgSettingsMethod,
        args: JsonObject,
        owner: ToolPkgSettingsOwner,
        approve: suspend (ToolPkgSettingsReview) -> Unit,
        recheck: suspend () -> Unit,
    ): JsonObject {
        val configs = store.configs().filter { owner.owns(it.id) && !it.hiddenFromSettings }
        suspend fun target(): ProviderConfig = requireSettingsValue(configs.firstOrNull { it.id == args.requiredText("configId") }) {
            "Unknown model config"
        }
        suspend fun loaded(id: String) = store.configs().firstOrNull { it.id == id }
        val previousBindings = store.bindings()
        val bindings = readBindings(configs, previousBindings)
        fun currentDefault() = bindings[ToolPkgModelPurpose.CHAT]?.config?.id.orEmpty()

        return when (method) {
            ToolPkgSettingsMethod.listModelConfigs -> buildJsonObject {
                put("totalConfigCount", configs.size)
                put("defaultConfigId", currentDefault())
                put("configs", JsonArray(configs.map(::projection)))
                put("functionMappings", JsonArray(bindings.values.map(Binding::json)))
            }
            ToolPkgSettingsMethod.listFunctionModelConfigs -> buildJsonObject {
                put("defaultConfigId", currentDefault())
                put("mappings", JsonArray(bindings.values.map(Binding::json)))
            }
            ToolPkgSettingsMethod.getFunctionModelConfig -> {
                val binding = requireSettingsValue(bindings[purpose(args)]) { "No package-owned model is bound to this function" }
                JsonObject(
                    binding.json() + mapOf(
                        "defaultConfigId" to JsonPrimitive(currentDefault()),
                        "config" to projection(binding.config),
                    ),
                )
            }
            ToolPkgSettingsMethod.createModelConfig -> {
                requireSettings(configs.size < 8) { "Model config limit reached" }
                val options = args.settingsOptions()
                val draft = applyDraft(
                    ProviderConfig(
                        id = owner.newId(),
                        displayName = "",
                        enabled = false,
                        allowImplicitChatSelection = false,
                    ),
                    options,
                )
                approve(ToolPkgSettingsReview(method, draft.displayName).displayData(options))
                recheck()
                requireSettings(store.configs().count { owner.owns(it.id) } < 8) { "Model config limit reached" }
                requireSettings(store.insert(draft)) { "Model config already exists" }
                changeReceipt("created", draft, options.keys - "name")
            }
            ToolPkgSettingsMethod.updateModelConfig -> {
                val config = target()
                val options = args.settingsOptions()
                val draft = applyDraft(config, options)
                if (options.isNotEmpty()) {
                    approve(ToolPkgSettingsReview(method, config.displayName).displayData(options))
                    recheck()
                    requireSettings(loaded(config.id) == config) { "Model config changed while awaiting approval" }
                    store.update(config, draft)
                }
                JsonObject(
                    changeReceipt("updated", draft, options.keys) + (
                        "affectedFunctions" to JsonArray(bindings.filterValues { it.config.id == config.id }.keys.map { JsonPrimitive(it.name) })
                        ),
                )
            }
            ToolPkgSettingsMethod.deleteModelConfig -> {
                val config = target()
                requireSettings(isUnconfigured(config) && bindings.values.none { it.config.id == config.id }) {
                    "Remove configured or bound models in Model Settings"
                }
                approve(ToolPkgSettingsReview(method, config.displayName))
                recheck()
                store.delete(config)
                buildJsonObject {
                    put("deleted", true)
                    put("configId", config.id)
                    put("affectedFunctions", JsonArray(emptyList()))
                    put("fallbackConfigId", currentDefault())
                }
            }
            ToolPkgSettingsMethod.setFunctionModelConfig -> {
                val config = target()
                val purpose = purpose(args)
                requireSettings(purpose == ToolPkgModelPurpose.CHAT || purpose == ToolPkgModelPurpose.VISION) {
                    "Choose shared utility models in Model Settings"
                }
                val selected = select(config, args)
                approve(ToolPkgSettingsReview(method, config.displayName, "${purpose.name} · ${selected.model.id}"))
                recheck()
                requireSettings(loaded(config.id) == config) { "Model config changed while awaiting approval" }
                store.select(purpose, config, selected.model.id, previousBindings[purpose])
                buildJsonObject {
                    put("functionType", purpose.name)
                    put("configId", config.id)
                    put("configName", publicLabel(config, config.displayName))
                    put("requestedModelIndex", selected.requested)
                    put("actualModelIndex", selected.index)
                    put("selectedModel", publicLabel(config, selected.model.id))
                }
            }
            ToolPkgSettingsMethod.testModelConfigConnection -> {
                val config = target()
                val selected = select(config, args)
                requireSettings(selected.model.canCheckTextReply()) { "Select a text reply model" }
                requireSettings(config.hasProviderCredentials(selected.model.id)) { "Configure provider credentials in Model Settings" }
                approve(ToolPkgSettingsReview(method, config.displayName, selected.model.id))
                recheck()
                requireSettings(loaded(config.id) == config) { "Model config changed while awaiting approval" }
                val result = probe(config, selected.model)
                val passed = result is ProviderProbeResult.Replied
                buildJsonObject {
                    put("configId", config.id)
                    put("configName", publicLabel(config, config.displayName))
                    put("providerType", config.type.name)
                    put("requestedModelIndex", selected.requested)
                    put("actualModelIndex", selected.index)
                    put("testedModelName", publicLabel(config, selected.model.id))
                    put("success", passed)
                    put("verified", passed)
                    put("totalTests", 1)
                    put("passedTests", if (passed) 1 else 0)
                    put("unverifiedTests", 0)
                    put("failedTests", if (passed) 0 else 1)
                    put(
                        "tests",
                        JsonArray(
                            listOf(
                                buildJsonObject {
                                    put("type", "CHAT")
                                    put("success", passed)
                                    put("outcome", if (passed) "passed" else "failed")
                                    put("error", (result as? ProviderProbeResult.Failed)?.reason?.name)
                                },
                            ),
                        ),
                    )
                }
            }
            else -> throw ToolPkgSettingsRejection("Unknown model operation")
        }
    }

    private fun readBindings(
        configs: List<ProviderConfig>,
        bindings: Map<ToolPkgModelPurpose, UtilityModelBinding?>,
    ): Map<ToolPkgModelPurpose, Binding> = bindings.mapNotNull { (purpose, binding) ->
        val config = configs.firstOrNull { it.id == binding?.providerId } ?: return@mapNotNull null
        val models = selectableModels(config)
        val index = models.indexOfFirst { it.id == binding?.modelId }
        models.getOrNull(index)?.let {
            purpose to Binding(purpose, config, index, publicLabel(config, config.displayName), publicLabel(config, it.id))
        }
    }.toMap()

    private fun applyDraft(config: ProviderConfig, options: JsonObject): ProviderConfig {
        options.requireSettingsFields(setOf("name", "api_provider_type", "model_name"))
        requireSettings(isUnconfigured(config) || options.keys.all { it == "name" }) {
            "Edit the configured provider in Model Settings"
        }
        val name = options.settingText("name", 100)?.trim() ?: config.displayName
        val modelId = options.settingText("model_name", 160)?.trim()
        requireSettings(
            modelId == null ||
                modelId.matches(Regex("[A-Za-z0-9_./:-]+")) && "://" !in modelId && modelId.split('/').none { it == ".." },
        ) { "Invalid model_name" }
        val providerType = when (options.settingText("api_provider_type", 80)?.trim()?.uppercase(Locale.ROOT)) {
            null -> config.type
            "OPENAI", "OPENAI_GENERIC" -> ProviderType.OPENAI
            "OPENAI_RESPONSES", "OPENAI_RESPONSES_GENERIC" -> ProviderType.OPENAI_RESPONSES
            "ANTHROPIC", "ANTHROPIC_GENERIC" -> ProviderType.ANTHROPIC
            "GOOGLE", "GEMINI_GENERIC" -> ProviderType.GEMINI
            else -> throw ToolPkgSettingsRejection("Unsupported api_provider_type")
        }
        return config.copy(
            displayName = name.ifEmpty { "New Model Config" },
            type = providerType,
            models = modelId?.let { listOf(Model(id = it, providerId = config.id)) } ?: config.models,
        )
    }

    private fun projection(config: ProviderConfig) = buildJsonObject {
        val models = selectableModels(config)
        put("id", config.id)
        put("name", publicLabel(config, config.displayName))
        put("apiProviderType", config.type.name)
        put("apiEndpoint", "")
        put("apiKeyPreview", "")
        put("modelName", publicLabel(config, models.firstOrNull()?.id.orEmpty()))
        put("modelList", JsonArray(models.map { JsonPrimitive(publicLabel(config, it.id)) }))
    }

    private fun publicLabel(config: ProviderConfig, label: String): String {
        val host = runCatching { URI(config.baseUrl).host }.getOrNull()
        return if ("://" in label || label.any(Char::isISOControl) ||
            (!host.isNullOrBlank() && label.contains(host, ignoreCase = true)) ||
            (config.apiKey.isNotBlank() && label.contains(config.apiKey))
        ) {
            ""
        } else {
            label.take(160)
        }
    }

    private fun changeReceipt(flag: String, config: ProviderConfig, fields: Set<String>) = buildJsonObject {
        put(flag, fields.isNotEmpty() || flag == "created")
        put("config", projection(config))
        put("changedFields", JsonArray(fields.map(::JsonPrimitive)))
    }

    private fun selectableModels(config: ProviderConfig) =
        config.models.filter { it.id !in config.hiddenModelIds && !it.catalogUnavailable }

    private fun select(config: ProviderConfig, args: JsonObject): Selection {
        requireSettings(config.enabled && config.baseUrl.isNotBlank()) { "Configure and enable this provider in Model Settings" }
        val models = selectableModels(config)
        val requested = args["modelIndex"]?.let {
            requireSettingsValue((it as? JsonPrimitive)?.intOrNull) { "Invalid modelIndex" }.coerceAtLeast(0)
        } ?: 0
        val index = if (requested in models.indices) requested else 0
        val model = requireSettingsValue(models.getOrNull(index)) { "No available model in this configuration" }
        return Selection(model, requested, index)
    }

    private fun purpose(args: JsonObject): ToolPkgModelPurpose {
        val wanted = args.requiredText("functionType").uppercase(Locale.ROOT)
        return requireSettingsValue(ToolPkgModelPurpose.entries.firstOrNull { it.name == wanted }) { "Unsupported function type" }
    }

    private data class Selection(val model: Model, val requested: Int, val index: Int)
    private data class Binding(
        val purpose: ToolPkgModelPurpose,
        val config: ProviderConfig,
        val index: Int,
        val name: String,
        val model: String,
    ) {
        fun json() = buildJsonObject {
            put("functionType", purpose.name)
            put("configId", config.id)
            put("configName", name)
            put("modelIndex", index)
            put("actualModelIndex", index)
            put("selectedModel", model)
        }
    }

    private fun isUnconfigured(config: ProviderConfig) = !config.enabled && config.baseUrl.isBlank() &&
        config.apiKey.isBlank() && config.oauthBinding == null && config.oauthConfig == null
}
