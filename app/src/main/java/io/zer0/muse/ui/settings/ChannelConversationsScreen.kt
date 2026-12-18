package io.zer0.muse.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.common.Logger
import io.zer0.muse.R
import io.zer0.muse.channel.ChannelContactMetaStore
import io.zer0.muse.channel.ChannelConversationStore
import io.zer0.muse.channel.ChannelInbox
import io.zer0.muse.channel.ChannelManager
import io.zer0.muse.channel.ChannelPlatform
import io.zer0.muse.channel.ChannelRuntimeRegistry
import io.zer0.muse.channel.ChannelWorkflowTickets
import io.zer0.muse.channel.canViewConversationRoute
import io.zer0.muse.channel.channelReplyScope
import io.zer0.muse.channel.replyScope
import io.zer0.muse.ui.channel.ChannelUnreadLabel
import io.zer0.muse.ui.channel.ContactAvatarWithPlatform
import io.zer0.muse.ui.channel.Ui106ChannelsAction
import io.zer0.muse.ui.channel.Ui106ChannelsHeading
import io.zer0.muse.ui.channel.Ux89ChannelListenerStatus
import io.zer0.muse.ui.channel.channelFailureText
import io.zer0.muse.ui.channel.retryAvailable
import io.zer0.muse.ui.channel.updateBlockedMessage
import io.zer0.muse.ui.channel.ux89CurrentRuntime
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.MuseAnchoredMenu
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.form.MusePropertyOptions
import io.zer0.muse.ui.common.form.MuseTextAction
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.navigation.MuseTopBar
import io.zer0.muse.ui.common.surface.MuseListItem
import io.zer0.muse.ui.common.surface.MusePageScaffold
import io.zer0.muse.ui.theme.MuseDateFormats
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.statusColors
import java.util.Date
import kotlinx.coroutines.flow.catch
import org.koin.compose.koinInject

/**
 * 渠道会话列表页 — 按单渠道查看联系人会话记录、实时连接状态、接管标志与失败重试。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ChannelConversationsScreen(
    channelId: String,
    onBack: () -> Unit,
    onOpenConversation: (String, String?) -> Unit,
    expectedAssistantId: String? = null,
) {
    val context = LocalContext.current
    val localizedResources = LocalResources.current
    val manager: ChannelManager = koinInject()
    val channels by manager.channels.collectAsStateWithLifecycle(initialValue = emptyList())
    val statuses by ChannelRuntimeRegistry.statuses.collectAsStateWithLifecycle()
    val conversations by ChannelConversationStore.conversations.collectAsStateWithLifecycle()
    val metas by ChannelContactMetaStore.metas.collectAsStateWithLifecycle()
    val inbox by ChannelInbox.messages.collectAsStateWithLifecycle()
    val requests: ChannelWorkflowTickets = koinInject()
    val requestFlow = remember(requests) {
        requests.records.catch { error ->
            Logger.w("ChannelWorkflow", "Unable to read request contacts: ${error.javaClass.simpleName}")
            emit(emptyList())
        }
    }
    val workflowRequests by requestFlow.collectAsStateWithLifecycle(initialValue = emptyList())

    var loaded by remember(channelId) { mutableStateOf(false) }
    var loadFailed by remember(channelId) { mutableStateOf(false) }
    var refreshAttempt by remember(channelId) { mutableStateOf(0) }
    var query by rememberSaveable(channelId) { mutableStateOf("") }
    var pinnedAssistantId by rememberSaveable(channelId, expectedAssistantId) { mutableStateOf(expectedAssistantId) }
    var unreadOnly by rememberSaveable(channelId) { mutableStateOf(false) }

    LaunchedEffect(channelId, expectedAssistantId, refreshAttempt) {
        loaded = false
        manager.refresh()
        loadFailed = manager.configReadFailed
        if (!loadFailed && pinnedAssistantId == null) {
            pinnedAssistantId = manager.channels.value.firstOrNull { it.id == channelId }?.assistantId
        }
        ChannelInbox.attach(context)
        ChannelConversationStore.attach(context)
        ChannelContactMetaStore.attach(context)
        loaded = true
    }

    val channelConfig = channels.firstOrNull { it.id == channelId && it.assistantId == pinnedAssistantId && !loadFailed }
    fun openConversation(from: String, routeId: String) {
        val current = manager.channels.value.firstOrNull { it.id == channelId }
        if (current != null && current.assistantId == pinnedAssistantId && current.canViewConversationRoute(routeId)) {
            onOpenConversation(from, routeId)
        } else {
            MuseToast.show(localizedResources.getString(R.string.channel_reply_route_changed))
        }
    }
    val replyScope = channelConfig?.replyScope.orEmpty()
    val replyRouteId = channelConfig?.replyRouteId
    val platform = channelConfig?.platform ?: ChannelPlatform.FEISHU
    val groupLabel = stringResource(R.string.channel_contact_group_label)

    val entries = remember(conversations, replyScope, channelConfig, workflowRequests) {
        val recent = conversations
            .filterKeys { key -> key.startsWith("$replyScope|") }
            .map { (key, conversation) -> key.substringAfter("|") to conversation }
            .toMap()
        val requested = if (channelConfig == null) {
            emptyMap()
        } else {
            val now = System.currentTimeMillis()
            workflowRequests.filter { it.origin.allows(channelConfig) && (it.canDecide(now) || it.approved) }
                .groupBy { it.origin.from }
                .mapValues { (_, tickets) -> ChannelConversationStore.Conversation(updatedAt = tickets.maxOf { it.createdAt }) }
        }
        (requested + recent).toList()
            .sortedByDescending { (_, conversation) -> conversation.updatedAt }
    }
    val archived = remember(conversations, channelConfig) {
        val config = channelConfig ?: return@remember emptyList()
        config.historicalReplyRoutes.filter { config.canViewConversationRoute(it.routeId) }.flatMap { archive ->
            val scope = channelReplyScope(channelId, archive.routeId)
            conversations.filterKeys { it.startsWith("$scope|") }.map { (key, conversation) ->
                Triple(archive.routeId, key.substringAfter("|"), conversation)
            }
        }.sortedByDescending { (_, _, conversation) -> conversation.updatedAt }
    }
    val search = query.trim()
    fun matches(scope: String, sender: String, conversation: ChannelConversationStore.Conversation): Boolean =
        search.isEmpty() || ChannelContactMetaStore.resolvedName(scope, sender, groupLabel).contains(search, ignoreCase = true) ||
            conversation.turns.lastOrNull()?.text?.contains(search, ignoreCase = true) == true ||
            conversation.summary.contains(search, ignoreCase = true)

    val visibleEntries = entries.filter { (from, conversation) ->
        (!unreadOnly || conversation.readLedger.unreadCount > 0L) && matches(replyScope, from, conversation)
    }
    val visibleArchives = archived.filter { (routeId, from, conversation) ->
        (!unreadOnly || conversation.readLedger.unreadCount > 0L) &&
            matches(channelReplyScope(channelId, routeId), from, conversation)
    }
    var resetTarget by remember(replyScope) { mutableStateOf<String?>(null) }
    val blockedLatest = remember(inbox, channelId, replyRouteId) {
        inbox
            .filter {
                it.sourceChannelId == channelId &&
                    it.replyRouteId == replyRouteId &&
                    it.dispatchState == ChannelInbox.DispatchState.BLOCKED &&
                    it.dispatchErrorCode.isNotBlank()
            }
            .maxByOrNull { it.timestamp }
    }

    MusePageScaffold(
        topBar = {
            MuseTopBar(
                title = channelConfig?.name?.ifBlank { null } ?: stringResource(R.string.channel_conversations_title),
                onBack = onBack,
            )
        },
        containerColor = MaterialTheme.colorScheme.background,
    ) { innerPadding ->
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .imePadding()
                .navigationBarsPadding(),
        ) {
            val boundedHeight = boundedSettingsScrollHeight(
                parentMaxHeight = maxHeight,
                windowHeight = LocalConfiguration.current.screenHeightDp.dp,
            )
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = boundedHeight),
                contentPadding = PaddingValues(
                    start = MusePaddings.pageMargin,
                    end = MusePaddings.pageMargin,
                    top = MusePaddings.contentGap,
                    bottom = MusePaddings.largeGap,
                ),
                verticalArrangement = Arrangement.spacedBy(MusePaddings.itemGap),
            ) {
                if (!loaded) {
                    item(key = "loading") {
                        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(modifier = Modifier.size(MuseIconSizes.iconMedium))
                        }
                    }
                    return@LazyColumn
                }
                if (loadFailed || channelConfig == null) {
                    item(key = "unavailable") {
                        Text(
                            stringResource(if (loadFailed) R.string.channel_settings_read_failed else R.string.ui106_channels_unavailable),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (loadFailed) {
                        item(key = "retry") {
                            MuseTextAction(stringResource(R.string.common_retry), onClick = { refreshAttempt++ })
                        }
                    }
                    return@LazyColumn
                }
                item(key = "channel_status_bar") {
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                        verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
                    ) {
                        Ux89ChannelListenerStatus(
                            enabled = channelConfig.enabled,
                            disconnected = channelConfig.accountDisconnected,
                            status = channelConfig.ux89CurrentRuntime(statuses[channelId]),
                        )
                        Text(
                            text = stringResource(R.string.channel_card_chats_count, entries.size),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (blockedLatest != null) {
                    item(key = "last_failure") {
                        FailureBanner(
                            message = channelFailureText(localizedResources, blockedLatest.dispatchErrorCode),
                            canRetry = blockedLatest.retryAvailable(),
                            onRetry = {
                                updateBlockedMessage(localizedResources, blockedLatest.dispatchId, retry = true)
                            },
                        )
                    }
                }
                if (entries.isEmpty() && archived.isEmpty()) {
                    item(key = "empty") { EmptyHint() }
                } else {
                    item(key = "search") {
                        MuseTextField(
                            value = query,
                            onValueChange = { query = it },
                            label = { Text(stringResource(R.string.ui106_channels_search_conversations)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                            leadingIcon = {
                                Icon(MuseIcons.search, contentDescription = null)
                            },
                        )
                    }
                    if (channelConfig.assistantId.isNotBlank()) {
                        item(key = "read_filter") {
                            MusePropertyOptions(
                                title = stringResource(R.string.channel_inbox_filter_title),
                                options = listOf(
                                    stringResource(R.string.channel_inbox_filter_all),
                                    stringResource(R.string.ui107_channels_unread),
                                ),
                                selectedIndex = if (unreadOnly) 1 else 0,
                                onSelect = { unreadOnly = it == 1 },
                            )
                        }
                    }
                    if (visibleEntries.isEmpty() && visibleArchives.isEmpty()) {
                        item(key = "no_matches") {
                            Text(
                                stringResource(
                                    if (unreadOnly && search.isEmpty()) R.string.ui107_channels_no_unread
                                    else R.string.ui106_channels_no_matches,
                                ),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                items(visibleEntries, key = { (from, _) -> "current:$from" }) { (from, conversation) ->
                    val meta = metas[ChannelContactMetaStore.key(replyScope, from)]
                    val resolvedName = ChannelContactMetaStore.resolvedName(replyScope, from, groupLabel)
                    val isGroup = meta?.isGroup == true || from.startsWith("group:")
                    ConversationCard(
                        displayName = resolvedName,
                        platform = platform,
                        isGroup = isGroup,
                        aiPaused = meta?.aiPaused == true,
                        showUnread = channelConfig.assistantId.isNotBlank(),
                        conversation = conversation,
                        onOpen = { openConversation(from, channelConfig.replyRouteId) },
                        onReset = { resetTarget = from },
                    )
                }
                if (visibleArchives.isNotEmpty()) {
                    item(key = "historical_conversations") {
                        Ui106ChannelsHeading(stringResource(R.string.channel_history_read_only))
                    }
                    items(visibleArchives, key = { (routeId, from, _) -> "archive:$routeId|$from" }) { (routeId, from, conversation) ->
                        val archiveScope = channelReplyScope(channelId, routeId)
                        val meta = metas[ChannelContactMetaStore.key(archiveScope, from)]
                        ConversationCard(
                            displayName = ChannelContactMetaStore.resolvedName(archiveScope, from, groupLabel),
                            platform = platform,
                            isGroup = meta?.isGroup == true || from.startsWith("group:"),
                            aiPaused = false,
                            showUnread = true,
                            conversation = conversation,
                            onOpen = { openConversation(from, routeId) },
                            onReset = null,
                        )
                    }
                }
            }
        }
    }

    ResetContextDialog(
        target = resetTarget,
        onConfirm = { from ->
            if (manager.channels.value.none { it.id == channelId && it.replyScope == replyScope }) {
                MuseToast.show(localizedResources.getString(R.string.channel_reply_route_changed))
            } else if (ChannelConversationStore.clear(replyScope, from)) {
                resetTarget = null
            } else {
                MuseToast.show(localizedResources.getString(R.string.channel_reset_failed))
            }
        },
        onDismiss = { resetTarget = null },
    )
}

@Composable
private fun ResetContextDialog(target: String?, onConfirm: (String) -> Unit, onDismiss: () -> Unit) {
    val from = target ?: return
    MuseDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.channel_conversation_reset_confirm_title),
        content = { Text(stringResource(R.string.channel_conversation_reset_confirm_text)) },
        confirmText = stringResource(R.string.channel_conversation_reset),
        onConfirm = { onConfirm(from) },
        destructive = true,
        dismissText = stringResource(R.string.common_cancel),
        onDismiss = onDismiss,
    )
}

@Composable
private fun ConversationCard(
    displayName: String,
    platform: ChannelPlatform,
    isGroup: Boolean,
    aiPaused: Boolean,
    showUnread: Boolean,
    conversation: ChannelConversationStore.Conversation,
    onOpen: () -> Unit,
    onReset: (() -> Unit)?,
) {
    val turns = conversation.turns
    val lastTurn = turns.lastOrNull()
    val timeText = remember(conversation.updatedAt) {
        if (conversation.updatedAt <= 0L) "" else MuseDateFormats.dateTimeShort().format(Date(conversation.updatedAt))
    }
    val colors = MaterialTheme.statusColors
    var menuOpen by remember { mutableStateOf(false) }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MuseShapes.medium,
        color = MaterialTheme.colorScheme.surface,
    ) {
        Row(
            modifier = Modifier.padding(MusePaddings.cardInner),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
        ) {
            Row(
                modifier = Modifier.weight(1f)
                    .heightIn(min = MuseIconSizes.touchTarget)
                    .clickable(onClick = onOpen),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
            ) {
                ContactAvatarWithPlatform(displayName = displayName, platform = platform, isGroup = isGroup)
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                ) {
                    Text(
                        text = displayName,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (aiPaused) {
                        Text(
                            text = stringResource(R.string.channel_badge_manual_paused),
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.warning,
                        )
                    }
                    if (showUnread && conversation.readLedger.unreadCount > 0L) ChannelUnreadLabel()
                    LastTurnPreview(lastTurn)
                    Text(
                        text = stringResource(R.string.channel_conversation_meta, turns.size, timeText),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (conversation.summary.isNotBlank()) SummaryLine(conversation.summary)
                }
            }
            if (onReset != null) {
                Box {
                    MuseTactileButton(
                        icon = MuseIcons.moreHorizontal,
                        contentDescription = stringResource(R.string.channel_card_more_cd),
                        onClick = { menuOpen = true },
                    )
                    MuseAnchoredMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }, alignEnd = true) {
                        MuseListItem(
                            onClick = {
                                menuOpen = false
                                onReset()
                            },
                            headlineContent = { Text(stringResource(R.string.channel_conversation_reset)) },
                        )
                    }
                }
            }
        }
    }
}

/** 联系人 id 展示美化。 */
internal fun prettifyContactLabel(raw: String, groupLabel: String = "Group"): String {
    val isGroup = raw.startsWith("group:")
    val core = raw.removePrefix("group:")
    val shown = if (core.length <= 20) core else core.take(10) + "…" + core.takeLast(6)
    return if (isGroup) groupLabel + " " + shown else shown
}

@Composable
private fun FailureBanner(message: String, canRetry: Boolean, onRetry: () -> Unit) {
    val colors = MaterialTheme.statusColors
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MuseShapes.medium,
        color = colors.errorContainer,
    ) {
        Column(
            modifier = Modifier.padding(MusePaddings.cardInner),
            verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
        ) {
            Text(
                text = stringResource(R.string.channel_last_failure, message),
                style = MaterialTheme.typography.bodySmall,
                color = colors.error,
            )
            if (canRetry) {
                Ui106ChannelsAction(text = stringResource(R.string.channel_card_retry_now), onClick = onRetry)
            }
        }
    }
}

@Composable
private fun EmptyHint() {
    Text(
        text = stringResource(R.string.channel_conversations_empty),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(MusePaddings.largeGap),
    )
}

@Composable
private fun LastTurnPreview(turn: ChannelConversationStore.Turn?) {
    val current = turn ?: return
    val roleLabel = stringResource(
        if (current.role == "assistant") {
            R.string.channel_conversation_role_assistant
        } else {
            R.string.channel_conversation_role_user
        },
    )
    Text(
        text = stringResource(
            R.string.channel_conversation_turn_line,
            roleLabel,
            current.text.ifBlank { stringResource(R.string.channel_conversation_attachment_placeholder) },
        ),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
private fun SummaryLine(summary: String) {
    Text(
        text = stringResource(R.string.channel_conversation_summary, summary),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}
