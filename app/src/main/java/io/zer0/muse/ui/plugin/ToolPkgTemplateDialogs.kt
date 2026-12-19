package io.zer0.muse.ui.plugin

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import io.zer0.common.Logger
import io.zer0.muse.R
import io.zer0.muse.data.plugin.PluginManager
import io.zer0.muse.data.plugin.ToolPkgHost
import io.zer0.muse.data.plugin.ToolPkgTemplates
import io.zer0.muse.data.plugin.ToolPkgTemplates.Kind
import io.zer0.muse.data.plugin.string
import io.zer0.muse.data.plugin.toolPkgText
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.MuseListItem
import io.zer0.muse.ui.common.surface.navigationItem
import io.zer0.muse.ui.common.surface.switchItem
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.workspace.WorkspaceManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import org.koin.compose.koinInject
import io.zer0.muse.data.primaryLocale

@Composable
private fun rememberToolPkgTemplates(): ToolPkgTemplates {
    val host: ToolPkgHost = koinInject()
    val workspace: WorkspaceManager = koinInject()
    val sessions: SessionRepository = koinInject()
    val scratch = LocalContext.current.cacheDir
    return remember(host, workspace, sessions, scratch) { ToolPkgTemplates(host, workspace, sessions, scratch) }
}

@Composable
internal fun ToolPkgPackageOptions(plugin: PluginManager.InstalledPlugin, manager: PluginManager) {
    if (plugin.toolPkgApi == null || !plugin.installationConfirmed) return
    val templates = rememberToolPkgTemplates()
    val scope = rememberCoroutineScope()
    val resources = LocalResources.current
    val locale = resources.primaryLocale().toLanguageTag()
    var parts by remember(plugin) { mutableStateOf(emptyList<Pair<io.zer0.muse.data.plugin.ToolPkgSubpackage, Boolean>>()) }
    var kinds by remember(plugin) { mutableStateOf(emptyList<Kind>()) }
    var working by remember(plugin.id) { mutableStateOf(false) }
    var selected by remember(plugin.id, plugin.contentSha256) { mutableStateOf<Kind?>(null) }
    LaunchedEffect(plugin) {
        parts = withContext(Dispatchers.IO) { manager.toolPkgSubpackages(plugin.id) }
        kinds = Kind.entries.filter { templates.list(it, plugin.id).isNotEmpty() }
    }
    if (parts.isNotEmpty() || kinds.isNotEmpty()) {
        CardGroup {
            parts.forEach { (part, checked) ->
                switchItem(
                    title = localized(part.displayName, locale).ifBlank { part.id },
                    subtitle = localized(
                        part.description,
                        locale,
                    ).takeIf(String::isNotBlank), // essential: Describes what the selected subpackage enables.
                    checked = checked,
                    enabled = plugin.enabled && !working,
                    key = part.id,
                    onCheckedChange = { desired ->
                        working = true
                        scope.launch {
                            try {
                                manager.setToolPkgSubpackageEnabled(plugin.id, part.id, desired, plugin.contentSha256)
                                    .onFailure { MuseToast.show(resources.getString(R.string.plugin_change_failed)) }
                                parts = withContext(Dispatchers.IO) { manager.toolPkgSubpackages(plugin.id) }
                            } finally {
                                working = false
                            }
                        }
                    },
                )
            }
            kinds.forEach { kind -> navigationItem(stringResource(kind.title), key = kind, onClick = { selected = kind }) }
        }
    }
    selected?.let { kind -> ToolPkgTemplateGallery(kind, plugin.id, onDismiss = { selected = null }) }
}

@Composable
internal fun ToolPkgTemplateGallery(
    kind: Kind,
    packageId: String? = null,
    sessionId: String? = null,
    onProject: ((String) -> Unit)? = null,
    onDismiss: () -> Unit,
) {
    val service = rememberToolPkgTemplates()
    val locale = LocalResources.current.primaryLocale().toLanguageTag()
    var entries by remember(kind, packageId, sessionId) { mutableStateOf<List<ToolPkgTemplates.Entry>?>(null) }
    var selected by remember(kind, packageId, sessionId) { mutableStateOf<ToolPkgTemplates.Entry?>(null) }
    var failed by remember(kind, packageId, sessionId) { mutableStateOf(false) }
    LaunchedEffect(kind, packageId, sessionId) {
        templateAttempt(onFailure = { failed = true }) { entries = service.list(kind, packageId) }
    }
    val entry = selected
    if (entry != null) {
        ToolPkgTemplateConfirmation(service, entry, sessionId, locale, { selected = null }) { receipt ->
            if (receipt is ToolPkgTemplates.Receipt.Project && onProject != null) {
                onProject(receipt.path)
            }
        }
        return
    }
    MuseDialog(
        onDismissRequest = onDismiss,
        title = stringResource(kind.title),
        content = {
            val current = entries
            when {
                failed -> Text(stringResource(R.string.toolpkg_template_failed))
                current == null -> MuseSpinner()
                current.isEmpty() -> Text(stringResource(R.string.toolpkg_template_empty))
                else -> current.forEach { row ->
                    MuseListItem(
                        onClick = { selected = row },
                        headlineContent = { Text(localized(row.name, locale).ifBlank { row.id }) },
                        supportingContent = {
                            Text(
                                "${row.packageName} · ${row.version}",
                            )
                        }, // essential: Distinguishes templates with the same title.
                    )
                }
            }
        },
    )
}

@Composable
private fun ToolPkgTemplateConfirmation(
    service: ToolPkgTemplates,
    entry: ToolPkgTemplates.Entry,
    sessionId: String?,
    locale: String,
    onDismiss: () -> Unit,
    onComplete: (ToolPkgTemplates.Receipt) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val resources = LocalResources.current
    var preview by remember(entry, sessionId) { mutableStateOf<ToolPkgTemplates.Preview?>(null) }
    var prior by remember(entry, sessionId) { mutableStateOf(emptyList<JsonObject>()) }
    var savedGraph by remember(entry, sessionId) { mutableStateOf<JsonObject?>(null) }
    var receipt by remember(entry, sessionId) { mutableStateOf<ToolPkgTemplates.Receipt?>(null) }
    var folder by remember(entry, sessionId) { mutableStateOf(entry.id.takeIf { ToolPkgTemplates.validFolder(it) }.orEmpty()) }
    var busy by remember(entry, sessionId) { mutableStateOf(false) }
    var failed by remember(entry, sessionId) { mutableStateOf(false) }
    var conflict by remember(entry, sessionId) { mutableStateOf(false) }
    LaunchedEffect(entry, sessionId) {
        templateAttempt(onFailure = { failed = true }) {
            preview = service.preview(entry, sessionId)
            if (entry.kind == Kind.WORKFLOW) prior = service.imported(entry)
        }
    }
    val ready = preview
    val saved = savedGraph
    if (saved != null) {
        MuseDialog(
            onDismissRequest = { savedGraph = null },
            title = saved.string("name").orEmpty(),
            content = {
                Column(verticalArrangement = Arrangement.spacedBy(MusePaddings.itemGap)) {
                    val nodes = saved["nodes"] as? JsonArray ?: JsonArray(emptyList())
                    val edges = saved["connections"] as? JsonArray ?: JsonArray(emptyList())
                    Text(stringResource(R.string.toolpkg_template_graph, nodes.size, edges.size))
                    WorkflowNodes(nodes)
                }
            },
        )
        return
    }
    MuseDialog(
        onDismissRequest = onDismiss,
        title = localized(entry.name, locale).ifBlank { entry.id },
        confirmText = stringResource(
            if (entry.kind == Kind.WORKFLOW) R.string.toolpkg_template_import else R.string.toolpkg_template_create,
        ),
        confirmEnabled = !busy && !failed && !conflict && ready != null &&
            (entry.kind == Kind.WORKFLOW || ToolPkgTemplates.validFolder(folder)),
        onConfirm = if (ready != null && receipt == null && !failed) {
            (
                {
                    busy = true
                    scope.launch {
                        try {
                            templateAttempt(onFailure = { failed = true }, onConflict = {
                                conflict = true
                                preview = service.preview(entry, sessionId)
                            }) {
                                val committed = service.confirm(ready, sessionId, folder)
                                receipt = committed
                                if (committed is ToolPkgTemplates.Receipt.Project) {
                                    MuseToast.show(resources.getString(R.string.toolpkg_template_created, committed.path, committed.files))
                                }
                                onComplete(committed)
                            }
                        } finally {
                            busy = false
                        }
                    }
                }
                )
        } else {
            null
        },
        content = {
            Column(verticalArrangement = Arrangement.spacedBy(MusePaddings.itemGap)) {
                Text("${entry.packageName} · ${entry.version}", style = MaterialTheme.typography.labelMedium)
                localized(entry.description, locale).takeIf(String::isNotBlank)?.let { Text(it.take(2048)) }
                if (failed) Text(stringResource(R.string.toolpkg_template_failed))
                if (conflict) Text(stringResource(R.string.toolpkg_template_conflict))
                if (busy || ready == null && !failed) MuseSpinner()
                when (val contents = ready?.contents) {
                    is ToolPkgTemplates.Contents.Project -> {
                        entry.projectType?.let { Text(it) }
                        MuseTextField(
                            value = folder,
                            onValueChange = {
                                folder = it
                                conflict = false
                            },
                            enabled = !busy && receipt == null,
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                            label = { Text(stringResource(R.string.toolpkg_template_folder)) },
                        )
                        Text(stringResource(R.string.toolpkg_template_project_policy))
                        contents.tree.files.filterNot { it.directory }.forEach { Text(it.path) }
                        (contents.tree.config["commands"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
                            .mapNotNull { it.string("command") }.take(32).forEach { Text(it.take(512)) }
                    }
                    is ToolPkgTemplates.Contents.Workflow -> {
                        Text(stringResource(R.string.toolpkg_template_workflow_policy))
                        Text(stringResource(R.string.toolpkg_template_graph, contents.graph.nodes.size, contents.graph.connections.size))
                        WorkflowNodes(contents.graph.nodes)
                        val imported = (receipt as? ToolPkgTemplates.Receipt.Workflow)?.graph
                        val copies = listOfNotNull(imported) + prior
                        if (copies.isNotEmpty()) Text(stringResource(R.string.toolpkg_template_saved, copies.size))
                        copies.forEach { copy ->
                            MuseListItem(onClick = { savedGraph = copy }, headlineContent = { Text(copy.string("name").orEmpty()) })
                        }
                    }
                    null -> Unit
                }
            }
        },
    )
}

@Composable
private fun WorkflowNodes(nodes: JsonArray) {
    nodes.filterIsInstance<JsonObject>().forEach { node ->
        Text(
            listOfNotNull(node.string("name") ?: node.string("id"), node.string("actionType") ?: node.string("triggerType"))
                .joinToString(" · ").take(512),
        )
    }
}

private val Kind.title: Int get() = when (this) {
    Kind.WORKFLOW -> R.string.toolpkg_template_workflows
    Kind.PROJECT -> R.string.toolpkg_template_projects
}

private fun localized(value: JsonElement?, locale: String): String =
    (value as? JsonObject)?.let { it.string(locale) ?: it.string(locale.substringBefore('-')) } ?: toolPkgText(value)

private suspend fun templateAttempt(onFailure: () -> Unit, onConflict: suspend () -> Unit = { onFailure() }, block: suspend () -> Unit) {
    try {
        block()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (conflict: WorkspaceManager.ToolPkgProjectNameConflict) {
        try {
            onConflict()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Logger.w("ToolPkgTemplates", "Could not refresh the conflicting template", error)
            onFailure()
        }
    } catch (error: Exception) {
        Logger.w("ToolPkgTemplates", "Template operation rejected", error)
        onFailure()
    }
}
