package io.zer0.muse.data.assistant

import androidx.datastore.preferences.core.stringSetPreferencesKey
import io.zer0.common.Hashing
import io.zer0.muse.data.SettingsSnapshotPolicy
import io.zer0.muse.mcp.McpToolName
import io.zer0.muse.tools.MemoryActions
import kotlinx.serialization.json.Json

internal object DefaultAssistantTools {
    private const val LOGIN = "mcp_login"
    private val additions = MemoryActions.names + LOGIN
    val defaults = MemoryActions.all + LOGIN
    val edits = stringSetPreferencesKey(SettingsSnapshotPolicy.EXPLICIT_ASSISTANT_TOOLS)

    // Missing and empty selections inherit. A damaged non-empty value never grants access.
    fun parseSelection(raw: String?): List<String>? {
        if (raw.isNullOrEmpty()) return emptyList()
        return runCatching { Json.decodeFromString<List<String>>(raw) }.getOrNull()?.takeIf { ids ->
            ids.none { id -> id.isBlank() || id.any(Char::isISOControl) }
        }
    }

    fun owner(row: AssistantEntity): String = Hashing.sha256Hex("${row.createdAt}/${row.id}")

    // MCP starts asynchronously. Selection may precede registration, disclosure never does.
    fun seed(catalog: List<String>): List<String> =
        if (LOGIN !in catalog && catalog.containsAll(MemoryActions.names)) catalog + LOGIN else catalog

    private fun digest(ids: List<String>) = Hashing.sha256Hex(ids.joinToString("\n"))

    private val beforeSkillResource = setOf(
        "e5838cbe1e9d304820df3bdebf4b5ac6c40d261ced5964e684ec080004656e5d",
        "9b0f3782afc73e9a3ce6e4e29814ed872980eb40b258a2f92245313f0acdb51e",
    )
    private val shipped = setOf(
        "7e93f2af70bd586644b2a9de186412340264172ae6ec0389e8ae25a772948ab5",
        "8c45c19cabebdfa023fc28674c107552ecf54ee314ffca083cb5e2b763f08d2d",
        "d42adf85e54b978ea94cc444b6a8e06df35cb8eeb17dabcd82c9aa20e25fae82", // 329 static fallback
    )

    enum class Seed {
        EARLY, CURRENT;

        fun needsSkillUpgrade(ids: List<String>): Boolean = this == EARLY &&
            digest(ids) == "ebd0c40f9b957ac050cd57872a128244fa6a8537e1afbbf217be43d86c6ae11d"
    }

    // 329 persisted a sorted snapshot of visible local registrations, unlike the ordered static seeds.
    // The old checked-creation flag was also written for untouched snapshots. It cannot prove an edit.
    fun legacySeed(ids: List<String>, catalog: List<String>?, servers: List<String>): Seed? {
        if (ids.isEmpty() || ids.any { it in additions || '\n' in it }) return null
        // McpToolAccessModel.repairedToolIds appends a bound tool without changing the local selection.
        val local = ids.dropLastWhile { name -> servers.any { McpToolName.belongsTo(name, it) } }
        val fingerprint = digest(local)
        if (fingerprint in beforeSkillResource) return Seed.EARLY
        if (fingerprint in shipped) return Seed.CURRENT
        return Seed.CURRENT.takeIf {
            catalog != null && catalog.containsAll(defaults) && local == (catalog - additions).sorted()
        }
    }

    private val content = MemoryActions.all - setOf("memory_config_get", "memory_config_set")

    fun unavailableMemory(row: AssistantEntity, globallyEnabled: Boolean): Set<String> = when {
        !globallyEnabled || !row.memoryEnabled -> content
        !AssistantMemoryAccessPolicy.canReadAssistantFacts(row.id, row.useGlobalMemory) -> content
        !row.useGlobalMemory -> setOf("remember_preference")
        else -> emptySet()
    }
}
