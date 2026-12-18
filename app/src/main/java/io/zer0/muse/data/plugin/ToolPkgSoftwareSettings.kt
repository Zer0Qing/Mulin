package io.zer0.muse.data.plugin

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.contracts.ExperimentalContracts
import kotlin.contracts.contract

internal enum class ToolPkgSettingsMethod(val capability: String) {
    readEnvironmentVariable(SETTINGS_READ), writeEnvironmentVariable(SETTINGS_WRITE),
    listSandboxPackages(SETTINGS_READ), setSandboxPackageEnabled(SETTINGS_WRITE),
    executeSandboxScriptDirect(BLOCKED), restartMcpWithLogs(SETTINGS_TEST),
    getSpeechServicesConfig(SETTINGS_READ), setSpeechServicesConfig(SETTINGS_WRITE), testTtsPlayback(SETTINGS_TEST),
    listModelConfigs(SETTINGS_READ), createModelConfig(SETTINGS_WRITE), updateModelConfig(SETTINGS_WRITE), deleteModelConfig(SETTINGS_WRITE),
    listFunctionModelConfigs(SETTINGS_READ), getFunctionModelConfig(SETTINGS_READ), setFunctionModelConfig(SETTINGS_WRITE),
    testModelConfigConnection(SETTINGS_TEST),
    listCharacterCards(SETTINGS_READ), getCharacterCard(SETTINGS_READ), createCharacterCard(SETTINGS_WRITE), updateCharacterCard(SETTINGS_WRITE),
    deleteCharacterCard(SETTINGS_WRITE), setActiveCharacterCard(SETTINGS_WRITE), clearActiveCharacterCard(SETTINGS_WRITE),
    importCharacterCardFromTavernJson(SETTINGS_WRITE), exportCharacterCardToTavernJson(SETTINGS_READ);

    internal companion object {
        fun parse(params: JsonObject): ToolPkgSettingsMethod =
            entries.firstOrNull { it.name == params.string("method") }
                ?: throw ToolPkgSettingsRejection("Unknown SoftwareSettings method")

        fun discover(program: String): Set<String> =
            if (!Regex("""\bSoftwareSettings\b""").containsMatchIn(program)) emptySet()
            else entries.asSequence().filter { it.capability != BLOCKED }
                .filter { Regex("""\b${it.name}\b""").containsMatchIn(program) }
                .map { it.capability }.toSet()
    }
}

internal const val SETTINGS_READ = "toolpkg.settings.read"
internal const val SETTINGS_WRITE = "toolpkg.settings.write"
internal const val SETTINGS_TEST = "toolpkg.settings.test"
private const val BLOCKED = ""

internal class ToolPkgSoftwareSettings(
    private val cards: ToolPkgSoftwareSettingsCards,
    private val speech: ToolPkgSoftwareSettingsSpeech,
    private val models: ToolPkgSoftwareSettingsModels,
    private val manager: PluginManager,
    private val mcp: ToolPkgSoftwareSettingsMcp,
) {
    suspend fun call(
        method: ToolPkgSettingsMethod,
        args: JsonObject,
        owner: ToolPkgSettingsOwner,
        plugin: PluginManager.VerifiedPlugin,
        approve: suspend (ToolPkgSettingsReview) -> Int?,
        recheck: suspend () -> Unit,
    ): JsonObject {
        recheck()
        val approveChange: suspend (ToolPkgSettingsReview) -> Unit = { approve(it) }
        return when (method) {
            ToolPkgSettingsMethod.readEnvironmentVariable, ToolPkgSettingsMethod.writeEnvironmentVariable ->
                environment(plugin, method, args, approveChange, recheck)
            ToolPkgSettingsMethod.listCharacterCards, ToolPkgSettingsMethod.getCharacterCard,
            ToolPkgSettingsMethod.createCharacterCard, ToolPkgSettingsMethod.updateCharacterCard,
            ToolPkgSettingsMethod.deleteCharacterCard, ToolPkgSettingsMethod.setActiveCharacterCard,
            ToolPkgSettingsMethod.clearActiveCharacterCard, ToolPkgSettingsMethod.importCharacterCardFromTavernJson,
            ToolPkgSettingsMethod.exportCharacterCardToTavernJson -> cards.call(method, args, owner, approveChange, recheck)

            ToolPkgSettingsMethod.getSpeechServicesConfig, ToolPkgSettingsMethod.setSpeechServicesConfig,
            ToolPkgSettingsMethod.testTtsPlayback -> speech.call(method, args, approveChange, recheck)

            ToolPkgSettingsMethod.listModelConfigs, ToolPkgSettingsMethod.createModelConfig,
            ToolPkgSettingsMethod.updateModelConfig, ToolPkgSettingsMethod.deleteModelConfig,
            ToolPkgSettingsMethod.listFunctionModelConfigs, ToolPkgSettingsMethod.getFunctionModelConfig,
            ToolPkgSettingsMethod.setFunctionModelConfig, ToolPkgSettingsMethod.testModelConfigConnection ->
                models.call(method, args, owner, approveChange, recheck)

            ToolPkgSettingsMethod.listSandboxPackages -> ToolPkgSoftwareSettingsPackages(ToolPkgSignedSubpackageStore(manager, plugin)).list()
            ToolPkgSettingsMethod.setSandboxPackageEnabled ->
                ToolPkgSoftwareSettingsPackages(ToolPkgSignedSubpackageStore(manager, plugin)).setEnabled(args, approveChange, recheck)

            ToolPkgSettingsMethod.executeSandboxScriptDirect ->
                throw ToolPkgSettingsRejection("Package scripts must be exported as declared tools in the signed archive")
            ToolPkgSettingsMethod.restartMcpWithLogs -> mcp.call(args, approve, recheck)
        }
    }

    private suspend fun environment(
        plugin: PluginManager.VerifiedPlugin,
        method: ToolPkgSettingsMethod,
        args: JsonObject,
        approve: suspend (ToolPkgSettingsReview) -> Unit,
        recheck: suspend () -> Unit,
    ): JsonObject {
        val key = args.requiredText("key", 64)
        val previous = manager.toolPkgSettingsEnvironmentValue(plugin, key)
        val writing = method == ToolPkgSettingsMethod.writeEnvironmentVariable
        val requested = if (writing) args.settingText("value").orEmpty() else ""
        val stored = if (writing) requested.trim().takeIf(String::isNotEmpty) else previous
        if (writing) {
            // 审批摘要只说明状态变化，不携带环境变量原值。
            approve(ToolPkgSettingsReview(method, key, environmentTransitionSummary(previous, stored)))
            manager.setToolPkgEnvironment(plugin, buildJsonObject { put(key, stored) }) {
                recheck()
                requireSettings(manager.toolPkgSettingsEnvironmentValue(plugin, key) == previous) {
                    "Environment setting changed while awaiting approval"
                }
            }
        }
        return environmentReceipt(key, stored, writing)
    }
}

internal fun environmentTransitionSummary(previous: String?, stored: String?): String = when {
    stored == null && previous == null -> "未设置（不变）"
    stored == null -> "已设置 → 已清除"
    previous == null -> "未设置 → 已设置"
    stored == previous -> "已设置（不变）"
    else -> "已设置 → 已更新"
}

/**
 * 写入回执不返回 value 或 requestedValue，避免把环境变量原值回传给模型、日志或界面。
 * 保留 key/name/exists/cleared/success/updated 这些不含原值的状态字段，供既有调用方判断结果。
 */
internal fun environmentReceipt(key: String, stored: String?, writing: Boolean): JsonObject = buildJsonObject {
    put("key", key)
    if (!writing) {
        put("value", stored)
        put("exists", stored != null)
    } else {
        put("name", key)
        put("exists", stored != null)
        put("redacted", true)
        put("cleared", stored == null)
        put("success", true)
        put("updated", true)
    }
}

internal data class ToolPkgSettingsReview(
    val method: ToolPkgSettingsMethod, val subject: String, val detail: String = "",
    val choices: List<String>? = null, val enableSubpackage: Boolean = false,
)

internal class ToolPkgSettingsRejection(message: String, cause: Throwable? = null) : IllegalArgumentException(message, cause)

@OptIn(ExperimentalContracts::class)
internal inline fun requireSettings(condition: Boolean, message: () -> String) {
    contract { returns() implies condition }
    if (!condition) throw ToolPkgSettingsRejection(message())
}

internal inline fun <T : Any> requireSettingsValue(value: T?, message: () -> String): T =
    value ?: throw ToolPkgSettingsRejection(message())

internal fun JsonObject.requiredText(key: String, limit: Int = 256): String =
    settingText(key, limit)?.trim()?.takeIf(String::isNotEmpty) ?: throw ToolPkgSettingsRejection("$key is required")

internal fun JsonObject.settingText(key: String, limit: Int = 16_384): String? = get(key)?.let {
    val value = it as? JsonPrimitive
    requireSettings(value != null && value.isString && value.content.length <= limit) { "Invalid $key" }
    value.content
}

internal fun JsonObject.settingsOptions(): JsonObject =
    get("options")?.let { requireSettingsValue(it as? JsonObject) { "Invalid options" } } ?: buildJsonObject {}

internal fun JsonObject.requireSettingsFields(allowed: Set<String>) {
    requireSettings(keys.all { it in allowed }) { "Unsupported settings field" }
}

internal fun ToolPkgSettingsReview.displayData(args: JsonObject): ToolPkgSettingsReview =
    copy(detail = args.entries.joinToString("\n") { (name, value) -> "$name = $value" })
