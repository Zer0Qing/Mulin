@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@file:Suppress("LongMethod", "CyclomaticComplexMethod", "LongParameterList")

package io.zer0.muse.ui.memory

import android.content.res.Resources
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.common.Result
import io.zer0.memory.fact.MemoryLegacyReset
import io.zer0.memory.space.MemorySpaceEntity
import io.zer0.memory.summary.MemoryDbArchiveRecovery
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.memory.runtime.MemoryScopeKey
import io.zer0.muse.R
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseBottomSheet
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseChip
import io.zer0.muse.ui.common.form.MuseChipRole
import io.zer0.muse.ui.common.form.MusePageTabs
import io.zer0.muse.ui.common.form.MuseSearchField
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.media.WindowWidthClass
import io.zer0.muse.ui.common.media.fillPageContent
import io.zer0.muse.ui.common.media.rememberWindowWidthClass
import io.zer0.muse.ui.common.museAnimateItem
import io.zer0.muse.ui.common.navigation.MuseTopBar
import io.zer0.muse.ui.common.settings.ConfirmDeleteDialog
import io.zer0.muse.ui.common.state.MuseEmptyState
import io.zer0.muse.ui.common.state.MuseErrorStateBox
import io.zer0.muse.ui.common.state.MuseLoadingState
import io.zer0.muse.ui.common.surface.MuseDivider
import io.zer0.muse.ui.common.surface.MusePageScaffold
import io.zer0.muse.ui.common.surface.MuseSurface
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.coroutines.launch
import org.koin.androidx.compose.koinViewModel
import org.koin.compose.koinInject

internal fun Resources.pinnedDedupMessage(result: Result<Int>): String = when (result) {
    is Result.Error -> getString(R.string.memory_pinned_dedup_failed)
    is Result.Success -> if (result.data == 0) {
        getString(R.string.memory_pinned_dedup_none)
    } else {
        getQuantityString(R.plurals.memory_pinned_dedup_done, result.data, result.data)
    }
}

private const val TAB_MEMORIES = 0
private const val TAB_CONSTELLATION = 1
private const val TAB_GROUP_CHAT = 2

private const val SUBVIEW_OVERVIEW = "overview"
private const val SUBVIEW_ALL = "all"
private const val SUBVIEW_FACTS = "fact"
private const val SUBVIEW_SUMMARIES = "summary"
private const val SUBVIEW_TIMELINE = "timeline"
private const val SUBVIEW_EXPERIENCE = "experience"

@Composable
fun MemoryScreen(
    onBack: () -> Unit = {},
    onOpenSettings: () -> Unit = {},
    viewModel: MemoryViewModel = koinViewModel(),
    onOpenSession: (String) -> Unit = {},
    onOpenMessage: (String, String) -> Unit = { session, _ -> onOpenSession(session) },
    onEditProfile: (() -> Unit)? = null,
    onOpenKnowledge: ((String) -> Unit)? = null,
    onOpenPreferences: (() -> Unit)? = null,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val scopes by viewModel.availableScopes.collectAsStateWithLifecycle()
    val spaces by viewModel.availableSpaces.collectAsStateWithLifecycle()
    val selectedScope by viewModel.selectedScope.collectAsStateWithLifecycle()
    val selectedSpace by viewModel.selectedSpaceId.collectAsStateWithLifecycle()
    val importanceFilter by viewModel.importanceFilter.collectAsStateWithLifecycle()
    val timeRangeFilter by viewModel.timeRangeFilter.collectAsStateWithLifecycle()
    val organizing by viewModel.organizeRunning.collectAsStateWithLifecycle()
    val organizeStage by viewModel.organizeStage.collectAsStateWithLifecycle()
    val organizeResult by viewModel.organizeResult.collectAsStateWithLifecycle()
    val dreamStatus by viewModel.dreamStatus.collectAsStateWithLifecycle()
    val dreamRunning by viewModel.dreamRunning.collectAsStateWithLifecycle()
    val dreamResult by viewModel.dreamResult.collectAsStateWithLifecycle()
    val dreamServiceAvailable = remember { viewModel.hasDreamService() }
    val mergeDraft by viewModel.mergeDraft.collectAsStateWithLifecycle()
    val mergeRunning by viewModel.mergeRunning.collectAsStateWithLifecycle()
    val mergeError by viewModel.mergeError.collectAsStateWithLifecycle()

    val archiveRecovery: MemoryDbArchiveRecovery = koinInject()
    val archiveRecoveryScope = rememberCoroutineScope()
    var archiveInfo by remember { mutableStateOf<MemoryDbArchiveRecovery.ArchiveInfo?>(null) }
    var showArchiveRecoveryConfirm by remember { mutableStateOf(false) }
    var archiveRecoveryRunning by remember { mutableStateOf(false) }

    var editItem by remember(selectedScope, selectedSpace, importanceFilter, timeRangeFilter) {
        mutableStateOf<MemoryItem?>(null)
    }
    var revisionTarget by remember(selectedScope, selectedSpace) { mutableStateOf<MemoryItem?>(null) }
    val factRevisions by viewModel.factRevisions.collectAsStateWithLifecycle()
    val revisionKey = revisionTarget?.revisionTarget()
    LaunchedEffect(viewModel, revisionKey) { viewModel.loadFactRevisions(revisionKey) }
    revisionKey?.let { target ->
        val visible = factRevisions?.takeIf { it.target == target }
        FactInspectionSheet(
            target = target,
            history = visible,
            assistantName = scopes.firstOrNull { it.id == target.scope }?.displayName,
            onOpenSource = { source ->
                revisionTarget = null
                val message = source.message
                if (message == null) onOpenSession(source.session) else onOpenMessage(source.session, message)
            },
            onRelated = { id -> revisionTarget = revisionTarget?.copy(id = id.toString()) },
            onRevert = { revisionId -> viewModel.revertFactToRevision(target, revisionId) },
            onDismiss = { revisionTarget = null },
            onCorrect = visible?.inspection?.fact?.let { fact ->
                { currentContent: String ->
                    revisionTarget = null
                    editItem = MemoryItem(
                        id = target.id.toString(), title = memoryItemNameHint(currentContent), content = currentContent,
                        source = "Fact", scope = target.scope, spaceId = target.spaceId, importance = fact.importance,
                    )
                }
            },
        )
    }

    val context = androidx.compose.ui.platform.LocalContext.current
    val localizedResources = LocalResources.current
    val widthClass = rememberWindowWidthClass()
    LaunchedEffect(Unit) {
        val recovered = MemoryLegacyReset.consumeRecovered(context)
        val hadArchive = MemoryLegacyReset.consume(context)
        when {
            recovered != null && recovered > 0 ->
                MuseToast.show(localizedResources.getString(R.string.memory_archive_recovered, recovered))
            hadArchive -> MuseToast.show(localizedResources.getString(R.string.memory_archive_rebuilt_hint))
        }
        archiveInfo = archiveRecovery.availableArchives().maxByOrNull { it.storedVersion }
    }

    var tab by rememberSaveable { mutableIntStateOf(TAB_MEMORIES) }
    var subView by rememberSaveable { mutableStateOf(SUBVIEW_OVERVIEW) }
    var selectedCategory by rememberSaveable { mutableStateOf<String?>(null) }
    var timelineFilter by rememberSaveable { mutableStateOf("all") }
    var constellationFullscreen by remember { mutableStateOf(false) }

    var query by rememberSaveable { mutableStateOf("") }
    var showAbout by remember(selectedScope, selectedSpace) { mutableStateOf(false) }
    var overviewShortcut by rememberSaveable { mutableStateOf(false) }
    var showPinned by remember(selectedScope, selectedSpace) { mutableStateOf(false) }
    var showRecent by remember(selectedScope, selectedSpace) { mutableStateOf(false) }
    var recentItem by remember(selectedScope, selectedSpace) { mutableStateOf<MemoryItem?>(null) }
    var showActions by rememberSaveable { mutableStateOf(false) }
    var showAddFact by remember(selectedScope, selectedSpace, importanceFilter, timeRangeFilter) { mutableStateOf(false) }
    var showFilter by remember(selectedScope, selectedSpace, importanceFilter, timeRangeFilter) { mutableStateOf(false) }
    var showMaintenance by remember(selectedScope, selectedSpace, importanceFilter, timeRangeFilter) { mutableStateOf(false) }
    var importanceItem by remember(selectedScope, selectedSpace, importanceFilter, timeRangeFilter) { mutableStateOf<MemoryItem?>(null) }
    var deleteTarget by remember(selectedScope, selectedSpace, importanceFilter, timeRangeFilter) { mutableStateOf<MemoryItem?>(null) }
    var timelineActionTarget by remember(selectedScope, selectedSpace, importanceFilter, timeRangeFilter) {
        mutableStateOf<TimelineItem?>(null)
    }
    var pendingBulkDelete by remember(selectedScope, selectedSpace, importanceFilter, timeRangeFilter) {
        mutableStateOf<List<MemoryItem>?>(null)
    }

    var selectionMode by remember(selectedScope, selectedSpace, importanceFilter, timeRangeFilter) { mutableStateOf(false) }
    val selectedFactKeys = remember(selectedScope, selectedSpace, importanceFilter, timeRangeFilter) {
        androidx.compose.runtime.mutableStateListOf<String>()
    }

    fun factKeyOf(item: MemoryItem): String = "${item.scope.orEmpty()}|${item.id}"

    fun toggleFactSelection(item: MemoryItem) {
        val key = factKeyOf(item)
        if (selectedFactKeys.contains(key)) selectedFactKeys.remove(key) else selectedFactKeys.add(key)
        if (selectedFactKeys.isEmpty()) selectionMode = false
    }

    fun exitSelection() {
        selectionMode = false
        selectedFactKeys.clear()
    }

    var mergeConfirmPending by remember(selectedScope, selectedSpace) { mutableStateOf(false) }
    var experienceTarget by remember(selectedScope) { mutableStateOf<MemoryItem?>(null) }
    var knowledgeExperience by remember(selectedScope, selectedSpace) { mutableStateOf<MemoryItem?>(null) }
    var historyRefresh by remember(selectedScope, selectedSpace) { mutableStateOf(0) }
    var showAddExperience by remember(selectedScope) { mutableStateOf(false) }
    var groupChatMemoryTarget by remember { mutableStateOf<GroupChatMemoryUiItem?>(null) }
    var showClearGroupChatConfirm by remember { mutableStateOf(false) }

    fun inspectRecent(item: MemoryItem) {
        showRecent = false
        if (item.source == "Fact" && item.revisionTarget() != null) {
            revisionTarget = item
        } else {
            recentItem = item
        }
    }

    val focusManager = LocalFocusManager.current
    fun handleBack() {
        when {
            constellationFullscreen -> constellationFullscreen = false
            selectionMode -> exitSelection()
            tab == TAB_MEMORIES && query.isNotEmpty() -> {
                focusManager.clearFocus()
                query = ""
            }
            overviewShortcut -> {
                overviewShortcut = false
                tab = TAB_MEMORIES
                subView = SUBVIEW_OVERVIEW
            }
            else -> onBack()
        }
    }
    BackHandler(
        enabled = constellationFullscreen || selectionMode || overviewShortcut || (tab == TAB_MEMORIES && query.isNotEmpty()),
        onBack = ::handleBack,
    )

    LaunchedEffect(tab) {
        if (tab == TAB_MEMORIES) viewModel.loadAll(silent = true)
        if (tab == TAB_GROUP_CHAT) {
            viewModel.loadGroupChatMemories()
        }
        if (tab != TAB_CONSTELLATION && constellationFullscreen) {
            constellationFullscreen = false
        }
    }

    LaunchedEffect(query) {
        viewModel.search(query)
    }

    LaunchedEffect(viewModel, localizedResources) {
        viewModel.pinnedDedupResults.collect { result ->
            MuseToast.show(localizedResources.pinnedDedupMessage(result))
        }
    }

    LaunchedEffect(organizeResult) {
        val result = organizeResult ?: return@LaunchedEffect
        if (result.startsWith("done:")) {
            val merged = result.removePrefix("done:").toIntOrNull() ?: 0
            MuseToast.show(
                if (merged == 0) {
                    localizedResources.getString(R.string.memory_organize_stage_no_duplicates)
                } else {
                    localizedResources.getString(R.string.memory_organize_stage_complete, merged)
                },
            )
        } else {
            MuseToast.show(localizedResources.getString(R.string.memory_organize_stage_failed))
        }
        viewModel.consumeOrganizeResult()
    }

    LaunchedEffect(dreamResult) {
        val result = dreamResult ?: return@LaunchedEffect
        when {
            result == "done" -> MuseToast.show(
                "${localizedResources.getString(R.string.memory_dream_title)} · ${localizedResources.getString(R.string.common_done)}",
            )
            result == "restored" -> MuseToast.show(
                "${localizedResources.getString(R.string.memory_dream_rollback)} · ${localizedResources.getString(R.string.common_done)}",
            )
            result == "rejected:compile" -> MuseToast.show(localizedResources.getString(R.string.memory_organize_stage_failed))
            result.startsWith("rejected:") -> {
                val reason = result.removePrefix("rejected:")
                MuseToast.show(localizedResources.getString(R.string.memory_dream_skipped, reason))
            }
        }
        viewModel.consumeDreamResult()
    }

    LaunchedEffect(mergeError) {
        mergeError?.let {
            mergeConfirmPending = false
            MuseToast.show(it)
            viewModel.consumeMergeError()
        }
    }

    LaunchedEffect(mergeDraft) {
        if (mergeDraft == null && mergeConfirmPending) {
            mergeConfirmPending = false
            exitSelection()
        }
    }

    val overviewListState = rememberLazyListState()
    val listState = rememberLazyListState()
    val factListState = rememberLazyListState()
    val summaryListState = rememberLazyListState()
    val timelineListState = rememberLazyListState()
    val experienceListState = rememberLazyListState()
    val searchListState = rememberLazyListState()
    val groupListState = rememberLazyListState()
    val activeFilterCount = listOfNotNull(
        selectedScope,
        selectedSpace.takeIf { it != "default" },
        importanceFilter,
        timeRangeFilter?.takeIf { it != MemoryTimeRange.ALL },
    ).size
    val milestoneDao = koinInject<io.zer0.muse.data.milestone.MilestoneDao>()
    val milestones by remember(milestoneDao) { milestoneDao.observeAll() }.collectAsStateWithLifecycle(initialValue = emptyList())
    val pinnedItems = remember(state.factItems) { state.factItems.filter { it.pinnedAt != null } }
    val emptySearchText = stringResource(R.string.ui106_memory_search_empty)
    val recentActions by produceState(
        emptyList<Ui106MemoryChange>(), selectedScope, selectedSpace, state.factItems, historyRefresh,
    ) {
        value = emptyList()
        value = resultOf { viewModel.readRecentActions(selectedScope, selectedSpace, state.factItems) }
            .onError { _, error -> Logger.w("MemoryScreen", "Could not load recent actions", error) }.getOrNull().orEmpty()
    }
    val recentChanges = remember(state.factItems, state.summaryItems, recentActions) {
        ui106MemoryChanges(state.factItems, state.summaryItems, recentActions)
    }
    val scopeChipLabel = selectedScope?.let { s -> scopes.firstOrNull { it.id == s }?.displayName ?: s }
    val defaultSpaceName = stringResource(R.string.memory_space_default_name)
    val spaceName = spaces.firstOrNull { it.id == selectedSpace }?.name
        ?.let { memorySpaceDisplayName(it, defaultSpaceName) }
        ?: if (selectedSpace == "default") defaultSpaceName else selectedSpace

    MusePageScaffold(
        topBar = {
            if (!(constellationFullscreen && tab == TAB_CONSTELLATION)) {
                MuseTopBar(
                    title = if (selectionMode) {
                        stringResource(R.string.memory_selection_count, selectedFactKeys.size)
                    } else {
                        stringResource(R.string.settings_screen_memory_notification)
                    },
                    onBack = ::handleBack,
                    largeTitle = false,
                    actions = {
                        if (selectionMode) {
                            MemorySelectionActions(
                                selectedCount = selectedFactKeys.size,
                                mergeRunning = mergeRunning,
                                onCancel = { exitSelection() },
                                onMerge = {
                                    val picked = (state.factItems + state.searchResults)
                                        .distinctBy { factKeyOf(it) }
                                        .filter { factKeyOf(it) in selectedFactKeys }
                                    viewModel.prepareMerge(picked)
                                },
                                onDelete = {
                                    val picked = (state.factItems + state.searchResults)
                                        .distinctBy { factKeyOf(it) }
                                        .filter { factKeyOf(it) in selectedFactKeys }
                                    if (picked.isNotEmpty()) pendingBulkDelete = picked
                                },
                            )
                        } else {
                            MuseTactileButton(
                                icon = MuseIcons.moreHorizontal,
                                onClick = { showActions = true },
                                contentDescription = stringResource(R.string.action_more),
                            )
                        }
                    },
                )
            }
        },
    ) { padding ->
        Box(
            modifier = Modifier.fillMaxSize().padding(padding).imePadding(),
            contentAlignment = Alignment.TopCenter,
        ) {
            Column(
                modifier = Modifier
                    .fillPageContent(
                        expanded = widthClass == WindowWidthClass.Expanded && !(constellationFullscreen && tab == TAB_CONSTELLATION),
                        maxWidth = io.zer0.muse.ui.theme.MusePageWidths.memory,
                    ),
            ) {
                if (!constellationFullscreen || tab != TAB_CONSTELLATION) {
                    MemoryPrimaryTabs(
                        selected = tab,
                        onSelect = { next ->
                            if (next != tab) {
                                focusManager.clearFocus()
                                exitSelection()
                                tab = next
                                overviewShortcut = false
                                viewModel.clearErrorTrace()
                            }
                        },
                    )
                    if (tab != TAB_GROUP_CHAT) {
                        Box(Modifier.fillMaxWidth().padding(horizontal = MusePaddings.screen, vertical = MuseSpacing.xs)) {
                            Ui106MemoryScopeRow(
                                scope = scopeChipLabel ?: stringResource(R.string.ui106_memory_all_assistants),
                                space = spaceName,
                                activeFilterCount = activeFilterCount,
                                onClick = { showFilter = true },
                            )
                        }
                        MemoryActiveFiltersRow(
                            scopeLabel = scopeChipLabel,
                            spaceLabel = spaceName.takeIf { selectedSpace != "default" },
                            importance = importanceFilter,
                            timeRange = timeRangeFilter,
                            onClearScope = { viewModel.selectScope(null) },
                            onClearSpace = { viewModel.selectSpace("default") },
                            onClearImportance = { viewModel.selectImportanceFilter(null) },
                            onClearTimeRange = { viewModel.selectTimeRangeFilter(null) },
                            onClearAll = {
                                viewModel.selectScope(null)
                                viewModel.selectSpace("default")
                                viewModel.selectImportanceFilter(null)
                                viewModel.selectTimeRangeFilter(null)
                            },
                        )
                    }
                }

                val memoryError = state.errorTrace
                if (memoryError != null && tab == TAB_MEMORIES) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                            .padding(MusePaddings.screen),
                    ) {
                        MuseErrorStateBox(
                            message = stringResource(R.string.ui106_memory_load_failed),
                            onRetry = { viewModel.loadAll() },
                            onDismiss = { viewModel.clearErrorTrace() },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                } else {
                    when (tab) {
                        TAB_MEMORIES -> Box(modifier = Modifier.fillMaxWidth().weight(1f)) {
                            LazyColumn(
                                state = when {
                                    query.isNotBlank() -> searchListState
                                    subView == SUBVIEW_OVERVIEW -> overviewListState
                                    subView == SUBVIEW_FACTS -> factListState
                                    subView == SUBVIEW_SUMMARIES -> summaryListState
                                    subView == SUBVIEW_TIMELINE -> timelineListState
                                    subView == SUBVIEW_EXPERIENCE -> experienceListState
                                    else -> listState
                                },
                                modifier = Modifier.fillMaxSize(),
                                contentPadding = PaddingValues(bottom = MuseSpacing.xxxl),
                                verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                            ) {
                                item(key = "memory_search") {
                                    MuseSearchField(
                                        query = query,
                                        onQueryChange = {
                                            query = it
                                            exitSelection()
                                        },
                                        placeholder = stringResource(R.string.ui106_memory_search_hint),
                                        minHeight = MusePaddings.touchTarget,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = MusePaddings.screen, vertical = MuseSpacing.xs),
                                    )
                                }

                                item(key = "memory_subviews") {
                                    MemorySubViewStrip(
                                        selected = if (query.isNotBlank()) SUBVIEW_FACTS else subView,
                                        onSelect = {
                                            if (it != subView || query.isNotEmpty()) {
                                                focusManager.clearFocus()
                                                query = ""
                                                exitSelection()
                                                overviewShortcut = false
                                                subView = it
                                            }
                                        },
                                    )
                                }

                                if (query.isBlank() && (subView == SUBVIEW_ALL || subView == SUBVIEW_FACTS)) {
                                    item(key = "memory_category_chips") {
                                        MemoryCategoryFilterRow(
                                            selectedCategory = selectedCategory,
                                            onSelect = {
                                                exitSelection()
                                                selectedCategory = it
                                            },
                                        )
                                    }
                                }

                                if (state.contradictions.isNotEmpty() && query.isBlank() && subView != SUBVIEW_OVERVIEW) {
                                    item(key = "memory_contradictions") {
                                        MemoryContradictionsCard(
                                            contradictions = state.contradictions,
                                            onResolveConflict = { conflict, keepId ->
                                                viewModel.resolveConflict(keepId, conflict)
                                            },
                                            onDismissConflict = viewModel::dismissConflict,
                                        )
                                    }
                                }

                                if (query.isNotBlank()) {
                                    memorySearchOrFilteredList(
                                        items = state.searchResults.takeIf { state.query == query }.orEmpty(),
                                        isLoading = state.isLoading || state.isSearching || state.query != query,
                                        failed = state.query == query && state.searchFailed,
                                        onRetry = { viewModel.search(query) },
                                        scopes = scopes,
                                        spaces = spaces,
                                        emptyText = emptySearchText,
                                        onAdd = { showAddFact = true },
                                        onOpenSession = onOpenSession,
                                        onEdit = { editItem = it },
                                        onDelete = { deleteTarget = it },
                                        onHistory = {
                                            revisionTarget = it
                                        },
                                        onPin = { viewModel.toggleFactPinned(it.id, it.scope) },
                                        onImportance = { importanceItem = it },
                                        selectionMode = selectionMode,
                                        isSelected = { factKeyOf(it) in selectedFactKeys },
                                        onLongPress = {
                                            selectionMode = true
                                            toggleFactSelection(it)
                                        },
                                        onToggleSelect = { toggleFactSelection(it) },
                                    )
                                } else {
                                    when (subView) {
                                        SUBVIEW_OVERVIEW -> {
                                            item(key = "memory_ui106_overview") {
                                                Ui106MemoryOverview(
                                                    state = state,
                                                    changes = recentChanges,
                                                    onAbout = { showAbout = true },
                                                    onTimeline = {
                                                        overviewShortcut = true
                                                        subView = SUBVIEW_TIMELINE
                                                    },
                                                    onExperience = {
                                                        overviewShortcut = true
                                                        subView = SUBVIEW_EXPERIENCE
                                                    },
                                                    onConstellation = {
                                                        overviewShortcut = true
                                                        tab = TAB_CONSTELLATION
                                                        viewModel.clearErrorTrace()
                                                    },
                                                    onRecent = { showRecent = true },
                                                    onChange = ::inspectRecent,
                                                )
                                            }
                                            if (state.contradictions.isNotEmpty() || pinnedItems.isNotEmpty() || state.factsReadFailed) {
                                                item(key = "memory_ui106_review") {
                                                    Ui106MemoryReview(
                                                        conflicts = state.contradictions.size,
                                                        pinned = pinnedItems.size,
                                                        onConflicts = {
                                                            overviewShortcut = true
                                                            subView = SUBVIEW_ALL
                                                        },
                                                        onPinned = { showPinned = true },
                                                    )
                                                }
                                            }
                                        }
                                        SUBVIEW_ALL -> {
                                            val allItems = filterByCategory(
                                                buildMemoryStreamItems(state.factItems, state.summaryItems),
                                                selectedCategory,
                                            )
                                            memoryDateGroupedList(
                                                items = allItems,
                                                isLoading = state.isLoading,
                                                scopes = scopes,
                                                spaces = spaces,
                                                keyPrefix = "all",
                                                onAdd = { showAddFact = true },
                                                onOpenSession = onOpenSession,
                                                onEdit = { editItem = it },
                                                onDelete = { deleteTarget = it },
                                                onHistory = {
                                                    revisionTarget = it
                                                },
                                                onPin = { viewModel.toggleFactPinned(it.id, it.scope) },
                                                onImportance = { importanceItem = it },
                                                selectionMode = selectionMode,
                                                isSelected = { factKeyOf(it) in selectedFactKeys },
                                                onLongPress = {
                                                    selectionMode = true
                                                    toggleFactSelection(it)
                                                },
                                                onToggleSelect = { toggleFactSelection(it) },
                                            )
                                        }
                                        SUBVIEW_FACTS -> {
                                            val facts = filterByCategory(state.factItems, selectedCategory)
                                            memoryDateGroupedList(
                                                items = facts,
                                                isLoading = state.isLoading,
                                                scopes = scopes,
                                                spaces = spaces,
                                                keyPrefix = "facts",
                                                onAdd = { showAddFact = true },
                                                onOpenSession = onOpenSession,
                                                onEdit = { editItem = it },
                                                onDelete = { deleteTarget = it },
                                                onHistory = {
                                                    revisionTarget = it
                                                },
                                                onPin = { viewModel.toggleFactPinned(it.id, it.scope) },
                                                onImportance = { importanceItem = it },
                                                selectionMode = selectionMode,
                                                isSelected = { factKeyOf(it) in selectedFactKeys },
                                                onLongPress = {
                                                    selectionMode = true
                                                    toggleFactSelection(it)
                                                },
                                                onToggleSelect = { toggleFactSelection(it) },
                                            )
                                        }
                                        SUBVIEW_SUMMARIES -> {
                                            memoryDateGroupedList(
                                                items = state.summaryItems,
                                                isLoading = state.isLoading,
                                                scopes = scopes,
                                                spaces = spaces,
                                                keyPrefix = "summary",
                                                onAdd = null,
                                                onOpenSession = onOpenSession,
                                                onEdit = { editItem = it },
                                                onDelete = { deleteTarget = it },
                                                onHistory = {},
                                                onPin = {},
                                                onImportance = {},
                                                selectionMode = false,
                                                isSelected = { false },
                                                onLongPress = {},
                                                onToggleSelect = {},
                                            )
                                        }
                                        SUBVIEW_TIMELINE -> {
                                            val items = buildMemoryStreamItems(
                                                state.factItems,
                                                state.summaryItems + timelineMilestones(milestones, selectedScope, selectedSpace),
                                            )
                                            if (state.isLoading) {
                                                item(key = "timeline_loading") {
                                                    Box(
                                                        Modifier.fillMaxWidth().heightIn(min = 280.dp),
                                                        contentAlignment = Alignment.Center,
                                                    ) {
                                                        MuseLoadingState()
                                                    }
                                                }
                                            } else if (items.isEmpty()) {
                                                item(key = "timeline_empty") {
                                                    Box(
                                                        Modifier.fillMaxWidth().heightIn(min = 280.dp),
                                                        contentAlignment = Alignment.Center,
                                                    ) {
                                                        MuseEmptyState(
                                                            title = stringResource(R.string.memory_center_empty_title),
                                                            subtitle = stringResource(R.string.memory_center_empty_subtitle),
                                                            actionText = stringResource(R.string.memory_add_fact),
                                                            onAction = { showAddFact = true },
                                                        )
                                                    }
                                                }
                                            } else {
                                                memoryStreamTimeline(
                                                    items = items,
                                                    timelineFilter = timelineFilter,
                                                    onTimelineFilter = {
                                                        exitSelection()
                                                        timelineFilter = it
                                                    },
                                                    onOpenActions = { timelineActionTarget = it },
                                                    selection = MemorySelection(
                                                        active = selectionMode,
                                                        isSelected = { factKeyOf(it) in selectedFactKeys },
                                                        onLongPress = {
                                                            selectionMode = true
                                                            toggleFactSelection(it)
                                                        },
                                                        onToggle = { toggleFactSelection(it) },
                                                    ),
                                                )
                                            }
                                        }
                                        SUBVIEW_EXPERIENCE -> {
                                            item(key = "memory_experience_library") {
                                                Box(modifier = Modifier.padding(horizontal = MusePaddings.screen)) {
                                                    if (state.isLoading) {
                                                        MuseLoadingState()
                                                    } else {
                                                        ExperienceLibraryCard(
                                                            items = state.experienceItems.filter { selectedScope == null || it.scope == selectedScope },
                                                            onAdd = { showAddExperience = true },
                                                            onEdit = { experienceTarget = it },
                                                            onDelete = { deleteTarget = it },
                                                            defaultExpanded = true,
                                                            onOpen = { knowledgeExperience = it },
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        TAB_CONSTELLATION -> MemoryConstellationTab(
                            scope = selectedScope,
                            spaceId = selectedSpace,
                            factCount = state.factCount,
                            isFullscreen = constellationFullscreen,
                            onToggleFullscreen = { constellationFullscreen = !constellationFullscreen },
                            onInspect = { node ->
                                revisionTarget = MemoryItem(
                                    id = node.localId.toString(), title = node.title, content = "", source = "Fact",
                                    scope = node.owner, spaceId = selectedSpace,
                                )
                            },
                            onChanged = {
                                viewModel.loadAll(silent = true)
                                historyRefresh += 1
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f),
                        )

                        TAB_GROUP_CHAT -> LazyColumn(
                            state = groupListState,
                            modifier = Modifier.fillMaxWidth().weight(1f),
                            contentPadding = PaddingValues(bottom = MuseSpacing.xxxl),
                            verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                        ) {
                            groupChatMemoryItems(
                                memories = state.groupChatMemories,
                                isLoading = state.groupChatMemoriesLoading,
                                failed = state.groupChatMemoriesFailed,
                                onRetry = viewModel::loadGroupChatMemories,
                                onDelete = { groupChatMemoryTarget = it },
                                onClearAll = { showClearGroupChatConfirm = true },
                            )
                        }
                    }
                }
            }
        }
    }

    if (showPinned) {
        MuseBottomSheet(onDismissRequest = { showPinned = false }) {
            if (pinnedItems.isEmpty() && state.factsReadFailed) {
                Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                    Text(
                        stringResource(R.string.audit07_pinned_read_failed),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Ui106MemoryRow(
                        title = stringResource(R.string.common_retry),
                        icon = MuseIcons.history,
                        onClick = { viewModel.loadAll() },
                    )
                }
            } else if (pinnedItems.isEmpty()) {
                Text(stringResource(R.string.ui106_memory_pinned_empty), style = MaterialTheme.typography.bodyMedium)
            } else {
                PinnedMemorySection(
                    pinnedEntries = pinnedItems.map { item ->
                        io.zer0.memory.pin.PinnedMemoryStore.PinnedEntry(
                            id = factKeyOf(item),
                            content = item.content,
                            createdAt = item.createdAt ?: item.time.orEmpty(),
                            updatedAt = item.pinnedAt ?: item.createdAt ?: item.time.orEmpty(),
                        )
                    },
                    onUnpin = { id ->
                        pinnedItems.singleOrNull { factKeyOf(it) == id }
                            ?.let { viewModel.toggleFactPinned(it.id, it.scope) }
                    },
                    onDelete = { id ->
                        pinnedItems.singleOrNull { factKeyOf(it) == id }?.let {
                            showPinned = false
                            deleteTarget = it
                        }
                    },
                    onDedup = { viewModel.dedupPinnedExact() },
                    failed = state.factsReadFailed,
                    onRetry = { viewModel.loadAll() },
                )
            }
        }
    }

    if (showAbout) {
        val aboutScope = selectedScope ?: "main"
        val assistant = scopes.firstOrNull { it.id == aboutScope }?.displayName
            ?: stringResource(R.string.ui107_memory_personal)
        MemoryAboutSheet(
            viewModel = viewModel,
            owner = MemoryScopeKey(if (aboutScope == "main") "default" else aboutScope, aboutScope, selectedSpace),
            scopeLabel = stringResource(R.string.memory_center_scope_line, assistant, spaceName),
            state = state,
            onEditProfile = onEditProfile?.let { open ->
                {
                    showAbout = false
                    open()
                }
            },
            onOpenPreferences = onOpenPreferences?.let { open ->
                {
                    showAbout = false
                    open()
                }
            },
            onInspectFact = { fact ->
                showAbout = false
                revisionTarget = MemoryItem(
                    id = fact.id.toString(), title = fact.fact, content = fact.fact, source = "Fact",
                    scope = fact.scope, spaceId = fact.spaceId,
                )
            },
            onOpenMessage = onOpenMessage,
            onDismiss = { showAbout = false },
        )
    }

    knowledgeExperience?.let { item ->
        val current = state.experienceItems.firstOrNull { it.id == item.id && it.scope == item.scope }
        if (current != null) {
            MemoryKnowledgeSheet(
                item = current, spaceId = selectedSpace, viewModel = viewModel,
                onOpenDocument = onOpenKnowledge, onOpenSession = onOpenSession,
                onDismiss = { knowledgeExperience = null },
            )
        }
    }

    if (showRecent) {
        Ui106MemoryRecentSheet(
            changes = recentChanges,
            onOpen = ::inspectRecent,
            onDismiss = { showRecent = false },
        )
    }

    recentItem?.let { item ->
        Ui106MemoryRecordSheet(
            item = item,
            onOpenSession = onOpenSession,
            onDismiss = { recentItem = null },
        )
    }

    if (showActions) {
        val experienceView = tab == TAB_MEMORIES && subView == SUBVIEW_EXPERIENCE && query.isBlank()
        MuseBottomSheet(
            onDismissRequest = { showActions = false },
            headerContent = { Ui106MemoryHeading(R.string.action_more) },
        ) {
            Ui106MemoryPanel {
                Column {
                    if (!experienceView || state.isLoading) {
                        Ui106MemoryRow(
                            title = stringResource(
                                if (experienceView) {
                                    R.string.memory_screen_experience_add_dialog_title
                                } else {
                                    R.string.memory_add_fact
                                },
                            ),
                            icon = MuseIcons.plus,
                            onClick = {
                                showActions = false
                                if (experienceView) {
                                    showAddExperience = true
                                } else {
                                    showAddFact = true
                                }
                            },
                        )
                        MuseDivider(startIndent = MuseSpacing.md)
                    }
                    if (pinnedItems.isNotEmpty()) {
                        Ui106MemoryRow(
                            title = stringResource(R.string.memory_pinned_title, pinnedItems.size),
                            icon = MuseIcons.pin,
                            onClick = {
                                showActions = false
                                showPinned = true
                            },
                        )
                        MuseDivider(startIndent = MuseSpacing.md)
                    }
                    Ui106MemoryRow(
                        title = stringResource(R.string.memory_hub_maintenance_title),
                        icon = MuseIcons.wand,
                        supporting = if (organizing || dreamRunning || archiveRecoveryRunning) {
                            stringResource(R.string.ui106_memory_maintenance_busy)
                        } else {
                            null
                        },
                        onClick = {
                            showActions = false
                            showMaintenance = true
                        },
                    )
                    MuseDivider(startIndent = MuseSpacing.md)
                    Ui106MemoryRow(
                        title = stringResource(R.string.settings_memory_page_title),
                        icon = MuseIcons.sliders,
                        onClick = {
                            showActions = false
                            onOpenSettings()
                        },
                    )
                }
            }
        }
    }

    if (showClearGroupChatConfirm) {
        ConfirmDeleteDialog(
            title = stringResource(R.string.memory_group_chat_clear_confirm_title),
            itemName = stringResource(R.string.memory_group_chat_clear_item_name),
            consequence = stringResource(R.string.memory_group_chat_clear_consequence),
            onConfirm = {
                showClearGroupChatConfirm = false
                viewModel.clearAllGroupChatMemories()
            },
            onDismiss = { showClearGroupChatConfirm = false },
        )
    }

    editItem?.let { item ->
        FactEditDialog(
            title = stringResource(
                if (item.source == "Summary") R.string.memory_screen_edit_summary else R.string.memory_screen_edit_fact,
            ),
            initialContent = item.content,
            statusNote = memoryStatusNote(item),
            onDismiss = { editItem = null },
            onConfirm = { content, onSaved ->
                routeMemoryItemAction(
                    item = item,
                    onFact = { factId, scope ->
                        val target = item.revisionTarget()
                        if (target == null) {
                            viewModel.editFact(factId, content, scope, onSaved)
                        } else {
                            viewModel.correctFact(target, item.content, content, onSaved)
                        }
                    },
                    onSummary = { sessionId -> viewModel.editSummary(sessionId, content, onSaved) },
                    onCompile = { sectionKey ->
                        viewModel.editCompile(sectionKey, content, onSaved)
                    },
                    onExperience = { onSaved(false) },
                    onUnsupported = { onSaved(false) },
                )
            },
        )
    }

    if (showAddFact) {
        AddFactDialog(
            onDismiss = { showAddFact = false },
            onConfirm = viewModel::addFact,
        )
    }

    if (showAddExperience) {
        ExperienceEditDialog(
            title = stringResource(R.string.memory_screen_experience_add_dialog_title),
            initialTitle = "",
            initialContent = "",
            initialCategory = "",
            initialTags = "",
            onDismiss = { showAddExperience = false },
            onConfirm = { newTitle, content, category, tags, onResult ->
                viewModel.addExperience(newTitle, content, category, tags, onResult)
            },
        )
    }

    experienceTarget?.let { item ->
        ExperienceEditDialog(
            title = stringResource(R.string.memory_screen_experience_edit_title),
            initialTitle = item.title,
            initialContent = item.content,
            initialCategory = item.category.orEmpty(),
            initialTags = item.tags.joinToString(", "),
            onDismiss = { experienceTarget = null },
            onConfirm = { newTitle, content, category, tags, onResult ->
                viewModel.editExperience(item.id, newTitle, content, category, tags, onResult)
            },
        )
    }

    groupChatMemoryTarget?.let { mem ->
        ConfirmDeleteDialog(
            title = stringResource(R.string.memory_group_chat_delete_confirm_title),
            itemName = mem.groupChatName,
            consequence = stringResource(R.string.memory_group_chat_delete_consequence),
            onConfirm = {
                groupChatMemoryTarget = null
                viewModel.deleteGroupChatMemory(mem.id)
            },
            onDismiss = { groupChatMemoryTarget = null },
        )
    }

    if (showArchiveRecoveryConfirm) {
        MuseDialog(
            onDismissRequest = { if (!archiveRecoveryRunning) showArchiveRecoveryConfirm = false },
            title = stringResource(R.string.memory_archive_recovery_confirm_title),
            content = { Text(stringResource(R.string.memory_archive_recovery_confirm)) },
            confirmText = stringResource(R.string.memory_archive_recovery_action),
            onConfirm = {
                showArchiveRecoveryConfirm = false
                archiveRecoveryRunning = true
                archiveRecoveryScope.launch {
                    val result = archiveRecovery.restoreLatestIfEmpty()
                    result.onSuccess { report ->
                        archiveInfo = null
                        viewModel.loadAll(silent = true)
                        MuseToast.show(localizedResources.getString(R.string.memory_archive_recovery_done, report.totalRows))
                    }.onFailure { error ->
                        MuseToast.show(localizedResources.getString(R.string.memory_archive_recovery_failed, error.message ?: ""))
                    }
                    archiveRecoveryRunning = false
                }
            },
            dismissText = stringResource(R.string.common_cancel),
            onDismiss = { if (!archiveRecoveryRunning) showArchiveRecoveryConfirm = false },
        )
    }

    importanceItem?.let { item ->
        ImportanceSelectDialog(
            currentImportance = item.importance,
            onDismiss = { importanceItem = null },
            onSelect = { importance ->
                viewModel.setFactImportance(item.id, importance, item.scope)
                importanceItem = null
            },
        )
    }

    deleteTarget?.let { item ->
        ConfirmDeleteDialog(
            title = stringResource(R.string.memory_delete_confirm_title),
            itemName = item.title.ifBlank { item.content },
            consequence = stringResource(R.string.memory_delete_consequence),
            onConfirm = {
                routeMemoryItemAction(
                    item = item,
                    onFact = viewModel::deleteFact,
                    onSummary = viewModel::deleteSummary,
                    onCompile = { sectionKey -> viewModel.deleteCompile(sectionKey) },
                    onExperience = { id -> viewModel.deleteExperience(id) },
                    onUnsupported = {},
                )
                deleteTarget = null
            },
            onDismiss = { deleteTarget = null },
        )
    }

    timelineActionTarget?.let { target ->
        val item = (if (target.source == "Fact") state.factItems else state.summaryItems)
            .firstOrNull { it.source == target.source && it.id == target.itemId && it.scope == target.scope }
        TimelineItemActions(
            target = target,
            onInspect = item?.let { record ->
                {
                    timelineActionTarget = null
                    inspectRecent(record)
                }
            },
            onSelectMultiple = if (target.source == "Fact") {
                { routable ->
                    timelineActionTarget = null
                    selectionMode = true
                    toggleFactSelection(routable)
                }
            } else {
                null
            },
            onDelete = { routable ->
                routeMemoryItemAction(
                    item = routable,
                    onFact = viewModel::deleteFact,
                    onSummary = viewModel::deleteSummary,
                    onCompile = { sectionKey -> viewModel.deleteCompile(sectionKey) },
                    onExperience = { id -> viewModel.deleteExperience(id) },
                    onUnsupported = {},
                )
                timelineActionTarget = null
            },
            onDismiss = { timelineActionTarget = null },
        )
    }

    pendingBulkDelete?.let { targets ->
        var deleting by remember(selectedScope, selectedSpace) { mutableStateOf(false) }
        var failed by remember(selectedScope, selectedSpace) { mutableStateOf(false) }
        MemoryBulkDeleteDialog(
            count = targets.size,
            deleting = deleting,
            failed = failed,
            onConfirm = {
                if (!deleting) {
                    deleting = true
                    failed = false
                    viewModel.deleteFacts(targets) { remaining ->
                        deleting = false
                        failed = remaining.isNotEmpty()
                        pendingBulkDelete = remaining.takeIf { failed }
                        if (failed) {
                            selectedFactKeys.retainAll(remaining.map(::factKeyOf).toSet())
                        } else {
                            exitSelection()
                        }
                    }
                }
            },
            onDismiss = { if (!deleting) pendingBulkDelete = null },
        )
    }

    mergeDraft?.let { draft ->
        MemoryMergeDialog(
            draft = draft,
            running = mergeRunning,
            onCancel = {
                mergeConfirmPending = false
                viewModel.cancelMerge()
            },
            onConfirm = { edited ->
                mergeConfirmPending = true
                viewModel.confirmMerge(edited)
            },
        )
    }

    if (showFilter) {
        MemoryMultiFilterSheet(
            scopes = scopes,
            spaces = spaces,
            selectedScope = selectedScope,
            selectedSpace = selectedSpace,
            importanceFilter = importanceFilter,
            timeRangeFilter = timeRangeFilter,
            onApply = { scopeVal, spaceVal, impVal, timeVal ->
                if (scopeVal != selectedScope) viewModel.selectScope(scopeVal)
                if (spaceVal != selectedSpace) viewModel.selectSpace(spaceVal)
                if (impVal != importanceFilter) viewModel.selectImportanceFilter(impVal)
                if (timeVal != timeRangeFilter) viewModel.selectTimeRangeFilter(timeVal)
            },
            onDismiss = { showFilter = false },
        )
    }

    if (showMaintenance) {
        MemoryMaintenanceSheet(
            organizing = organizing,
            organizeStage = organizeStage,
            dreamAvailable = dreamServiceAvailable,
            dreamRunning = dreamRunning,
            dreamLastRevisionId = dreamStatus?.lastRevisionId,
            dreamLastError = dreamStatus?.lastError,
            archiveInfo = archiveInfo,
            archiveRunning = archiveRecoveryRunning,
            onOrganize = viewModel::organizeMemory,
            onStartDream = viewModel::startDream,
            onRestoreDream = { id -> viewModel.restoreDream(id) },
            onOpenArchiveConfirm = { showArchiveRecoveryConfirm = true },
            onDismiss = { showMaintenance = false },
        )
    }
}

@Composable
private fun MemoryPrimaryTabs(selected: Int, onSelect: (Int) -> Unit) {
    val tabs = listOf(
        stringResource(R.string.memory_hub_tab_memories),
        stringResource(R.string.memory_hub_tab_constellation),
        stringResource(R.string.memory_hub_tab_group),
    )
    MusePageTabs(
        tabs = tabs,
        selectedIndex = selected,
        onSelect = onSelect,
        modifier = Modifier.padding(horizontal = MuseSpacing.sm),
    )
}

@Composable
private fun MemorySubViewStrip(selected: String, onSelect: (String) -> Unit) {
    val views = listOf(
        SUBVIEW_OVERVIEW to R.string.ui106_memory_overview,
        SUBVIEW_TIMELINE to R.string.memory_hub_view_timeline,
        SUBVIEW_ALL to R.string.memory_hub_view_all,
        SUBVIEW_FACTS to R.string.memory_hub_view_facts,
        SUBVIEW_SUMMARIES to R.string.memory_hub_view_summaries,
        SUBVIEW_EXPERIENCE to R.string.memory_hub_view_experience,
    )
    MusePageTabs(
        tabs = views.map { (_, labelRes) -> stringResource(labelRes) },
        selectedIndex = views.indexOfFirst { (key, _) -> key == selected },
        onSelect = { onSelect(views[it].first) },
        modifier = Modifier.padding(horizontal = MuseSpacing.sm),
    )
}

@Composable
private fun MemoryCategoryFilterRow(selectedCategory: String?, onSelect: (String?) -> Unit) {
    Row(
        modifier = Modifier.selectableGroup()
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = MusePaddings.screen),
        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
    ) {
        MuseChip(
            chipRole = MuseChipRole.RadioButton,
            selected = selectedCategory == null,
            onClick = { onSelect(null) },
            label = stringResource(R.string.memory_hub_view_all),
        )
        MEMORY_STANDARD_CATEGORIES.forEach { cat ->
            MuseChip(
                chipRole = MuseChipRole.RadioButton,
                selected = selectedCategory == cat,
                onClick = { onSelect(if (selectedCategory == cat) null else cat) },
                label = memoryCategoryLabel(cat),
            )
        }
    }
}

private fun filterByCategory(items: List<MemoryItem>, category: String?): List<MemoryItem> {
    if (category.isNullOrBlank()) return items
    val target = category.lowercase()
    return items.filter { (it.category?.lowercase() ?: "general") == target }
}

private fun LazyListScope.memorySearchOrFilteredList(
    failed: Boolean,
    onRetry: () -> Unit,
    items: List<MemoryItem>,
    isLoading: Boolean,
    scopes: List<ScopeOption>,
    spaces: List<MemorySpaceEntity>,
    emptyText: String,
    onAdd: () -> Unit,
    onOpenSession: (String) -> Unit,
    onEdit: (MemoryItem) -> Unit,
    onDelete: (MemoryItem) -> Unit,
    onHistory: (MemoryItem) -> Unit,
    onPin: (MemoryItem) -> Unit,
    onImportance: (MemoryItem) -> Unit,
    selectionMode: Boolean,
    isSelected: (MemoryItem) -> Boolean,
    onLongPress: (MemoryItem) -> Unit,
    onToggleSelect: (MemoryItem) -> Unit,
) {
    if (failed) {
        item(key = "search_failure") {
            MuseErrorStateBox(
                message = stringResource(R.string.common_load_failed),
                onRetry = onRetry,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
        return
    }
    if (isLoading) {
        item(key = "search_loading") {
            Box(Modifier.fillMaxWidth().heightIn(min = 240.dp), contentAlignment = Alignment.Center) {
                MuseLoadingState()
            }
        }
        return
    }
    if (items.isEmpty()) {
        item(key = "search_empty") {
            Box(Modifier.fillMaxWidth().heightIn(min = 240.dp).padding(MuseSpacing.xxl), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(MuseSpacing.md)) {
                    Text(
                        text = emptyText,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                    MuseCapsuleButton(
                        text = stringResource(R.string.memory_add_fact),
                        onClick = onAdd,
                        variant = IosCapsuleButtonVariant.Secondary,
                        leadingIcon = MuseIcons.plus,
                        fillWidth = false,
                    )
                }
            }
        }
        return
    }
    memoryDateGroupedList(
        items = items,
        isLoading = false,
        scopes = scopes,
        spaces = spaces,
        keyPrefix = "search",
        onAdd = onAdd,
        onOpenSession = onOpenSession,
        onEdit = onEdit,
        onDelete = onDelete,
        onHistory = onHistory,
        onPin = onPin,
        onImportance = onImportance,
        selectionMode = selectionMode,
        isSelected = isSelected,
        onLongPress = onLongPress,
        onToggleSelect = onToggleSelect,
    )
}

private fun LazyListScope.memoryDateGroupedList(
    items: List<MemoryItem>,
    isLoading: Boolean,
    scopes: List<ScopeOption>,
    spaces: List<MemorySpaceEntity>,
    keyPrefix: String,
    onAdd: (() -> Unit)?,
    onOpenSession: (String) -> Unit,
    onEdit: (MemoryItem) -> Unit,
    onDelete: (MemoryItem) -> Unit,
    onHistory: (MemoryItem) -> Unit,
    onPin: (MemoryItem) -> Unit,
    onImportance: (MemoryItem) -> Unit,
    selectionMode: Boolean,
    isSelected: (MemoryItem) -> Boolean,
    onLongPress: (MemoryItem) -> Unit,
    onToggleSelect: (MemoryItem) -> Unit,
) {
    if (isLoading) {
        item(key = "${keyPrefix}_loading") {
            Box(Modifier.fillMaxWidth().heightIn(min = 260.dp), contentAlignment = Alignment.Center) {
                MuseLoadingState()
            }
        }
        return
    }
    if (items.isEmpty()) {
        item(key = "${keyPrefix}_empty") {
            Box(Modifier.fillMaxWidth().heightIn(min = 260.dp), contentAlignment = Alignment.Center) {
                MuseEmptyState(
                    title = stringResource(R.string.memory_center_empty_title),
                    subtitle = stringResource(R.string.memory_center_empty_subtitle),
                    actionText = if (onAdd != null) stringResource(R.string.memory_add_fact) else null,
                    onAction = onAdd,
                )
            }
        }
        return
    }

    items.groupBy { (it.createdAt ?: it.time.orEmpty()).take(10) }.forEach { (day, dayItems) ->
        if (day.isNotBlank()) {
            item(key = "${keyPrefix}_day_$day") {
                Text(
                    text = day,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = MusePaddings.screen, vertical = MuseSpacing.xs),
                )
            }
        }
        items(dayItems, key = { "${keyPrefix}_${it.source}_${it.scope.orEmpty()}_${it.id}" }) { item ->
            Box(modifier = museAnimateItem().padding(horizontal = MusePaddings.screen)) {
                val defaultSpaceName = stringResource(R.string.memory_space_default_name)
                val sourceMeta = if (item.source == "Summary") {
                    val assistantName = scopes.firstOrNull { it.id == item.scope }?.displayName ?: item.scope.orEmpty()
                    val spaceName = memorySpaceDisplayName(
                        spaces.firstOrNull { it.id == item.spaceId }?.name ?: item.spaceId.orEmpty(),
                        defaultSpaceName,
                    )
                    stringResource(R.string.memory_conversation_meta, assistantName, spaceName)
                } else {
                    null
                }
                val isFact = item.source == "Fact"
                MemoryFactRow(
                    item = item,
                    sourceMeta = sourceMeta,
                    onOpenSession = if (item.sessionId != null) onOpenSession else null,
                    onEdit = { onEdit(item) },
                    onDelete = { onDelete(item) },
                    onHistory = if (isFact) ({ onHistory(item) }) else null,
                    onPin = if (isFact) ({ onPin(item) }) else null,
                    onImportance = if (isFact) ({ onImportance(item) }) else null,
                    selectionMode = selectionMode && isFact,
                    isSelected = isSelected(item),
                    onLongPress = if (isFact) ({ onLongPress(item) }) else null,
                    onToggleSelect = if (isFact) ({ onToggleSelect(item) }) else null,
                )
            }
        }
    }
}

private fun LazyListScope.groupChatMemoryItems(
    memories: List<GroupChatMemoryUiItem>,
    isLoading: Boolean,
    failed: Boolean,
    onRetry: () -> Unit,
    onDelete: (GroupChatMemoryUiItem) -> Unit,
    onClearAll: () -> Unit,
) {
    if (failed) {
        item(key = "group_chat_memory_failed") {
            MuseErrorStateBox(message = stringResource(R.string.memory_graph_load_failed), onRetry = onRetry)
        }
        if (memories.isEmpty()) return
    }
    if (isLoading && memories.isEmpty()) {
        item(key = "group_chat_memory_loading") {
            Box(Modifier.fillMaxWidth().heightIn(min = 240.dp), contentAlignment = Alignment.Center) {
                MuseLoadingState()
            }
        }
        return
    }
    if (memories.isEmpty()) {
        item(key = "group_chat_memory_empty") {
            Box(Modifier.fillMaxWidth().heightIn(min = 240.dp), contentAlignment = Alignment.Center) {
                MuseEmptyState(
                    title = stringResource(R.string.memory_group_chat_empty_title),
                    subtitle = stringResource(R.string.memory_group_chat_empty_subtitle),
                )
            }
        }
        return
    }
    item(key = "group_chat_memory_header") {
        Text(
            text = stringResource(R.string.memory_group_chat_count, memories.size),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = MusePaddings.screen),
        )
    }
    items(memories, key = { "gc_mem_${it.id}" }) { mem ->
        Box(
            modifier = museAnimateItem().padding(horizontal = MusePaddings.screen, vertical = MuseSpacing.xs),
        ) {
            MuseSurface(
                modifier = Modifier.fillMaxWidth(),
                shape = MuseShapes.extraLarge,
                color = MaterialTheme.colorScheme.surface,
                border = androidx.compose.foundation.BorderStroke(
                    io.zer0.muse.ui.theme.MuseBorderWidth.hairline,
                    MaterialTheme.colorScheme.outlineVariant,
                ),
            ) {
                Column(modifier = Modifier.padding(MusePaddings.cardInner)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = mem.groupChatName,
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = stringResource(R.string.memory_group_chat_meta, mem.assistantName, mem.timeText),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        MuseTactileButton(
                            icon = MuseIcons.trash,
                            onClick = { onDelete(mem) },
                            contentDescription = stringResource(R.string.common_delete),
                            tint = MaterialTheme.colorScheme.error,
                        )
                    }
                    Text(
                        text = mem.summary,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = MuseSpacing.smTight),
                    )
                }
            }
        }
    }
    item(key = "group_chat_memory_clear") {
        Ui106MemoryPanel(modifier = Modifier.padding(horizontal = MusePaddings.screen)) {
            Ui106MemoryRow(
                title = stringResource(R.string.memory_group_chat_clear_confirm_title),
                icon = MuseIcons.trash,
                destructive = true,
                onClick = onClearAll,
            )
        }
    }
}

/** 记忆星座全屏容器：脱离 LazyColumn 独占剩余视口，支持全文检视与连线确认/删除。 */
@Composable
private fun MemoryConstellationTab(
    scope: String?,
    spaceId: String,
    factCount: Int,
    isFullscreen: Boolean,
    onToggleFullscreen: () -> Unit,
    onInspect: (MemoryGraphNode) -> Unit,
    onChanged: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val graphViewModel: MemoryGraphViewModel = koinViewModel()
    val graphState by graphViewModel.state.collectAsStateWithLifecycle()
    val graphSaveFailed = stringResource(R.string.memory_settings_retry)
    val rebuildStartedText = stringResource(R.string.memory_graph_rebuild_started)
    val settings = koinInject<io.zer0.muse.data.SettingsRepository>()
    val loadedGraphConfig by settings.memoryGraphConfigFlow.collectAsStateWithLifecycle(initialValue = null)
    val graphConfig = loadedGraphConfig ?: return
    var showGraphSettings by remember(scope, spaceId) { mutableStateOf(false) }
    var graphEditTarget by remember(scope, spaceId) { mutableStateOf<Pair<MemoryGraphNode, String>?>(null) }
    var graphDeleteTarget by remember(scope, spaceId) { mutableStateOf<MemoryGraphNode?>(null) }
    val missing = stringResource(R.string.assistant_detail_memory_edit_missing)
    val mixedScope = stringResource(R.string.memory_link_owner_mismatch)
    val ioScope = rememberCoroutineScope()

    LaunchedEffect(scope, spaceId) { graphViewModel.load(scope, spaceId) }
    LaunchedEffect(graphState.nodes, graphState.isLoading, scope, spaceId) {
        if (!graphState.isLoading && graphState.scope == scope && graphState.spaceId == spaceId) onChanged()
    }
    LaunchedEffect(scope, spaceId, graphConfig.edgeBuildFrequency) {
        if (graphConfig.edgeBuildFrequency == io.zer0.muse.data.EdgeBuildFrequency.ON_OPEN) {
            graphViewModel.rebuildEdges(scope, spaceId, graphConfig.aiEnhanceEnabled)
        }
    }

    val containerModifier = if (isFullscreen) {
        modifier
    } else {
        modifier.padding(horizontal = MusePaddings.screen, vertical = MuseSpacing.xs)
    }

    Box(modifier = containerModifier) {
        when {
            graphState.isLoading || graphState.scope != scope || graphState.spaceId != spaceId -> Box(
                Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center,
            ) {
                MuseLoadingState()
            }
            graphState.error != null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(stringResource(R.string.memory_graph_load_failed))
            }
            graphState.nodes.isEmpty() -> Box(Modifier.fillMaxSize().padding(MuseSpacing.xl), contentAlignment = Alignment.Center) {
                Text(
                    text = stringResource(
                        if (factCount == 0) R.string.memory_center_constellation_empty else R.string.memory_center_filter_empty,
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
            else -> MemoryGraphView(
                state = graphState,
                modifier = Modifier.fillMaxSize(),
                onNodeAction = { node, action ->
                    when (action) {
                        NodeAction.EDIT -> graphViewModel.loadFactContent(node.localId, node.owner) { full ->
                            if (full == null) MuseToast.show(missing)
                            graphEditTarget = full?.let { node to it }
                        }
                        NodeAction.DELETE -> graphDeleteTarget = node
                        NodeAction.PIN -> graphViewModel.togglePin(node.localId, node.owner, spaceId)
                        NodeAction.LINK -> Unit
                    }
                },
                onEdgeAction = { edge, action ->
                    when (action) {
                        EdgeAction.CONFIRM -> graphViewModel.confirmEdge(edge.localId, edge.owner, spaceId)
                        EdgeAction.DELETE -> graphViewModel.deleteEdge(edge.localId, edge.owner, spaceId)
                    }
                },
                onManualLink = { src, tgt, type ->
                    if (src.owner == tgt.owner) {
                        graphViewModel.addManualEdge(src.localId, tgt.localId, type, src.owner, spaceId)
                    } else {
                        MuseToast.show(mixedScope)
                    }
                },
                onLoadFullContent = { factId, onLoaded ->
                    val node = graphState.nodes.firstOrNull { it.factId == factId }
                    if (node == null) onLoaded(null) else graphViewModel.loadFactContent(node.localId, node.owner, onLoaded)
                },
                onRebuildEdges = {
                    graphViewModel.rebuildEdges(scope, spaceId, graphConfig.aiEnhanceEnabled)
                    MuseToast.show(rebuildStartedText)
                },
                onOpenSettings = { showGraphSettings = true },
                onInspectNode = onInspect,
                isFullscreen = isFullscreen,
                onToggleFullscreen = onToggleFullscreen,
            )
        }
    }

    if (showGraphSettings) {
        MemoryGraphSettingsDialog(
            config = graphConfig,
            onDismiss = { showGraphSettings = false },
            onSave = { updated ->
                ioScope.launch {
                    val saved = io.zer0.common.resultOf { settings.saveMemoryGraphConfig(updated) }
                    if (saved.isSuccess) showGraphSettings = false else MuseToast.show(graphSaveFailed)
                }
            },
            onRebuildNow = { draft ->
                graphViewModel.rebuildEdges(scope, spaceId, draft.aiEnhanceEnabled)
                showGraphSettings = false
                MuseToast.show(rebuildStartedText)
            },
        )
    }

    graphDeleteTarget?.let { node ->
        ConfirmDeleteDialog(
            title = stringResource(R.string.memory_delete_confirm_title),
            itemName = node.title,
            consequence = stringResource(R.string.memory_delete_consequence),
            onConfirm = {
                graphDeleteTarget = null
                graphViewModel.deleteNode(node.localId, node.owner, spaceId)
            },
            onDismiss = { graphDeleteTarget = null },
        )
    }

    graphEditTarget?.let { (node, content) ->
        FactEditDialog(
            title = stringResource(R.string.memory_screen_edit_fact),
            initialContent = content,
            onDismiss = { graphEditTarget = null },
            onConfirm = { text, onSaved ->
                graphViewModel.editNode(node.localId, text, node.owner, spaceId, expected = content, onResult = onSaved)
            },
        )
    }
}
