package io.zer0.muse.ui.screen

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.ai.plugin.ProviderPluginRegistry
import io.zer0.common.Logger
import io.zer0.muse.R
import io.zer0.muse.data.artifact.ArtifactChecklist
import io.zer0.muse.data.artifact.ArtifactEntity
import io.zer0.muse.data.artifact.ArtifactRepository
import io.zer0.muse.data.knowledge.KnowledgeDocDao
import io.zer0.muse.data.plugin.PluginManager
import io.zer0.muse.data.schedule.ScheduledTaskDao
import io.zer0.muse.data.schedule.TaskIdName
import io.zer0.muse.quicktask.QuickTaskActivity
import io.zer0.muse.quicktask.QuickTaskLibrary
import io.zer0.muse.quicktask.QuickTaskStore
import io.zer0.muse.tools.ToolRegistry
import io.zer0.muse.ui.artifact.ArtifactOpenHost
import io.zer0.muse.ui.common.state.MuseEmptyState
import io.zer0.muse.ui.common.state.MuseErrorStateBox
import io.zer0.muse.ui.common.state.MuseLoadingState
import io.zer0.muse.ui.common.surface.MuseSurface
import io.zer0.muse.ui.navigation.InstalledPluginRoute
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import org.koin.compose.koinInject

internal enum class LibraryHitKind(@StringRes val label: Int) {
    MATERIAL(R.string.quick_task_inbox_title),
    RECEIPT(R.string.quick_task_receipt),
    CHECKLIST(R.string.artifact_type_checklist),
    KNOWLEDGE(R.string.knowledge_title),
    SCHEDULED_TASK(R.string.schedule_title),
    EXTERNAL_PLUGIN(R.string.muse_plugins_external),
    PROVIDER_PLUGIN(R.string.provider_plugins_title),
    TOOL(R.string.tools_screen_title),
}

internal data class LibraryHit(
    val kind: LibraryHitKind,
    val id: String,
    val title: String,
    val preview: String,
    val path: String = "",
    val terms: List<String> = emptyList(),
)

private data class LibraryResults(val hits: List<LibraryHit>, val unavailable: Boolean)

@Composable
internal fun LibrarySearchResults(
    query: String,
    listState: LazyListState,
    onOpenMessage: (String, String, String) -> Unit,
    onOpenKnowledge: (String) -> Unit,
    onOpenPlugin: (InstalledPluginRoute) -> Unit,
    onOpenTask: (String) -> Unit,
    onOpenMcp: ((String) -> Unit)? = null,
) {
    val context = LocalContext.current
    val repository = koinInject<ArtifactRepository>()
    val registry = koinInject<ToolRegistry>()
    val documents = koinInject<KnowledgeDocDao>()
    val tasks = koinInject<ScheduledTaskDao>()
    val pluginManager = koinInject<PluginManager>()
    val providerPlugins = koinInject<ProviderPluginRegistry>()
    val store = remember(context.applicationContext) { QuickTaskStore(context.applicationContext) }
    var retry by remember { mutableIntStateOf(0) }
    var checklistId by rememberSaveable { mutableStateOf<String?>(null) }
    var toolName by rememberSaveable { mutableStateOf<String?>(null) }
    val search = remember(store, repository, registry, documents, tasks, pluginManager, providerPlugins, query, retry) {
        val baseResults = combine(
            store.library.searchSource(),
            repository.observeChecklists().searchSource(),
            registry.revision,
            tasks.observeTaskNames().searchSource(),
        ) { library, checklists, _, scheduled ->
            LibraryResults(
                hits = searchLibrary(
                    query,
                    library.getOrNull(),
                    checklists.getOrDefault(emptyList()),
                    registry.listTools(),
                    scheduled.getOrDefault(emptyList()),
                ),
                unavailable = library.isFailure || checklists.isFailure || scheduled.isFailure,
            )
        }
        val knowledgeResults = documents.observeSearchMatches(query).map { matches ->
            matches.map { match ->
                LibraryHit(
                    LibraryHitKind.KNOWLEDGE,
                    match.id,
                    match.title,
                    match.passages.firstOrNull()?.text?.replace(searchSpace, " ").orEmpty(),
                    match.path,
                    match.terms,
                )
            }
        }.searchSource().onStart { delay(300) }
        val installedPlugins = combine(
            pluginManager.revisionFlow,
            snapshotFlow { providerPlugins.listImported() },
        ) { _, providers ->
            val externalHits = pluginManager.list().map {
                LibraryHit(LibraryHitKind.EXTERNAL_PLUGIN, it.id, it.name, it.description)
            }
            val providerHits = providers.map {
                LibraryHit(LibraryHitKind.PROVIDER_PLUGIN, it.id, it.displayName, it.description)
            }
            searchInstalledPlugins(query, externalHits + providerHits)
        }.searchSource()
        combine(baseResults, knowledgeResults, installedPlugins) { base, knowledge, installed ->
            LibraryResults(
                hits = base.hits + knowledge.getOrDefault(emptyList()) + installed.getOrDefault(emptyList()),
                unavailable = base.unavailable || knowledge.isFailure || installed.isFailure,
            )
        }.flowOn(Dispatchers.Default)
    }
    val results = key(query, retry) { search.collectAsStateWithLifecycle(initialValue = null).value }

    if (results == null) {
        MuseLoadingState()
    } else if (results.hits.isEmpty() && !results.unavailable) {
        MuseEmptyState(title = stringResource(R.string.search_no_result))
    } else {
        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(MuseSpacing.lg),
            verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
        ) {
            if (results.unavailable) {
                item {
                    MuseErrorStateBox(
                        message = stringResource(R.string.search_library_partial),
                        onRetry = { retry++ },
                    )
                }
            }
            for ((kind, hits) in results.hits.groupBy(LibraryHit::kind)) {
                item(key = "heading:${kind.name}") {
                    Text(stringResource(kind.label), style = MaterialTheme.typography.titleSmall)
                }
                items(hits, key = { "${it.kind.name}:${it.id}" }) { hit ->
                    LibraryHitRow(hit) {
                        when (hit.kind) {
                            LibraryHitKind.MATERIAL -> QuickTaskActivity.openInbox(context, hit.id)
                            LibraryHitKind.RECEIPT -> QuickTaskActivity.open(context, hit.id)
                            LibraryHitKind.CHECKLIST -> checklistId = hit.id
                            LibraryHitKind.KNOWLEDGE -> onOpenKnowledge(hit.id)
                            LibraryHitKind.SCHEDULED_TASK -> onOpenTask(hit.id)
                            LibraryHitKind.EXTERNAL_PLUGIN -> onOpenPlugin(InstalledPluginRoute(hit.id, provider = false))
                            LibraryHitKind.PROVIDER_PLUGIN -> onOpenPlugin(InstalledPluginRoute(hit.id, provider = true))
                            LibraryHitKind.TOOL -> toolName = hit.id
                        }
                    }
                }
            }
        }
    }

    checklistId?.let { id ->
        val record = remember(repository, id) { repository.observeById(id) }
        val artifact by record.collectAsStateWithLifecycle(initialValue = null)
        ArtifactOpenHost(
            artifact = artifact,
            onDismiss = { checklistId = null },
            onOpenArtifactSource = { sessionId, messageId ->
                checklistId = null
                onOpenMessage(sessionId, messageId, "")
            },
        )
    }
    toolName?.let { name ->
        CatalogToolDialog(registry, name, onDismiss = { toolName = null }, onOpenMcp = onOpenMcp)
    }
}

@Composable
private fun LibraryHitRow(hit: LibraryHit, onClick: () -> Unit) {
    MuseSurface(
        onClick = onClick,
        shape = MuseShapes.medium,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            Modifier.fillMaxWidth().padding(MusePaddings.cardInner),
            verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
        ) {
            Text(
                highlightKnowledgeTerms(hit.title.ifBlank { stringResource(hit.kind.label) }, hit.terms),
                style = MaterialTheme.typography.titleSmall,
                maxLines = if (hit.kind == LibraryHitKind.KNOWLEDGE) 2 else 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (hit.path.isNotBlank()) {
                Text(
                    hit.path,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (hit.preview.isNotBlank()) {
                Text(
                    highlightKnowledgeTerms(hit.preview, hit.terms),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

internal fun <T> Flow<T>.searchSource(): Flow<Result<T>> =
    map { Result.success(it) }.catch { error ->
        Logger.w("LibrarySearch", "Could not read search source (${error.javaClass.simpleName})")
        emit(Result.failure(error))
    }

internal fun searchLibrary(
    query: String,
    library: QuickTaskLibrary?,
    checklists: List<ArtifactEntity>,
    tools: List<ToolRegistry.ToolDef>,
    scheduled: List<TaskIdName> = emptyList(),
): List<LibraryHit> {
    val terms = query.trim().split(searchSpace).filter(String::isNotEmpty)
    if (terms.isEmpty()) return emptyList()

    fun String.hasTerm(term: String): Boolean = contains(term, ignoreCase = true)
    fun match(fields: List<String>): Boolean = terms.all { term -> fields.any { it.hasTerm(term) } }
    fun preview(lines: Sequence<String>): String =
        lines.firstOrNull { line -> terms.any { line.hasTerm(it) } }
            ?.let { line ->
                val offset = terms.map { line.indexOf(it, ignoreCase = true) }.filter { it >= 0 }.minOrNull() ?: 0
                val start = (offset - 40).coerceAtLeast(0)
                val excerpt = line.drop(start).take(180).trim()
                if (start > 0) "…$excerpt" else excerpt
            }.orEmpty()

    val materials = library?.materials.orEmpty().asSequence()
        .filter { it.matches(query) }
        .map { material ->
            val filenames = material.files.asSequence().map { it.title }.filterNot { it == material.label }
            val excerpt = preview(filenames + material.text.lineSequence())
            LibraryHit(LibraryHitKind.MATERIAL, material.id, material.label, excerpt)
        }
    val receipts = library?.receipts.orEmpty().asSequence().filterNot { it.sample }.mapNotNull { receipt ->
        val fields = listOf(receipt.draft.title, receipt.draft.location, receipt.draft.whenText) + receipt.draft.items
        if (!match(fields)) return@mapNotNull null
        LibraryHit(LibraryHitKind.RECEIPT, receipt.id, receipt.draft.title, preview(fields.drop(1).asSequence()))
    }
    val lists = checklists.asSequence().mapNotNull { artifact ->
        val current = ArtifactChecklist.decode(artifact.content)?.versions?.lastOrNull() ?: return@mapNotNull null
        val items = current.items.map { it.text }
        if (!match(listOf(artifact.title) + items)) return@mapNotNull null
        LibraryHit(LibraryHitKind.CHECKLIST, artifact.id, artifact.title, preview(items.asSequence()))
    }
    val toolHits = tools.asSequence().filter { !it.hiddenFromSchema && match(listOf(it.name, it.description)) }
        .sortedBy { it.name }
        .map { LibraryHit(LibraryHitKind.TOOL, it.name, it.name, it.description.take(180)) }
    val taskHits = scheduled.asSequence()
        .filter { match(listOf(it.name)) }
        .map { LibraryHit(LibraryHitKind.SCHEDULED_TASK, it.id, it.name, "") }
    return listOf(materials, receipts, lists, taskHits, toolHits).flatMap { it.toList() }
}

internal fun searchInstalledPlugins(query: String, plugins: List<LibraryHit>): List<LibraryHit> {
    val terms = query.trim().split(searchSpace).filter(String::isNotEmpty)
    if (terms.isEmpty()) return emptyList()
    return plugins.filter { plugin ->
        val fields = listOf(plugin.title, plugin.id, plugin.preview)
        terms.all { term -> fields.any { it.contains(term, ignoreCase = true) } }
    }.map { it.copy(preview = it.preview.take(180)) }
}

private val searchSpace = Regex("""\s+""")
