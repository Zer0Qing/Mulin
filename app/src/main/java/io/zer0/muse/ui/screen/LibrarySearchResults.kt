package io.zer0.muse.ui.screen

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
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
import io.zer0.muse.data.schedule.ScheduledTaskEntity
import io.zer0.muse.data.schedule.TaskIdName
import io.zer0.muse.tools.ToolDataPrivacy
import io.zer0.muse.quicktask.QuickTaskActivity
import io.zer0.muse.quicktask.QuickTaskLibrary
import io.zer0.muse.quicktask.QuickTaskStore
import io.zer0.muse.tools.ToolRegistry
import io.zer0.muse.ui.artifact.ArtifactOpenHost
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.state.MuseEmptyState
import io.zer0.muse.ui.common.state.MuseErrorStateBox
import io.zer0.muse.ui.common.state.MuseLoadingState
import io.zer0.muse.ui.navigation.InstalledPluginRoute
import io.zer0.muse.ui.navigation.LocalUi107Navigation
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.withContext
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
    MEMORY(R.string.ui107_search_memory),
    FILE(R.string.ui107_search_files),
    PLAN(R.string.ui107_search_plans),
    FAVORITE(R.string.ui107_search_favorites),
    FEATURE(R.string.ui107_search_features),
}

internal data class LibraryHit(
    val kind: LibraryHitKind,
    val id: String,
    val title: String,
    val preview: String,
    val path: String = "",
    val terms: List<String> = emptyList(),
    /** 来自哪里：本地目录/设备名；空表示未标注来源。 */
    val source: String = "",
)

// “全部”中的设置结果已列出的实例只展示一次，保留仅由插件说明命中的资料结果。
internal fun List<LibraryHit>.withoutShownPlugins(shown: Set<InstalledPluginRoute>): List<LibraryHit> {
    if (shown.isEmpty()) return this
    return filterNot {
        when (it.kind) {
            LibraryHitKind.EXTERNAL_PLUGIN -> InstalledPluginRoute(it.id, provider = false) in shown
            LibraryHitKind.PROVIDER_PLUGIN -> InstalledPluginRoute(it.id, provider = true) in shown
            else -> false
        }
    }
}

private data class LibraryResults(val hits: List<LibraryHit>, val unavailable: Boolean)

@Composable
internal fun LibrarySearchResults(
    query: String,
    submitSignal: Deferred<Unit>,
    listState: LazyListState,
    onOpenMessage: (String, String, String) -> Unit,
    onOpenKnowledge: (String) -> Unit,
    onOpenPlugin: (InstalledPluginRoute) -> Unit,
    onOpenTask: (String) -> Unit,
    onOpenMcp: ((String) -> Unit)? = null,
    modifier: Modifier = Modifier,
    beforeResults: (androidx.compose.foundation.lazy.LazyListScope.() -> Unit)? = null,
    shownPlugins: Set<InstalledPluginRoute> = emptySet(),
    waitingForOtherResults: Boolean = false,
    scopedContext: ScopedSearchContext? = null,
    favoriteSource: FavoriteSearchSource? = null,
    refresh: Int = 0,
) {
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val navigation = LocalUi107Navigation.current
    val featureLinks = ui106ResourceLinks(
        onOpenInbox = { QuickTaskActivity.openInbox(context) },
        onOpenQuickTask = { QuickTaskActivity.open(context) },
        onOpenMediaStudio = null,
        onOpenArtifactCenter = navigation?.openArtifacts,
        onOpenApprovals = null,
    ) + if (navigation == null) {
        emptyList()
    } else {
        listOf(
            Ui106ResourceLink(
                "knowledge", stringResource(R.string.knowledge_title), MuseIcons.book,
                Ui106ToolsGroup.MATERIALS, navigation.openKnowledge,
            ),
            Ui106ResourceLink(
                "notes", stringResource(R.string.quick_notes_title), MuseIcons.note,
                Ui106ToolsGroup.CREATE, navigation.openQuickNotes,
            ),
            Ui106ResourceLink(
                "translate", stringResource(R.string.chat_list_quick_translate), MuseIcons.languages,
                Ui106ToolsGroup.CREATE, navigation.openTranslation,
            ),
        )
    }
    val features = featureLinks.filter { ui106ResourceMatches(query, it.title) }.associateBy(Ui106ResourceLink::id)
    val featureHits = features.values.map { feature ->
        LibraryHit(LibraryHitKind.FEATURE, feature.id, feature.title, "", terms = listOf(query.trim()))
    }
    val repository = koinInject<ArtifactRepository>()
    val registry = koinInject<ToolRegistry>()
    val toolCatalog = rememberToolCatalog(registry)
    val toolHits = remember(toolCatalog, query) {
        toolCatalog.filterTools(query).map { entry ->
            LibraryHit(
                LibraryHitKind.TOOL, entry.tool.name, entry.title, searchHitSnippet(entry.description, query),
                entry.source.orEmpty(), query.trim().split(searchSpace),
            )
        }
    }
    val documents = koinInject<KnowledgeDocDao>()
    val tasks = koinInject<ScheduledTaskDao>()
    val pluginManager = koinInject<PluginManager>()
    val providerPlugins = koinInject<ProviderPluginRegistry>()
    val store = remember(context.applicationContext) { QuickTaskStore(context.applicationContext) }
    var retry by remember(submitSignal) { mutableIntStateOf(0) }
    var checklistId by rememberSaveable { mutableStateOf<String?>(null) }
    var toolName by rememberSaveable { mutableStateOf<String?>(null) }
    val scopedSources = if (scopedContext != null) {
        rememberScopedSearchSources(scopedContext, query, submitSignal, retry, refresh)
    } else {
        ScopedLibrarySources()
    }
    val favoriteHits = if (favoriteSource != null && !favoriteSource.failed && !favoriteSource.loading) {
        val messages = favoriteSource.messages
        val tags = remember(messages) { messages.mapNotNull { it.favoriteTag }.distinct() }
        val labels = tags.associateWith { tag -> favoriteTagLabel(tag) }
        key(query, messages, labels) {
            produceState<List<LibraryHit>?>(null) {
                value = withContext(Dispatchers.Default) { searchFavoriteEntries(query, messages, labels) }
            }.value
        }
    } else {
        null
    }
    var selection by remember(query, scopedContext, scopedSources.spaceId, scopedSources.generation) {
        mutableStateOf<ScopedSearchSelection?>(null)
    }
    val search = remember(
        store, repository, documents, tasks, pluginManager, providerPlugins, query, submitSignal, retry, refresh,
    ) {
        val baseResults = combine(
            store.library.searchSource(),
            repository.observeChecklists().searchSource(),
            tasks.observeAll().searchSource(),
        ) { library, checklists, scheduled ->
            LibraryResults(
                hits = searchLibrary(
                    query,
                    library.getOrNull(),
                    checklists.getOrDefault(emptyList()),
                    tools = emptyList(),
                ) + searchScheduledEntries(query, scheduled.getOrDefault(emptyList())),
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
        }.searchSource().onStart { if (retry == 0) awaitSearchSubmission(submitSignal) }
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
    val results = key(query, retry, refresh) { search.collectAsStateWithLifecycle(initialValue = null).value }
    val extraHits = remember(query, scopedSources) { scopedSources.hits(query) }
    val hits = results?.hits.orEmpty().withoutShownPlugins(shownPlugins) +
        extraHits + favoriteHits.orEmpty() + featureHits + toolHits
    val pendingFavorites = favoriteSource != null && !favoriteSource.failed && favoriteHits == null
    val pending = results == null || scopedSources.pending || waitingForOtherResults || pendingFavorites
    val unavailable = results?.unavailable == true || scopedSources.unavailable || favoriteSource?.failed == true
    val hasStatus = unavailable || scopedSources.fileLimitReached

    if (beforeResults == null && hits.isEmpty() && !hasStatus && pending) {
        MuseLoadingState(message = stringResource(R.string.search_searching), modifier = modifier)
    } else if (beforeResults == null && hits.isEmpty() && !hasStatus) {
        MuseEmptyState(title = stringResource(R.string.search_no_result), modifier = modifier)
    } else {
        LazyColumn(
            modifier = modifier,
            state = listState,
            contentPadding = PaddingValues(
                horizontal = MusePaddings.screen,
                vertical = MuseSpacing.md,
            ),
            verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
        ) {
            beforeResults?.invoke(this)
            if (unavailable) {
                item {
                    MuseErrorStateBox(
                        message = stringResource(R.string.search_library_partial),
                        onRetry = {
                            if (favoriteSource?.failed == true) favoriteSource.retry()
                            retry++
                        },
                    )
                }
            }
            for ((group, entries) in hits.groupBy { hit ->
                if (hit.kind == LibraryHitKind.FILE && hit.source.isNotBlank()) "${hit.kind.name}:${hit.source}" else hit.kind.name
            }) {
                val kind = entries.first().kind
                val source = entries.first().source.takeIf { kind == LibraryHitKind.FILE }.orEmpty()
                item(key = "heading:$group") {
                    Ui106WorkspaceHeading(
                        text = if (source.isBlank()) stringResource(kind.label) else {
                            stringResource(R.string.material_archive_source_entry, stringResource(kind.label), source)
                        },
                        modifier = Modifier.padding(top = MuseSpacing.lg, bottom = MuseSpacing.xs),
                    )
                }
                items(entries, key = { "$group:${it.id}" }) { hit ->
                    Ui106LibraryHitRow(hit) {
                        focusManager.clearFocus()
                        keyboard?.hide()
                        when (hit.kind) {
                            LibraryHitKind.MATERIAL -> QuickTaskActivity.openInbox(context, hit.id)
                            LibraryHitKind.RECEIPT -> QuickTaskActivity.open(context, hit.id)
                            LibraryHitKind.CHECKLIST -> checklistId = hit.id
                            LibraryHitKind.KNOWLEDGE -> onOpenKnowledge(hit.id)
                            LibraryHitKind.SCHEDULED_TASK -> onOpenTask(hit.id)
                            LibraryHitKind.EXTERNAL_PLUGIN -> onOpenPlugin(InstalledPluginRoute(hit.id, provider = false))
                            LibraryHitKind.PROVIDER_PLUGIN -> onOpenPlugin(InstalledPluginRoute(hit.id, provider = true))
                            LibraryHitKind.TOOL -> toolName = hit.id
                            LibraryHitKind.FEATURE -> features[hit.id]?.open?.invoke()
                            LibraryHitKind.FAVORITE -> favoriteSource?.open?.invoke(hit.id)
                            LibraryHitKind.FILE -> selection = ScopedSearchSelection(hit, scopedSources.files.firstOrNull { it.id == hit.id })
                            LibraryHitKind.MEMORY, LibraryHitKind.PLAN -> selection = ScopedSearchSelection(hit)
                        }
                    }
                }
            }
            if (scopedSources.pending || results == null || pendingFavorites) {
                item("library_search_pending") { MuseLoadingState(message = stringResource(R.string.search_searching)) }
            }
            if (scopedSources.missedPlaces.isNotEmpty()) {
                item("workspace_search_missed") {
                    Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
                        for (place in scopedSources.missedPlaces) {
                            SearchEmptyHint(
                                stringResource(
                                    when (place.state) {
                                        WorkspaceSearchPlaceState.REMOVAL_PENDING -> R.string.workspace_session_removal_pending
                                        WorkspaceSearchPlaceState.NOT_AUTHORIZED -> R.string.workspace_session_not_accessible
                                        WorkspaceSearchPlaceState.NOT_ACCESSIBLE -> R.string.workspace_session_grant_lost
                                        WorkspaceSearchPlaceState.PARTIAL -> R.string.search_library_partial
                                        WorkspaceSearchPlaceState.SEARCHED -> R.string.ui107_search_files
                                    },
                                ) + " · " + place.label,
                            )
                        }
                    }
                }
            }
            if (scopedSources.fileLimitReached) {
                item("workspace_search_partial") {
                    SearchEmptyHint(stringResource(R.string.ui107_search_files_partial))
                }
            }
        }
    }

    selection?.let { selected ->
        ScopedSearchDetail(
            selection = selected,
            sources = scopedSources,
            context = scopedContext,
            onOpenMessage = onOpenMessage,
            onDismiss = { selection = null },
            onFileChanged = { retry++ },
        )
    }

    checklistId?.let { id ->
        val record = remember(repository, id) { repository.observeById(id).searchSource() }
        val loaded = key(id) { record.collectAsStateWithLifecycle(initialValue = null).value }
        val artifact = loaded?.getOrNull()
        val unavailable = stringResource(R.string.artifact_checklist_unavailable)
        androidx.compose.runtime.LaunchedEffect(id, loaded) {
            if (loaded != null && artifact == null && checklistId == id) {
                checklistId = null
                io.zer0.muse.ui.common.feedback.MuseToast.show(unavailable)
            }
        }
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

internal fun <T> Flow<T>.searchSource(): Flow<Result<T>> = map { Result.success(it) }.catch { error ->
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
    fun preview(lines: Sequence<String>): String = lines.firstOrNull { line -> terms.any { line.hasTerm(it) } }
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

internal fun searchScheduledEntries(query: String, tasks: List<ScheduledTaskEntity>): List<LibraryHit> {
    val keyword = query.trim()
    if (keyword.isEmpty()) return emptyList()
    return tasks.sortedBy { it.name.lowercase() }.mapNotNull { task ->
        val prompt = ToolDataPrivacy.redactText(task.prompt)
        if (!ui106FindMatches(keyword, task.name, prompt)) return@mapNotNull null
        LibraryHit(
            kind = LibraryHitKind.SCHEDULED_TASK,
            id = task.id,
            title = task.name,
            preview = if (ui106FindMatches(keyword, prompt)) searchHitSnippet(prompt, keyword) else "",
            terms = listOf(keyword),
        )
    }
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
