package io.zer0.muse.ui.common

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.memory.runtime.ConversationMemoryAuthorization
import io.zer0.muse.R
import io.zer0.muse.data.BriefingConversations
import io.zer0.muse.data.BriefingLocalEvidenceContent
import io.zer0.muse.data.BriefingPlacement
import io.zer0.muse.data.BriefingSource
import io.zer0.muse.data.DailyBriefingRecord
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.Ui107DailyInterestScope
import io.zer0.muse.data.Ui107DailyInterests
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.assistant.openingOwner
import io.zer0.muse.data.ui107DailyActionId
import io.zer0.muse.schedule.DailySummaryService
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseBottomSheet
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseChoiceRow
import io.zer0.muse.ui.common.form.MuseSelectionGroup
import io.zer0.muse.ui.common.form.MuseTextAction
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.form.MuseTwoPageTabs
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.navigation.MuseTopBar
import io.zer0.muse.ui.common.navigation.MuseTopBarIconButton
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.common.surface.MusePageScaffold
import io.zer0.muse.ui.common.surface.MuseSurface
import io.zer0.muse.ui.theme.LocalIsDarkTheme
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseButtonSize
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePageWidths
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.accentColors
import io.zer0.muse.ui.theme.drawerNavLabel
import io.zer0.muse.ui.theme.labelMediumStrong
import io.zer0.muse.ui.theme.labelSmallStrong
import io.zer0.muse.ui.theme.largeCard
import io.zer0.muse.ui.theme.pill
import io.zer0.muse.ui.theme.semiLarge
import io.zer0.muse.ui.theme.tiny
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import io.zer0.muse.data.primaryLocale

internal const val BRIEFING_CORNER_PEEK_TAG = "briefing-corner-peek"

/**
 * 助手首页底部微倾叠纸入口卡：双层轻倾纸张轮廓 + 未读数胶囊，一触翻开「今日拾光」。
 */
@Composable
internal fun BriefingCornerPeekCard(
    latestDate: String?,
    unreadCount: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val accent = MaterialTheme.accentColors.accent
    val title = stringResource(R.string.daily_briefing_title)
    val unreadLabel = stringResource(R.string.daily_briefing_unread)
    val subtitle = latestDate?.let { briefingDateLabel(it, FormatStyle.MEDIUM) }
        ?: stringResource(R.string.briefing_corner_peek_subtitle)
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = MuseSpacing.xs),
    ) {
        MuseSurface(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = MuseIconSizes.touchTarget)
                .testTag(BRIEFING_CORNER_PEEK_TAG)
                .clip(MuseShapes.largeCard)
                .clickable(role = Role.Button, onClick = onClick)
                .semantics { if (unreadCount > 0) stateDescription = unreadLabel },
            shape = MuseShapes.largeCard,
            color = colors.surface,
            border = BorderStroke(MuseBorderWidth.hairline, colors.outlineVariant),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = MuseSpacing.md, vertical = MuseSpacing.mdTight),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(MuseSpacing.md),
            ) {
                Box(
                    modifier = Modifier
                        .size(MuseIconSizes.iconLarge)
                        .clip(CircleShape)
                        .background(colors.surfaceContainer),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = MuseIcons.fileText,
                        contentDescription = null,
                        tint = if (unreadCount > 0) accent else colors.onSurfaceVariant,
                        modifier = Modifier.size(MuseIconSizes.iconSmall),
                    )
                }
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(MuseSpacing.xxs),
                ) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleSmall,
                        color = colors.onSurface,
                        maxLines = 1,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    )
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                        maxLines = 1,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    )
                }
                if (unreadCount > 0) {
                    Box(
                        modifier = Modifier
                            .clip(MuseShapes.pill)
                            .background(colors.surfaceContainerHigh)
                            .border(MuseBorderWidth.hairline, accent, MuseShapes.pill)
                            .padding(horizontal = MuseSpacing.sm, vertical = MuseSpacing.xxs),
                    ) {
                        Text(
                            text = stringResource(R.string.briefing_corner_peek_unread_count, unreadCount),
                            style = MaterialTheme.typography.labelSmallStrong,
                            color = accent,
                            maxLines = 1,
                        )
                    }
                }
                Icon(
                    imageVector = MuseIcons.chevronRight,
                    contentDescription = null,
                    tint = colors.onSurfaceVariant,
                    modifier = Modifier.size(MuseIconSizes.iconSmallTiny),
                )
            }
        }
    }
}

@Composable
internal fun DailyBriefingEntry(
    latestDate: String?,
    unread: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    inCard: Boolean = false,
) {
    val colors = MaterialTheme.colorScheme
    val unreadLabel = stringResource(R.string.daily_briefing_unread)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = MuseIconSizes.touchTarget)
            .then(if (inCard) Modifier else Modifier.clip(MuseShapes.small))
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { if (unread) stateDescription = unreadLabel }
            .padding(
                horizontal = if (inCard) MuseSpacing.lg else MuseSpacing.xs,
                vertical = if (inCard) MuseSpacing.md else MuseSpacing.smTight,
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (inCard) MuseSpacing.sm else MuseSpacing.md),
    ) {
        if (inCard) {
            Icon(
                imageVector = MuseIcons.fileText,
                contentDescription = null,
                tint = if (unread) MaterialTheme.accentColors.accent else colors.onSurfaceVariant,
                modifier = Modifier.size(MuseIconSizes.iconMedium),
            )
        } else {
            Icon(
                imageVector = MuseIcons.fileText,
                contentDescription = null,
                tint = colors.onSurface,
                modifier = Modifier.size(MuseIconSizes.iconMedium),
            )
        }
        val title = stringResource(R.string.daily_briefing_title)
        val date = latestDate?.let { briefingDateLabel(it, FormatStyle.SHORT) }
        val titleStyle = if (inCard) MaterialTheme.typography.titleSmall else MaterialTheme.typography.drawerNavLabel
        val dateStyle = if (inCard) MaterialTheme.typography.labelMedium else MaterialTheme.typography.labelSmall
        val measurer = androidx.compose.ui.text.rememberTextMeasurer()
        androidx.compose.foundation.layout.BoxWithConstraints(Modifier.weight(1f)) {
            val required = measurer.measure(title, titleStyle, maxLines = 1).size.width +
                (date?.let { measurer.measure(it, dateStyle, maxLines = 1).size.width } ?: 0) +
                with(androidx.compose.ui.platform.LocalDensity.current) { MuseSpacing.sm.roundToPx() }
            if (date != null && required <= constraints.maxWidth) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(title, style = titleStyle, color = colors.onSurface, maxLines = 1)
                    Text(date, style = dateStyle, color = colors.onSurfaceVariant, maxLines = 1)
                }
            } else {
                Column {
                    Text(title, style = titleStyle, color = colors.onSurface)
                    if (date != null) Text(date, style = dateStyle, color = colors.onSurfaceVariant)
                }
            }
        }
        if (unread) {
            Box(
                Modifier
                    .size(MuseSpacing.smTight)
                    .background(MaterialTheme.accentColors.accent, CircleShape),
            )
        }
        if (inCard) {
            Icon(
                imageVector = MuseIcons.chevronRight,
                contentDescription = null,
                tint = colors.onSurfaceVariant,
                modifier = Modifier.size(MuseIconSizes.iconSmallTiny),
            )
        }
    }
}

@Composable
internal fun DailyBriefingScreen(
    onBack: () -> Unit,
    onOpenMemorySettings: () -> Unit,
    onOpenScheduleSettings: () -> Unit,
    onOpenConversation: suspend (String, String?, DailyBriefingRecord?, suspend () -> Boolean) -> Boolean,
    settings: SettingsRepository = koinInject(),
    assistantRepository: AssistantRepository = koinInject(),
    conversations: BriefingConversations = koinInject(),
    summaryService: DailySummaryService = koinInject(),
    onOpenDiscussion: (suspend (String, String, suspend () -> Boolean) -> Boolean)? = null,
) {
    val records by settings.dailyBriefingsFlow.collectAsStateWithLifecycle(initialValue = null)
    val space by settings.currentSpaceIdFlow.collectAsStateWithLifecycle(initialValue = null)
    val assistants by assistantRepository.observeAll.collectAsStateWithLifecycle(initialValue = null)
    val refresh = rememberBriefingFeedRefresh(space, settings, summaryService)
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val uiPrefs = remember(context) { context.getSharedPreferences("daily_briefing_ui", Context.MODE_PRIVATE) }
    var showFeed by rememberSaveable { mutableStateOf(uiPrefs.getBoolean("show_feed", false)) }
    val viewStates = rememberSaveableStateHolder()
    val colors = MaterialTheme.colorScheme
    val paper = briefingPaperColors(LocalIsDarkTheme.current)
    var discovery by rememberSaveable(space) { mutableStateOf(false) }
    var preferences by rememberSaveable(space) { mutableStateOf(false) }
    val title = stringResource(R.string.daily_briefing_title)
    val switchLabel = stringResource(if (showFeed) R.string.ui106_daily_digest_tab else R.string.ui106_daily_feed_tab)

    val currentSpace = space
    val snackbar = remember(currentSpace) { SnackbarHostState() }
    val interests = remember(context) { Ui107DailyInterests.get(context) }
    val interestState by interests.state.collectAsStateWithLifecycle()
    val enabledAssistants = remember(assistants) { assistants.orEmpty().filter { it.enabled } }
    val enabledIds = remember(enabledAssistants) { enabledAssistants.mapTo(mutableSetOf()) { it.id } }
    val eligible = remember(records, currentSpace, interestState) {
        if (currentSpace == null) emptyList()
        else records.orEmpty().filter { entry ->
            entry.isInSpace(currentSpace) && (entry.topicId == null ||
                entry.assistantId?.let { interestState.profile(currentSpace, it).allows(entry.topicId) } == true)
        }
    }
    val modeEntries = remember(eligible, currentSpace, interestState) {
        val now = System.currentTimeMillis()
        val isReduced: (DailyBriefingRecord) -> Boolean = { entry ->
            val assistant = entry.assistantId
            currentSpace != null && assistant != null &&
                (interestState.profile(currentSpace, assistant).topic(entry.topicId.orEmpty())?.reducedUntil ?: 0L) > now
        }
        BriefingModeEntries(
            feed = ui106DailyVisibleEntries(eligible, Ui106DailyFilter(), showFeed = true, isReduced = isReduced),
            paper = ui106DailyVisibleEntries(eligible, Ui106DailyFilter(), showFeed = false, isReduced = isReduced),
        )
    }
    val entries = if (showFeed) modeEntries.feed else modeEntries.paper
    val feedListState = key(currentSpace) { rememberLazyListState() }
    val paperSelection = key(currentSpace) { rememberSaveable { mutableStateOf<String?>(null) } }
    var feedPaperId by rememberSaveable(currentSpace) { mutableStateOf<String?>(null) }

    fun switchMode() {
        if (showFeed) {
            val visibleKey = feedListState.layoutInfo.visibleItemsInfo
                .firstOrNull { it.index == feedListState.firstVisibleItemIndex }?.key as? String
            val anchoredPaper = modeEntries.paperForFeedKey(visibleKey)
            if (anchoredPaper != null) paperSelection.value = anchoredPaper
            feedPaperId = anchoredPaper
        } else {
            val selectedId = paperSelection.value
            if (selectedId != null && selectedId != feedPaperId) {
                modeEntries.feedIndexForPaper(selectedId)?.let { feedListState.requestScrollToItem(it) }
            }
        }
        showFeed = !showFeed
        uiPrefs.edit().putBoolean("show_feed", showFeed).apply()
    }

    var busy by remember(currentSpace) { mutableStateOf(false) }
    var panel by remember(currentSpace) { mutableStateOf<BriefingPanel?>(null) }
    var openedId by rememberSaveable(currentSpace) { mutableStateOf<String?>(null) }
    var openedWebUpdate by remember(currentSpace) { mutableStateOf<io.zer0.muse.schedule.Ui107WebUpdate?>(null) }
    val opened = if (showFeed) entries.firstOrNull { it.id == openedId } else null
    val returnFromStory = { openedId = null }
    val returnFromWebArticle = { openedWebUpdate = null }
    BackHandler(enabled = openedWebUpdate != null && panel == null, onBack = returnFromWebArticle)
    BackHandler(enabled = opened != null && openedWebUpdate == null && panel == null, onBack = returnFromStory)
    BackHandler(enabled = preferences) { preferences = false }

    val runAction: (() -> Unit, suspend () -> Unit) -> Unit = { onError, action ->
        if (!busy) {
            busy = true
            scope.launch {
                try {
                    action()
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    Logger.w("DailyBriefing", "Could not complete the briefing action", error)
                    onError()
                } finally {
                    busy = false
                }
            }
        }
    }
    val actionError = { MuseToast.show(resources.getString(R.string.ux91_daily_action_failed)) }
    val sourceUnavailable = { MuseToast.show(resources.getString(R.string.ux91_daily_source_unavailable)) }

    suspend fun requireReadable(entry: DailyBriefingRecord, spaceId: String) {
        check(entry.isInSpace(spaceId) && settings.currentSpaceIdFlow.first() == spaceId)
        if (entry.source != null) check(conversations.canOpenSource(entry))
    }

    fun continueWith(entry: DailyBriefingRecord, assistantId: String) {
        val spaceId = currentSpace ?: return
        runAction(actionError) {
            requireReadable(entry, spaceId)
            val sessionId = conversations.continueWith(entry, assistantId, title)
            when {
                sessionId != null -> {
                    val openedChat = onOpenConversation(sessionId, null, entry) {
                        settings.currentSpaceIdFlow.first() == spaceId &&
                            (entry.source == null || conversations.canOpenSource(entry))
                    }
                    if (!openedChat) MuseToast.show(resources.getString(R.string.chat_open_session_failed))
                }
                entry.source == null && assistantRepository.getById(assistantId)?.enabled != true ->
                    panel = BriefingPanel(entry.id, BriefingPanelKind.ASSISTANT)
                conversations.isDeletedContinuation(entry, assistantId) ->
                    MuseToast.show(resources.getString(R.string.home_briefing_restore_conversation))
                entry.source != null -> sourceUnavailable()
                else -> MuseToast.show(resources.getString(R.string.chat_open_session_failed))
            }
        }
    }

    fun openSource(entry: DailyBriefingRecord, supportingSource: BriefingSource? = null) {
        val source = supportingSource ?: entry.source ?: return
        runAction(sourceUnavailable) {
            val openedSource = onOpenConversation(source.sessionId, source.messageId, null) {
                settings.currentSpaceIdFlow.first() == source.spaceId && conversations.canOpenSource(entry)
            }
            if (!openedSource) sourceUnavailable()
        }
    }

    fun actions(entry: DailyBriefingRecord) = BriefingRecordActions(
        onMenu = { if (!busy) panel = BriefingPanel(entry.id, BriefingPanelKind.MENU) },
        onPreview = { show ->
            val unavailable = { MuseToast.show(resources.getString(R.string.ux91_daily_image_unavailable)) }
            runAction(unavailable) { if (conversations.canPreviewImage(entry)) show() else unavailable() }
        },
        onOpenSource = { openSource(entry) },
        onContinue = if (if (entry.source == null) enabledIds.isNotEmpty() else entry.assistantId != null && entry.assistantId in enabledIds) {
            {
                if (!busy) panel = BriefingPanel(entry.id, BriefingPanelKind.INLINE_CHAT)
            }
        } else {
            null
        },
        onOpenReason = { if (!busy) panel = BriefingPanel(entry.id, BriefingPanelKind.REASON) },
    )

    fun offerUndo(message: Int, undo: suspend () -> Unit) {
        val spaceId = currentSpace ?: return
        scope.launch {
            snackbar.currentSnackbarData?.dismiss()
            val result = snackbar.showSnackbar(resources.getString(message), resources.getString(R.string.action_undo))
            if (result == SnackbarResult.ActionPerformed) {
                runAction(actionError) {
                    if (settings.currentSpaceIdFlow.first() == spaceId) undo()
                }
            }
        }
    }

    fun hide(entry: DailyBriefingRecord) {
        val spaceId = currentSpace ?: return
        runAction(actionError) {
            check(entry.isInSpace(spaceId) && settings.currentSpaceIdFlow.first() == spaceId)
            settings.setDailyBriefingPlacement(entry.id, BriefingPlacement.HIDDEN)
            if (openedId == entry.id) openedId = null
            offerUndo(R.string.ux91_daily_hidden) {
                val current = settings.dailyBriefingsFlow.first().firstOrNull {
                    it.id == entry.id && it.isInSpace(spaceId)
                }
                if (current?.placement == BriefingPlacement.HIDDEN) {
                    settings.setDailyBriefingPlacement(entry.id, entry.placement)
                }
            }
        }
    }

    val panelEntry = records.orEmpty().firstOrNull { record ->
        currentSpace != null && record.isInSpace(currentSpace) && record.id == panel?.recordId
    }
    LaunchedEffect(panel, panelEntry?.id, records == null) {
        if (records != null && panelEntry == null && panel?.kind == BriefingPanelKind.INLINE_CHAT) panel = null
    }
    val modalOpen = panelEntry != null
    MusePageScaffold(
        containerColor = if (showFeed || discovery) colors.background else paper.desk,
        enableAutoBackdrop = false,
        topBar = {
            MuseTopBar(
                title = if (preferences) stringResource(R.string.discovery_preferences) else title,
                onBack = when {
                    preferences -> { { preferences = false } }
                    openedWebUpdate != null -> returnFromWebArticle
                    opened != null -> returnFromStory
                    else -> onBack
                },
                actions = {
                    if (discovery && !preferences) {
                        MuseTopBarIconButton(
                            icon = MuseIcons.sliders,
                            contentDescription = stringResource(R.string.discovery_preferences),
                            onClick = { preferences = true },
                            solid = false,
                        )
                    } else if (!discovery && opened == null && openedWebUpdate == null) {
                        MuseTopBarIconButton(
                            icon = if (showFeed) MuseIcons.fileText else MuseIcons.menu,
                            contentDescription = switchLabel,
                            solid = false,
                            onClick = ::switchMode,
                        )
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar, Modifier.navigationBarsPadding()) },
    ) { insets ->
        Column(Modifier.fillMaxSize().padding(insets).navigationBarsPadding()) {
            if (opened == null && openedWebUpdate == null && !preferences) {
                MuseTwoPageTabs(
                    first = stringResource(R.string.discovery_personal),
                    second = stringResource(R.string.discovery_tab),
                    selectedIndex = if (discovery) 1 else 0,
                    onSelect = { discovery = it == 1 },
                )
            }
            val activeWebUpdate = openedWebUpdate
            when {
                discovery && currentSpace != null && assistants != null -> viewStates.SaveableStateProvider("$currentSpace:discover") {
                    DiscoveryPage(
                        space = currentSpace,
                        assistants = enabledAssistants.associate { it.id to it.name },
                        preferences = preferences,
                        configure = { preferences = true },
                        conversations = conversations,
                        onOpenDiscussion = onOpenDiscussion,
                    )
                }
                records == null || currentSpace == null || discovery -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    MuseSpinner()
                }
                activeWebUpdate != null -> {
                    Ui107WebArticleReader(
                        update = activeWebUpdate,
                        spaceId = currentSpace,
                        assistantIds = enabledIds.toList(),
                        onClose = returnFromWebArticle,
                    )
                }
                opened != null -> viewStates.SaveableStateProvider("$currentSpace:story:" + opened.id) {
                    Ui106DailyStoryReader(opened, conversations, settings, currentSpace, modalOpen, actions(opened))
                }
                showFeed -> viewStates.SaveableStateProvider("$currentSpace:feed") {
                    Ui106DailyFeed(
                        entries = entries,
                        conversations = conversations,
                        onRead = { openedId = it.id },
                        onMenu = { actions(it).onMenu() },
                        empty = { BriefingEmpty(true, refresh, onOpenMemorySettings, onOpenScheduleSettings) },
                        publicUpdates = {
                            Ui107WebUpdates(
                                spaceId = currentSpace,
                                assistantIds = enabledIds.toList(),
                                onOpenArticle = { openedWebUpdate = it },
                            )
                        },
                        listState = feedListState,
                    )
                }
                entries.isEmpty() -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    BriefingEmpty(false, refresh, onOpenMemorySettings, onOpenScheduleSettings)
                }
                else -> viewStates.SaveableStateProvider("$currentSpace:paper") {
                    DailyBriefingPaperReader(
                        entries = entries,
                        conversations = conversations,
                        settings = settings,
                        space = currentSpace,
                        modalOpen = modalOpen,
                        actions = ::actions,
                        selection = paperSelection,
                        onRefreshBriefing = refresh.retry,
                        refreshLoading = refresh.loading,
                        refreshEnabled = refresh.memoryEnabled == true && refresh.scheduleEnabled == true,
                        refreshNotice = when {
                            refresh.memoryEnabled == false -> R.string.daily_briefing_memory_disabled
                            refresh.scheduleEnabled == false -> R.string.daily_briefing_schedule_paused
                            refresh.loading -> null
                            refresh.failed -> R.string.ui106_daily_load_failed
                            refresh.checked -> R.string.briefing_feed_checked
                            else -> null
                        },
                        onSwitchToFeed = ::switchMode,
                    )
                }
            }
        }
    }

    val selectedPanel = panel ?: return
    val entry = panelEntry ?: return
    val spaceId = currentSpace ?: return
    val close = { panel = null }
    when (selectedPanel.kind) {
        BriefingPanelKind.MENU -> {
            val assistant = entry.assistantId
            val topicId = entry.topicId
            val interestScope = assistant?.let { Ui107DailyInterestScope(spaceId, it) }
            val topic = if (assistant != null && topicId != null) interestState.profile(spaceId, assistant).topic(topicId) else null
            val menuState = BriefingMenuState(
                canContinue = if (entry.source == null) enabledIds.isNotEmpty() else assistant != null && assistant in enabledIds,
                interestsReady = interestState.ready && !interestState.failed,
                reduced = (topic?.reducedUntil ?: 0L) > System.currentTimeMillis(),
            )
            BriefingRecordMenu(entry, conversations, menuState, close) { action ->
                close()
                when (action) {
                    BriefingMenuAction.SOURCE -> openSource(entry)
                    BriefingMenuAction.CONTINUE -> {
                        val original = assistant?.takeIf { it in enabledIds }
                        if (original != null) continueWith(entry, original)
                        else if (entry.source == null) panel = BriefingPanel(entry.id, BriefingPanelKind.ASSISTANT)
                    }
                    BriefingMenuAction.TODOS -> panel = BriefingPanel(entry.id, BriefingPanelKind.TODOS)
                    BriefingMenuAction.OBSERVATION -> panel = BriefingPanel(entry.id, BriefingPanelKind.OBSERVATION)
                    BriefingMenuAction.REASON -> panel = BriefingPanel(entry.id, BriefingPanelKind.REASON)
                    BriefingMenuAction.HIDE -> hide(entry)
                    BriefingMenuAction.REDUCE -> runAction(actionError) {
                        requireReadable(entry, spaceId)
                        if (interestScope != null && topicId != null) {
                            interests.setReduced(interestScope, topicId, !menuState.reduced, System.currentTimeMillis())
                            if (!menuState.reduced) offerUndo(R.string.ui107_interests_reduced) {
                                interests.setReduced(interestScope, topicId, false, System.currentTimeMillis())
                            }
                        } else {
                            val undo = checkNotNull(settings.reduceDailyBriefings(entry.id, System.currentTimeMillis()))
                            offerUndo(R.string.ux91_daily_reduced, undo)
                        }
                    }
                }
            }
        }
        BriefingPanelKind.REASON -> BriefingReason(
            entry = entry,
            conversations = conversations,
            onDismiss = close,
            onOpenSource = { openSource(entry, it) },
            onOpenRelatedAction = if (onOpenDiscussion != null && entry.ui107DailyActionId() != null) {
                { kind -> panel = BriefingPanel(entry.id, kind) }
            } else {
                null
            },
        )
        BriefingPanelKind.TODOS -> Ui107DailyActionTodos(entry, conversations, close) { openSource(entry) }
        BriefingPanelKind.OBSERVATION -> key(entry.source, entry.topicId) {
            Ui107ObservationDialog(entry, conversations, close)
        }
        BriefingPanelKind.DISCUSS, BriefingPanelKind.PLAN -> {
            val sessionId = entry.source?.sessionId
            if (sessionId != null && onOpenDiscussion != null) {
                Ui107DailyActionSheet(
                    entry = entry,
                    conversations = conversations,
                    panel = if (selectedPanel.kind == BriefingPanelKind.DISCUSS) DailyActionPanel.DISCUSS else DailyActionPanel.PLAN,
                    onDiscuss = { draft, canOpen -> onOpenDiscussion(sessionId, draft, canOpen) },
                    onOpenSource = { openSource(entry) },
                    onDismiss = close,
                )
            }
        }
        BriefingPanelKind.INLINE_CHAT -> key(spaceId, selectedPanel) {
            val owner = remember { BriefingPromptOwner() }
            val openedRecord = remember { entry.copy(read = false) }
            val submitScope = rememberCoroutineScope()
            val editor = remember { FocusRequester() }
            var submitting by remember { mutableStateOf(false) }
            DisposableEffect(owner) { onDispose { owner.detach() } }
            val liveContent = rememberBriefingContent(entry, conversations, includeImage = false)
            val availableContent = liveContent as? BriefingConversations.Content.Available
            val defaultPrompt = availableContent?.article?.suggestion?.takeIf { it.isNotBlank() }
                ?: stringResource(if (entry.source == null) R.string.daily_briefing_continue else R.string.mu316_dailyui_continue)
            var promptDraft by rememberSaveable(spaceId, entry.id) { mutableStateOf(defaultPrompt) }
            var rejected by remember(spaceId, entry.id) { mutableStateOf(false) }
            var picked by rememberSaveable(spaceId, entry.id) { mutableStateOf<String?>(null) }
            var reselect by remember { mutableStateOf(false) }
            val original = entry.assistantId?.takeIf { it in enabledIds }
            val assistantId = briefingPromptAssistant(original, picked, enabledIds)
            val target = enabledAssistants.singleOrNull { !reselect && it.id == assistantId }?.openingOwner
            val recordChanged = entry.copy(read = false) != openedRecord
            LaunchedEffect(rejected, submitting) {
                if (rejected && !submitting) editor.requestFocus()
            }
            val cardTitle = availableContent?.article?.title ?: briefingDateLabel(entry.date, FormatStyle.MEDIUM)
            val cardReason = availableContent?.article?.reason?.takeIf { it.isNotBlank() }
            MuseBottomSheet(
                onDismissRequest = { if (!submitting) close() },
                canDismiss = { !submitting },
                canRequestDismiss = { !submitting },
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = MusePaddings.screen, vertical = MuseSpacing.sm)
                        .navigationBarsPadding(),
                    verticalArrangement = Arrangement.spacedBy(MuseSpacing.md),
                ) {
                    Text(
                        text = stringResource(R.string.briefing_inline_chat_title),
                        style = MaterialTheme.typography.titleMedium,
                        color = colors.onSurface,
                    )
                    MuseSurface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = MuseShapes.semiLarge,
                        color = colors.surfaceContainerLow,
                        border = BorderStroke(MuseBorderWidth.hairline, colors.outlineVariant),
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(MuseSpacing.md),
                            verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                        ) {
                            Text(
                                text = cardTitle,
                                style = MaterialTheme.typography.titleSmall,
                                color = colors.onSurface,
                                maxLines = 2,
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                            )
                            if (cardReason != null) {
                                Text(
                                    text = cardReason,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                    MuseTextField(
                        value = promptDraft,
                        onValueChange = {
                            promptDraft = it
                            rejected = false
                        },
                        readOnly = submitting,
                        isError = rejected,
                        placeholder = { Text(stringResource(R.string.briefing_inline_chat_placeholder)) },
                        maxLines = 3,
                        focusRequester = editor,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (reselect || entry.source == null && (original == null || picked != null)) {
                        Text(stringResource(R.string.daily_briefing_pick_assistant))
                        MuseSelectionGroup {
                            enabledAssistants.filter { entry.source == null || it.id == entry.assistantId }.forEach { assistant ->
                                MuseChoiceRow(
                                    title = assistant.name,
                                    selected = target?.id == assistant.id,
                                    enabled = !submitting,
                                ) {
                                    picked = assistant.id
                                    reselect = false
                                    rejected = false
                                }
                            }
                        }
                    }
                    if (rejected || recordChanged || assistantId == null && (picked != null || entry.source != null || enabledIds.isEmpty())) {
                        Text(
                            stringResource(
                                when {
                                    recordChanged -> R.string.ux91_daily_source_unavailable
                                    target == null -> R.string.daily_briefing_assistant_unavailable
                                    else -> R.string.chat_open_session_failed
                                },
                            ),
                            color = colors.error,
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        )
                    }
                    MuseCapsuleButton(
                        text = stringResource(R.string.mu316_dailyui_continue),
                        onClick = {
                            val trimmed = promptDraft.trim()
                            if (!submitting && !recordChanged && trimmed.isNotEmpty() &&
                                target != null && onOpenDiscussion != null
                            ) {
                                val generation = ProcessWriteGate.generation
                                val ticket = ConversationMemoryAuthorization.capture(target.id, entry.source?.sessionId)
                                var resolvedId = entry.source?.sessionId
                                var targetChanged = false
                                submitting = true
                                rejected = false
                                submitScope.launch {
                                    try {
                                        suspend fun readable(): Boolean = owner.current(
                                            authorized = {
                                                panel === selectedPanel && ticket?.isCurrent() == true &&
                                                    !ProcessWriteGate.restoring && ProcessWriteGate.generation == generation
                                            },
                                            readable = {
                                                val current = conversations.promptTargetCurrent(target, resolvedId)
                                                if (!current) targetChanged = true
                                                current
                                            },
                                            recordCurrent = {
                                                (entry.source == null || conversations.canOpenSource(entry)) &&
                                                    settings.currentSpaceIdFlow.first() == spaceId &&
                                                    settings.dailyBriefingsFlow.first().singleOrNull {
                                                        it.id == entry.id && it.isInSpace(spaceId)
                                                    }?.copy(read = false) == openedRecord
                                            },
                                        )
                                        val accepted = openBriefingPrompt(
                                            prompt = trimmed,
                                            canOpen = ::readable,
                                            resolveSession = {
                                                resolvedId = entry.source?.sessionId ?:
                                                    conversations.continueWith(entry, target.id, title, ::readable)
                                                resolvedId
                                            },
                                            open = onOpenDiscussion,
                                        )
                                        if (panel === selectedPanel) {
                                            if (accepted) close() else rejected = true
                                        }
                                    } catch (error: CancellationException) {
                                        throw error
                                    } catch (error: Exception) {
                                        Logger.w("DailyBriefing", "Could not open the requested discussion", error)
                                        rejected = true
                                    } finally {
                                        if (rejected && (targetChanged || ticket?.isCurrent() != true)) reselect = true
                                        submitting = false
                                    }
                                }
                            }
                        },
                        loading = submitting,
                        enabled = !submitting && !recordChanged && target != null && onOpenDiscussion != null && promptDraft.isNotBlank(),
                        variant = IosCapsuleButtonVariant.Primary,
                        size = MuseButtonSize.Medium,
                        modifier = Modifier.fillMaxWidth().heightIn(min = MuseIconSizes.touchTarget),
                    )
                }
            }
        }
        BriefingPanelKind.ASSISTANT -> MuseDialog(
            onDismissRequest = close,
            title = stringResource(R.string.daily_briefing_pick_assistant),
            dismissText = stringResource(R.string.common_cancel),
            content = {
                val message = when {
                    enabledAssistants.isEmpty() -> R.string.daily_briefing_no_assistants
                    entry.assistantId == null -> R.string.daily_briefing_unknown_assistant
                    else -> R.string.daily_briefing_assistant_unavailable
                }
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                    Text(stringResource(message), style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                    enabledAssistants.forEach { assistant ->
                        MuseTextAction(assistant.name, onClick = {
                            close()
                            continueWith(entry, assistant.id)
                        })
                    }
                }
            },
        )
    }
}

private enum class BriefingPanelKind { MENU, REASON, TODOS, OBSERVATION, DISCUSS, PLAN, ASSISTANT, INLINE_CHAT }

private data class BriefingPanel(val recordId: String, val kind: BriefingPanelKind)

@Composable
private fun BriefingEmpty(
    showFeed: Boolean,
    refresh: BriefingFeedRefresh,
    onOpenMemorySettings: () -> Unit,
    onOpenScheduleSettings: () -> Unit,
) {
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
        Column(
            modifier = Modifier.widthIn(max = MusePageWidths.list).fillMaxWidth()
                .padding(MusePaddings.screen),
            verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            when {
                refresh.loading -> MuseSpinner()
                refresh.failed -> {
                    BriefingEmptyMessage(R.string.ui106_daily_load_failed)
                    MuseTextAction(stringResource(R.string.common_retry), onClick = refresh.retry)
                }
                refresh.memoryEnabled == false -> {
                    BriefingEmptyMessage(R.string.daily_briefing_memory_disabled)
                    BriefingSettingsAction(R.string.ux91_daily_memory_settings, onOpenMemorySettings)
                }
                refresh.scheduleEnabled == false -> {
                    BriefingEmptyMessage(R.string.daily_briefing_schedule_paused)
                    BriefingSettingsAction(R.string.ux91_daily_schedule_settings, onOpenScheduleSettings)
                }
                showFeed -> BriefingEmptyMessage(R.string.ui107_interests_local_empty)
                else -> BriefingEmptyMessage(R.string.ui110_daily_digest_empty)
            }
        }
    }
}

@Composable
private fun BriefingEmptyMessage(@StringRes message: Int) {
    Text(
        text = stringResource(message),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.bodyMedium,
        textAlign = TextAlign.Center,
    )
}

@Composable
private fun BriefingSettingsAction(@StringRes label: Int, onClick: () -> Unit) {
    MuseCapsuleButton(
        text = stringResource(label),
        onClick = onClick,
        modifier = Modifier.heightIn(min = MuseIconSizes.touchTarget),
        variant = IosCapsuleButtonVariant.Text,
        fillWidth = false,
        labelMaxLines = 3,
    )
}

@Composable
private fun BriefingReason(
    entry: DailyBriefingRecord,
    conversations: BriefingConversations,
    onDismiss: () -> Unit,
    onOpenSource: (BriefingSource?) -> Unit,
    onOpenRelatedAction: ((BriefingPanelKind) -> Unit)?,
) {
    val why = when {
        entry.source == null -> R.string.ux91_daily_why_legacy
        entry.isFollowUp -> R.string.ux91_daily_why_todo
        entry.slotKey == null -> R.string.ux91_daily_why_recent
        else -> R.string.ux91_daily_why_content
    }
    MuseDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.ux91_daily_why),
        dismissText = stringResource(R.string.common_close),
        content = {
            val live = rememberBriefingContent(entry, conversations, includeImage = false)
            val available = live as? BriefingConversations.Content.Available
            when {
                entry.source != null && live == null -> MuseSpinner()
                entry.source != null && available == null -> Text(
                    stringResource(R.string.ux91_daily_source_unavailable),
                    style = MaterialTheme.typography.bodyMedium,
                )
                else -> Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                    Text(available?.article?.reason ?: stringResource(why), style = MaterialTheme.typography.bodyMedium)
                    if (available != null) {
                        MuseTextAction(stringResource(R.string.user_inbox_open_original), onClick = { onOpenSource(null) })
                        available.article?.supportingSources.orEmpty().forEachIndexed { index, source ->
                            MuseTextAction(
                                stringResource(R.string.ui107_interests_source_number, index + 1),
                                onClick = { onOpenSource(source) },
                            )
                        }
                        if (available.article?.localEvidence != null) BriefingLocalPassage(entry, conversations)
                        if (onOpenRelatedAction != null) {
                            MuseTextAction(stringResource(R.string.ui107_dailyact_discuss), onClick = {
                                onOpenRelatedAction(BriefingPanelKind.DISCUSS)
                            })
                            MuseTextAction(stringResource(R.string.ui107_dailyact_plan), onClick = {
                                onOpenRelatedAction(BriefingPanelKind.PLAN)
                            })
                        }
                    }
                }
            }
        },
    )
}

private sealed interface LocalPassage {
    data object Loading : LocalPassage
    data object Unavailable : LocalPassage
    data class Available(val passage: BriefingLocalEvidenceContent) : LocalPassage
}

@Composable
private fun BriefingLocalPassage(entry: DailyBriefingRecord, conversations: BriefingConversations) {
    var requested by remember(entry) { mutableStateOf(false) }
    if (!requested) {
        MuseTextAction(stringResource(R.string.ui107_interests_evidence), onClick = { requested = true })
        return
    }
    val passage by produceState<LocalPassage>(LocalPassage.Loading, entry, conversations) {
        value = try {
            conversations.resolveLocalEvidence(entry)?.let { LocalPassage.Available(it) } ?: LocalPassage.Unavailable
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Logger.w("DailyBriefing", "Could not resolve the local evidence", error)
            LocalPassage.Unavailable
        }
    }
    when (val result = passage) {
        LocalPassage.Loading -> Text(stringResource(R.string.ui107_interests_evidence_check))
        LocalPassage.Unavailable -> Text(stringResource(R.string.ux91_daily_source_unavailable))
        is LocalPassage.Available -> {
            Text(result.passage.title, style = MaterialTheme.typography.titleSmall)
            result.passage.page?.takeIf { it > 0 }?.let {
                Text(stringResource(R.string.ui107_interests_evidence_page, it), style = MaterialTheme.typography.labelMedium)
            }
            SelectionContainer {
                Text(result.passage.excerpt, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

@Composable
internal fun briefingDateLabel(date: String, style: FormatStyle): String {
    val locale = LocalConfiguration.current.primaryLocale()
    return runCatching { LocalDate.parse(date) }.getOrNull()
        ?.format(DateTimeFormatter.ofLocalizedDate(style).withLocale(locale)) ?: date
}
