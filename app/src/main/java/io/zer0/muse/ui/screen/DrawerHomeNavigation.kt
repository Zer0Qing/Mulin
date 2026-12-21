package io.zer0.muse.ui.screen

import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import io.zer0.muse.R
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantOpeningOwner
import io.zer0.muse.data.assistant.AssistantRepository.Companion.BUILT_IN_ASSISTANT_ID
import io.zer0.muse.data.assistant.openingOwner
import io.zer0.muse.data.session.FolderEntity
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.data.session.displaySessionTitle
import io.zer0.muse.data.session.flattenFolderTree
import io.zer0.muse.ui.chat.ChatFolderRow
import io.zer0.muse.ui.chat.ClassicConversationSectionTitle
import io.zer0.muse.ui.chat.ConversationListActions
import io.zer0.muse.ui.chat.ConversationRowActions
import io.zer0.muse.ui.chat.ListNameDialog
import io.zer0.muse.ui.common.DailyBriefingEntry
import io.zer0.muse.ui.common.HomeSummaryCard
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseSearchField
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.media.AssistantAvatar
import io.zer0.muse.ui.common.state.MuseErrorStateBox
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.theme.MuseAlpha
import io.zer0.muse.ui.theme.MuseAnimation
import io.zer0.muse.ui.theme.MuseAvatarSize
import io.zer0.muse.ui.theme.MuseButtonSize
import io.zer0.muse.ui.theme.MuseDrawerSizes
import io.zer0.muse.ui.theme.MuseElevation
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.bodyLargeStrong
import io.zer0.muse.ui.theme.drawerNavLabel
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

internal data class DrawerTool(
    @StringRes val group: Int,
    @StringRes val title: Int,
    val icon: ImageVector,
    val onClick: () -> Unit,
    val selected: Boolean = false,
)

private enum class DrawerPage { CONVERSATIONS, SEARCH }

internal fun drawerShortcut(
    assistants: List<AssistantEntity>,
    activeId: String?,
    previous: AssistantOpeningOwner?,
    primaryId: String = BUILT_IN_ASSISTANT_ID,
): AssistantEntity? = assistants.firstOrNull { it.enabled && it.id == activeId }
    ?: assistants.firstOrNull { it.enabled && it.openingOwner == previous }
    ?: assistants.firstOrNull { it.enabled && it.id == primaryId }
    ?: assistants.firstOrNull { it.enabled && it.id == BUILT_IN_ASSISTANT_ID }
    ?: assistants.firstOrNull { it.enabled }

// Keep the exit frame in place while moving its hit targets outside the window.
private fun Modifier.drawInactiveDrawer(): Modifier = drawWithContent {
    val shift = size.width + MuseIconSizes.touchTarget.roundToPx()
    translate(left = -shift) { this@drawWithContent.drawContent() }
}.layout { measurable, constraints ->
    val pane = measurable.measure(constraints)
    val shift = pane.width + MuseIconSizes.touchTarget.roundToPx()
    layout(pane.width, pane.height) {
        pane.place(shift, 0)
    }
}

@Composable
internal fun DrawerHomeNavigationOverlay(
    drawerMotion: DrawerResumeMotion,
    resumedTitleId: String?,
    visible: Boolean,
    drawerWidth: androidx.compose.ui.unit.Dp,
    activeCanvas: DrawerHomeCanvas,
    currentSessionId: String?,
    openingConversation: Boolean,
    sessionsLoading: Boolean,
    sessionsError: String?,
    onRetrySessions: () -> Unit,
    sessions: List<SessionEntity>,
    folders: List<FolderEntity>,
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    onClose: () -> Unit,
    onCreateNewTask: () -> Unit,
    onOpenGlobalSearch: () -> Unit,
    tools: () -> List<DrawerTool>,
    onOpenFolder: (String) -> Unit,
    onCreateFolder: suspend (String) -> Boolean,
    onRenameFolder: suspend (String, String) -> Boolean,
    onMoveFolder: suspend (String, String?) -> Boolean,
    onDeleteFolder: suspend (String) -> Boolean,
    conversationActions: ConversationListActions,
    onOpenSession: (String) -> Unit,
    onOpenSettings: () -> Unit,
    latestBriefingDate: String? = null,
    briefingUnread: Boolean = false,
    onOpenBriefing: (() -> Unit)? = null,
    assistants: List<AssistantEntity>,
    unreadAssistantIds: Set<String> = emptySet(),
    activeAssistantId: String?,
    onOpenAssistant: (AssistantEntity) -> Unit,
    primaryAssistant: AssistantOpeningOwner? = drawerShortcut(assistants, activeAssistantId, null)?.openingOwner,
    onOpenPrimary: (() -> Unit)? = null,
) {
    val scrimInteraction = remember { MutableInteractionSource() }
    val closeDrawer by rememberUpdatedState(onClose)
    val slideDirection = if (LocalLayoutDirection.current == LayoutDirection.Ltr) -1 else 1
    val keyboard = LocalSoftwareKeyboardController.current
    val needle = searchQuery.trim()
    val searching = needle.isNotEmpty()
    var page by rememberSaveable { mutableStateOf(DrawerPage.CONVERSATIONS) }
    var showCreateFolder by rememberSaveable { mutableStateOf(false) }
    val historyScroll = rememberLazyListState()
    val searchScroll = rememberLazyListState()
    val searchButton = remember { FocusRequester() }
    val searchField = remember { FocusRequester() }
    val returnToConversations = {
        keyboard?.hide()
        onSearchQueryChange("")
        page = DrawerPage.CONVERSATIONS
    }
    BackHandler(enabled = visible && page == DrawerPage.SEARCH, onBack = returnToConversations)
    DrawerPredictiveBack(
        enabled = visible && page == DrawerPage.CONVERSATIONS,
        opening = false,
        motion = drawerMotion,
        onCommit = onClose,
    )

    val reducedMotion = MuseMotion.isReducedMotion()
    val drawerTransition = drawerMotion.transition
    val closeLabel = stringResource(R.string.home_drawer_close_cd)
    if (visible || drawerMotion.isShowing) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer { alpha = drawerMotion.openness.value }
                .background(MaterialTheme.colorScheme.scrim.copy(alpha = MuseAlpha.pressedOverlay))
                .focusProperties { canFocus = false }
                .clearAndSetSemantics { hideFromAccessibility() }
                .then(
                    if (visible) {
                        Modifier.clickable(interactionSource = scrimInteraction, indication = null, onClick = onClose)
                    } else {
                        Modifier
                    },
                ),
        )
    }

    drawerTransition.AnimatedVisibility(
        visible = { it },
        enter = fadeIn(MuseMotion.tween(MuseAnimation.NORMAL_MS)),
        exit = fadeOut(MuseMotion.tween(MuseAnimation.NORMAL_MS)),
    ) {
        Box(
            modifier = Modifier.fillMaxSize()
                .then(if (visible) Modifier else Modifier.drawInactiveDrawer())
                .onPreviewKeyEvent { !visible }
                .focusProperties { onEnter = { if (!visible) cancelFocusChange() } }
                .focusGroup()
                .then(if (!visible) Modifier.semantics { hideFromAccessibility() } else Modifier),
        ) {
            LaunchedEffect(visible, page) {
                if (visible && !showCreateFolder) {
                    if (page == DrawerPage.SEARCH) searchField.requestFocus() else searchButton.requestFocus()
                }
            }
            val navigatorTitle = stringResource(R.string.search_section_sessions)
            val newSessionFallback = stringResource(R.string.chat_new_session)
            val orderedSessions = remember(sessions) {
                sessions.filterNot { it.externalA2aSession || it.isMiniPhone || it.isAgentSession }.distinctBy { it.id }
            }
            val pinnedIds = remember(orderedSessions) { orderedSessions.filter { it.pinned }.map { it.id } }
            val matchingSessions = remember(orderedSessions, needle, newSessionFallback) {
                if (!searching) {
                    orderedSessions
                } else {
                    orderedSessions.filter { session ->
                        displaySessionTitle(session.title, newSessionFallback).contains(needle, ignoreCase = true) ||
                            session.lastMessagePreview.contains(needle, ignoreCase = true)
                    }
                }
            }
            val matchingFolders = remember(folders, needle) {
                val tree = flattenFolderTree(folders)
                if (!searching) tree else tree.filter { it.folder.name.contains(needle, ignoreCase = true) }
            }
            val folderCounts = remember(orderedSessions) {
                orderedSessions.groupingBy { it.folderId }.eachCount()
            }
            val zone = ZoneId.systemDefault()
            val today = LocalDate.now(zone)
            val (pinnedSessions, unpinned) = remember(matchingSessions) { matchingSessions.partition { it.pinned } }
            val visiblePinnedIds = remember(pinnedSessions) { pinnedSessions.map { it.id } }
            val (todaySessions, earlierSessions) = remember(unpinned, zone, today) {
                unpinned.partition { Instant.ofEpochMilli(it.updatedAt).atZone(zone).toLocalDate() == today }
            }
            val destinations = tools()
            val shortcut = assistants.firstOrNull { it.enabled && it.openingOwner == primaryAssistant }
            val otherAssistants = assistants.filterNot { it.id == shortcut?.id }.distinctBy { it.id }
            val colors = MaterialTheme.colorScheme
            DrawerFloatingCircleButton(
                icon = MuseIcons.chevronLeft,
                contentDescription = closeLabel,
                onClick = onClose,
                modifier = Modifier.align(Alignment.TopEnd).statusBarsPadding().padding(top = MuseSpacing.xs),
                allowGlass = false,
            )
            Surface(
                color = colors.background,
                contentColor = colors.onSurface,
                shape = RectangleShape,
                shadowElevation = MuseElevation.medium,
                modifier = Modifier
                    .width(drawerWidth)
                    .fillMaxHeight()
                    .graphicsLayer {
                        translationX = if (reducedMotion) 0f else size.width * (1f - drawerMotion.openness.value) * slideDirection
                    }
                    .semantics { paneTitle = navigatorTitle }
                    .pointerInput(visible, slideDirection, drawerWidth) {
                        if (!visible) return@pointerInput
                        val width = drawerWidth.toPx().coerceAtLeast(1f)
                        val closeThreshold = MuseIconSizes.touchTarget.toPx() / width
                        try {
                            detectHorizontalDragGestures(
                                onDragStart = { drawerMotion.beginGesture() },
                                onHorizontalDrag = { _, amount -> drawerMotion.dragBy(-amount * slideDirection / width) },
                                onDragEnd = {
                                    if (drawerMotion.shouldClose(closeThreshold)) closeDrawer()
                                    drawerMotion.endGesture()
                                },
                                onDragCancel = { drawerMotion.endGesture() },
                            )
                        } finally {
                            drawerMotion.endGesture()
                        }
                    },
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal))
                        .statusBarsPadding()
                        .navigationBarsPadding()
                        .imePadding(),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = MuseSpacing.lg, vertical = MuseSpacing.xs),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (page == DrawerPage.SEARCH) {
                            DrawerFloatingCircleButton(
                                icon = MuseIcons.chevronLeft,
                                contentDescription = stringResource(R.string.action_back),
                                onClick = returnToConversations,
                                allowGlass = false,
                            )
                        }
                        ClassicHomeWordmark(modifier = Modifier.weight(1f), inDrawer = true)
                        if (page == DrawerPage.CONVERSATIONS) {
                            DrawerFocusableCircleButton(
                                icon = MuseIcons.search,
                                contentDescription = stringResource(R.string.classic_home_search_sessions),
                                onClick = { page = DrawerPage.SEARCH },
                                allowGlass = false,
                                buttonModifier = Modifier.focusRequester(searchButton).focusProperties { canFocus = visible },
                            )
                        }
                    }
                    if (page == DrawerPage.SEARCH) {
                        MuseSearchField(
                            query = searchQuery,
                            onQueryChange = onSearchQueryChange,
                            placeholder = stringResource(R.string.home_drawer_search_placeholder),
                            modifier = Modifier.padding(horizontal = MuseSpacing.md).focusRequester(searchField),
                            onSearch = { keyboard?.hide() },
                            containerColor = colors.surfaceContainer,
                        )
                    }
                    LazyColumn(
                        state = if (page == DrawerPage.SEARCH) searchScroll else historyScroll,
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        contentPadding = PaddingValues(horizontal = MuseSpacing.lg, vertical = MuseSpacing.xs),
                    ) {
                        if (page == DrawerPage.CONVERSATIONS) {
                            if (onOpenBriefing != null) item(key = "drawer_daily_summary") { HomeSummaryCard(compact = true) }
                            item(key = "drawer_destinations") {
                                DrawerPrimaryNavigation(
                                    tools = destinations,
                                    latestBriefingDate = latestBriefingDate,
                                    briefingUnread = briefingUnread,
                                    onOpenBriefing = onOpenBriefing,
                                )
                            }
                            item(key = "assistant_heading") {
                                Text(
                                    stringResource(R.string.drawer_assistants_title),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = colors.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = MuseSpacing.xs, vertical = MuseSpacing.xs)
                                        .semantics { heading() },
                                )
                            }
                            item(key = "assistant_shortcut") {
                                DrawerAssistantRow(
                                    assistant = shortcut,
                                    current = shortcut != null && shortcut.id == activeAssistantId,
                                    unread = shortcut != null && shortcut.id in unreadAssistantIds,
                                    onClick = if (shortcut != null) ({ onOpenAssistant(shortcut) }) else onOpenPrimary,
                                    pinned = true,
                                )
                            }
                            if (otherAssistants.isNotEmpty()) {
                                items(otherAssistants, key = { "assistant:${it.id}" }) { assistant ->
                                    DrawerAssistantRow(
                                        assistant = assistant,
                                        current = assistant.enabled && assistant.id == activeAssistantId,
                                        unread = assistant.enabled && assistant.id in unreadAssistantIds,
                                        onClick = { onOpenAssistant(assistant) },
                                    )
                                }
                            }
                        }
                        if (sessionsError != null) {
                            item(key = "sessions_error") {
                                MuseErrorStateBox(message = sessionsError, onRetry = onRetrySessions)
                            }
                        }
                        if (openingConversation || sessionsLoading) {
                            item(key = "opening_conversation") {
                                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                                    MuseSpinner(modifier = Modifier.padding(MuseSpacing.xs))
                                }
                            }
                        }
                        if (page == DrawerPage.SEARCH) {
                            item(key = "global_search") {
                                HomeDirectoryRow(stringResource(R.string.home_drawer_global_search), onOpenGlobalSearch, MuseIcons.search)
                            }
                        }
                        for ((label, group) in listOf(
                            R.string.chat_list_section_pinned to pinnedSessions,
                            R.string.search_suggestion_today to todaySessions,
                            R.string.native_drawer_earlier to earlierSessions,
                        )) {
                            if (group.isEmpty()) continue
                            item(key = "date_$label") {
                                Text(
                                    text = stringResource(label),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = colors.onSurfaceVariant,
                                    modifier = Modifier.padding(top = MuseSpacing.md, bottom = MuseSpacing.xxs)
                                        .semantics { heading() },
                                )
                            }
                            items(group, key = { "session_${it.id}" }) { session ->
                                DrawerSessionRow(
                                    session = session,
                                    fallbackTitle = newSessionFallback,
                                    selected = activeCanvas == DrawerHomeCanvas.TASK && session.id == currentSessionId,
                                    titleModifier = Modifier.drawerResumeTitle(
                                        session.id.takeIf { visible && it == resumedTitleId },
                                        this@AnimatedVisibility,
                                    ),
                                    folders = folders,
                                    pinnedIds = pinnedIds,
                                    visiblePinnedIds = visiblePinnedIds,
                                    actions = conversationActions,
                                    onOpenSession = onOpenSession,
                                )
                            }
                        }

                        if (page == DrawerPage.CONVERSATIONS || matchingFolders.isNotEmpty()) {
                            item(key = "hdr_folders") {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    ClassicConversationSectionTitle(R.string.home_drawer_section_folders)
                                    Spacer(Modifier.weight(1f))
                                    if (page == DrawerPage.CONVERSATIONS) {
                                        MuseTactileButton(
                                            icon = MuseIcons.plus,
                                            contentDescription = stringResource(R.string.chat_list_new_folder),
                                            onClick = { showCreateFolder = true },
                                        )
                                    }
                                }
                            }
                            items(matchingFolders, key = { "folder_${it.folder.id}" }) { item ->
                                ChatFolderRow(
                                    folder = item.folder,
                                    folders = folders,
                                    sessionCount = folderCounts[item.folder.id] ?: 0,
                                    depth = if (searching) 0 else item.depth,
                                    onSelectFolder = { onOpenFolder(it.id) },
                                    onRenameFolder = onRenameFolder,
                                    onMoveFolder = onMoveFolder,
                                    onDeleteFolder = onDeleteFolder,
                                )
                            }
                        }

                        if (!sessionsLoading && sessionsError == null && matchingSessions.isEmpty() && (!searching || matchingFolders.isEmpty())) {
                            item(key = "empty_conversations") {
                                Text(
                                    text = stringResource(
                                        if (searching) R.string.home_drawer_no_matches else R.string.home_drawer_no_conversations,
                                    ),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = colors.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = MuseSpacing.sm, vertical = MuseSpacing.lg),
                                )
                            }
                        }
                    }

                    if (page == DrawerPage.CONVERSATIONS) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = MuseSpacing.lg, vertical = MuseSpacing.sm),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            DrawerFloatingCircleButton(
                                icon = MuseIcons.sliders,
                                contentDescription = stringResource(R.string.home_drawer_settings),
                                onClick = onOpenSettings,
                                allowGlass = false,
                            )
                            MuseCapsuleButton(
                                text = stringResource(R.string.home_drawer_mode_new_task),
                                onClick = onCreateNewTask,
                                leadingIcon = MuseIcons.edit,
                                size = MuseButtonSize.Compact,
                                fillWidth = false,
                                modifier = Modifier.heightIn(min = MuseDrawerSizes.newChatPillHeight),
                            )
                        }
                    }
                }
            }
            if (showCreateFolder) {
                ListNameDialog(
                    title = stringResource(R.string.chat_list_new_folder),
                    initialName = "",
                    actionLabel = stringResource(R.string.chat_list_create),
                    onDismiss = { showCreateFolder = false },
                    onSave = onCreateFolder,
                )
            }
        }
    }
}

@Composable
private fun DrawerPrimaryNavigation(
    tools: List<DrawerTool>,
    latestBriefingDate: String?,
    briefingUnread: Boolean,
    onOpenBriefing: (() -> Unit)?,
) {
    var moreExpanded by rememberSaveable { mutableStateOf(false) }
    val primaryRows = listOfNotNull(
        Triple(R.string.home_drawer_mode_groups, R.string.home_drawer_mode_groups, MuseIcons.messages),
        Triple(R.string.settings_screen_memory_notification, R.string.settings_screen_memory_notification, MuseIcons.memoryChip),
        Triple(R.string.home_drawer_hub_knowledge, R.string.home_drawer_hub_knowledge, MuseIcons.book),
        tools.firstOrNull { it.title == R.string.settings_assistant_favorites }
            ?.let { Triple(it.title, it.title, it.icon) },
        Triple(R.string.home_drawer_hub_notes, R.string.home_drawer_hub_notes, MuseIcons.note),
        Triple(R.string.home_drawer_hub_translate, R.string.home_drawer_hub_translate, MuseIcons.languages),
    )
    val secondaryRows = listOf(
        Triple(R.string.media_studio_title, R.string.media_studio_title, MuseIcons.photoLibrary),
        Triple(R.string.native_drawer_inbox, R.string.native_drawer_inbox, MuseIcons.inbox),
        Triple(R.string.home_drawer_hub_workspace, R.string.home_drawer_hub_workspace, MuseIcons.folderOpen),
        Triple(R.string.home_drawer_hub_artifacts, R.string.home_drawer_hub_artifacts, MuseIcons.packageIcon),
        Triple(R.string.home_drawer_hub_schedules, R.string.home_drawer_hub_schedules, MuseIcons.calendarTime),
    ).mapNotNull { (label, destination, icon) ->
        tools.firstOrNull { it.title == destination }?.onClick?.let { action -> Triple(label, icon, action) }
    }
    val chevronRotation by animateFloatAsState(
        targetValue = if (moreExpanded) 180f else 0f,
        animationSpec = MuseMotion.tween(MuseAnimation.FAST_NORMAL_MS),
        label = "drawer_more_chevron",
    )
    val colors = MaterialTheme.colorScheme
    Column(Modifier.padding(bottom = MuseSpacing.sm)) {
        if (onOpenBriefing != null) DailyBriefingEntry(latestBriefingDate, briefingUnread, onOpenBriefing)
        for ((label, destination, icon) in primaryRows) {
            val action = tools.firstOrNull { it.title == destination }?.onClick
            DrawerNavShortcutRow(
                label = stringResource(label),
                icon = icon,
                enabled = action != null,
                onClick = { action?.invoke() },
            )
        }
        if (secondaryRows.isNotEmpty()) {
            AnimatedVisibility(
                visible = moreExpanded,
                enter = expandVertically(MuseMotion.tween(MuseAnimation.FAST_NORMAL_MS)) +
                    fadeIn(MuseMotion.tween(MuseAnimation.FAST_NORMAL_MS)),
                exit = shrinkVertically(MuseMotion.tween(MuseAnimation.FAST_NORMAL_MS)) +
                    fadeOut(MuseMotion.tween(MuseAnimation.FAST_NORMAL_MS)),
            ) {
                Column {
                    for ((label, icon, action) in secondaryRows) {
                        DrawerNavShortcutRow(
                            label = stringResource(label),
                            icon = icon,
                            enabled = true,
                            onClick = action,
                        )
                    }
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth().heightIn(min = MuseDrawerSizes.navRowHeight)
                    .clip(MuseShapes.small).clickable(role = Role.Button) { moreExpanded = !moreExpanded }
                    .padding(horizontal = MuseSpacing.xs, vertical = MuseSpacing.smTight),
                horizontalArrangement = Arrangement.spacedBy(MuseSpacing.md),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = MuseIcons.chevronDown,
                    contentDescription = null,
                    tint = colors.onSurfaceVariant,
                    modifier = Modifier.size(MuseIconSizes.iconMedium).graphicsLayer { rotationZ = chevronRotation },
                )
                Text(
                    text = stringResource(if (moreExpanded) R.string.action_collapse else R.string.action_more),
                    style = MaterialTheme.typography.drawerNavLabel,
                    color = colors.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun DrawerNavShortcutRow(label: String, icon: ImageVector, enabled: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = MuseDrawerSizes.navRowHeight)
            .clip(MuseShapes.small).clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = MuseSpacing.xs, vertical = MuseSpacing.smTight),
        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.md),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(MuseIconSizes.iconMedium))
        Text(label, style = MaterialTheme.typography.drawerNavLabel)
    }
}

@Composable
private fun DrawerAssistantRow(
    assistant: AssistantEntity?,
    current: Boolean,
    unread: Boolean,
    onClick: (() -> Unit)?,
    pinned: Boolean = false,
) {
    val colors = MaterialTheme.colorScheme
    val disabled = stringResource(R.string.drawer_assistant_disabled)
    val unreadDescription = io.zer0.muse.ui.common.assistantHomeUnreadDescription(unread)
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = MuseIconSizes.touchTarget)
            .clip(if (pinned) RoundedCornerShape(MuseDrawerSizes.agentCardRadius) else MuseShapes.small)
            .then(if (pinned) Modifier.background(colors.surfaceContainer) else Modifier)
            .semantics {
                selected = current
                if (assistant?.enabled == false) stateDescription = disabled
                else if (unreadDescription != null) stateDescription = unreadDescription
            }
            .clickable(enabled = onClick != null, role = Role.Button) { onClick?.invoke() }
            .padding(if (pinned) MuseSpacing.sm else MuseSpacing.xs),
        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (assistant != null) {
            AssistantAvatar(assistant = assistant, showBuiltInBotPortrait = true)
        } else {
            Box(
                Modifier.size(MuseAvatarSize.list).background(colors.surface, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(MuseIcons.robot, contentDescription = null, modifier = Modifier.size(MuseIconSizes.iconMedium))
            }
        }
        Text(
            assistant?.name ?: stringResource(R.string.home_drawer_mode_agent),
            style = MaterialTheme.typography.bodyLargeStrong,
            modifier = Modifier.weight(1f),
            maxLines = if (pinned) 2 else 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (unread) io.zer0.muse.ui.common.HomeUnreadDot()
        if (current) {
            Icon(MuseIcons.check, contentDescription = stringResource(R.string.assistant_current), tint = colors.primary)
        } else if (assistant?.enabled == false) {
            Text(disabled, style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
        }
    }
}

@Composable
internal fun DrawerSessionRow(
    session: SessionEntity,
    fallbackTitle: String,
    selected: Boolean,
    folders: List<FolderEntity>,
    actions: ConversationListActions,
    pinnedIds: List<String> = emptyList(),
    visiblePinnedIds: List<String> = pinnedIds,
    titleModifier: Modifier = Modifier,
    onOpenSession: (String) -> Unit,
) {
    val title = displaySessionTitle(session.title, fallbackTitle)
    val moreActions = stringResource(R.string.chat_list_item_more_actions, title)
    ConversationRowActions(session, title, folders, actions, pinnedIds, visiblePinnedIds) { openMenu ->
        val colors = MaterialTheme.colorScheme
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = MuseIconSizes.touchTarget)
                .clip(MuseShapes.small)
                .background(if (selected) colors.surfaceContainer else colors.background)
                .combinedClickable(
                    role = Role.Button,
                    onClick = { onOpenSession(session.id) },
                    onLongClickLabel = moreActions,
                    onLongClick = openMenu,
                )
                .semantics { this.selected = selected }
                .padding(horizontal = MuseSpacing.xs, vertical = MuseSpacing.xs),
            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (session.pinned) {
                Icon(MuseIcons.pin, null, tint = colors.onSurfaceVariant, modifier = Modifier.size(MuseIconSizes.iconSmall))
            }
            Text(
                title,
                modifier = titleModifier.weight(1f),
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
