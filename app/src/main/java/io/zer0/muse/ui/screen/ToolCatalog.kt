package io.zer0.muse.ui.screen

import android.content.res.Resources
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalResources
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.muse.R
import io.zer0.muse.data.primaryLocale
import io.zer0.muse.mcp.McpRegistry
import io.zer0.muse.tools.ToolRegistry
import io.zer0.muse.ui.chat.ToolCallVisuals
import org.koin.compose.koinInject
import java.text.Collator

internal data class ToolCatalogEntry(
    val tool: ToolRegistry.ToolDef,
    val title: String,
    val description: String,
    val category: String,
    val source: String?,
    val configuredServerId: String?,
)

@Composable
internal fun rememberToolCatalog(registry: ToolRegistry): List<ToolCatalogEntry> {
    val resources = LocalResources.current
    val locale = resources.primaryLocale()
    val revision by registry.revision.collectAsStateWithLifecycle()
    val servers = rememberToolServerNames()
    return remember(registry, revision, resources, locale, servers) {
        val collator = Collator.getInstance(locale)
        registry.listTools()
            .asSequence()
            .filterNot { it.hiddenFromSchema }
            .map { it.catalogEntry(resources, servers) }
            .sortedWith(compareBy(collator, ToolCatalogEntry::title).thenBy { it.tool.name })
            .toList()
    }
}

@Composable
internal fun rememberToolServerNames(): Map<String, String> {
    val mcp = koinInject<McpRegistry>()
    val servers by mcp.servers.collectAsStateWithLifecycle()
    return remember(servers) { servers.associate { it.id to it.name.ifBlank { it.id } } }
}

internal fun ToolRegistry.ToolDef.catalogEntry(resources: Resources, serverNames: Map<String, String>): ToolCatalogEntry {
    val origin = mcpOrigin
    val categoryLabel = when (category) {
        "built-in" -> R.string.tools_category_built_in
        "local" -> R.string.tools_category_local
        "mcp" -> R.string.tools_category_mcp
        "plugin" -> R.string.connection_plugins_title
        "skill" -> R.string.connection_skills_title
        else -> R.string.tools_category_other
    }
    val builtIn = origin == null && category != "plugin" && category != "skill"
    return ToolCatalogEntry(
        tool = this,
        title = origin?.toolName ?: (if (builtIn) resources.spanishToolTitle(name) else null) ?: ToolCallVisuals.labelFor(name, resources),
        description = origin?.description ?: (if (builtIn) resources.spanishToolDescription(name) else null) ?: description,
        category = resources.getString(categoryLabel),
        source = origin?.let { serverNames[it.serverId] ?: it.serverId },
        configuredServerId = origin?.serverId?.takeIf(serverNames::containsKey),
    )
}

internal fun List<ToolCatalogEntry>.filterTools(query: String): List<ToolCatalogEntry> {
    val terms = query.split(toolSearchSpace).filter(String::isNotBlank)
    if (terms.isEmpty()) return this
    return filter { entry ->
        val fields = listOfNotNull(entry.title, entry.description, entry.tool.name, entry.category, entry.source)
        terms.all { term -> fields.any { it.contains(term, ignoreCase = true) } }
    }
}

private val toolSearchSpace = Regex("""\s+""")
