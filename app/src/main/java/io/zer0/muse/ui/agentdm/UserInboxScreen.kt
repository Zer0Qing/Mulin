package io.zer0.muse.ui.agentdm

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import io.zer0.muse.ui.theme.accentColors
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.common.Logger
import io.zer0.common.Result
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.agentbot.AgentBotRepository
import io.zer0.muse.data.agentdm.AgentDmRepository
import io.zer0.muse.data.agentdm.AgentMessageEntity
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.data.schedule.ScheduledTaskExecutionDao
import io.zer0.muse.ui.chat.ListActionFeedback
import io.zer0.muse.ui.chat.rememberListAction
import io.zer0.muse.ui.common.MuseFloatingActionItem
import io.zer0.muse.ui.common.form.MuseChip
import io.zer0.muse.ui.common.form.MuseTextAction
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.media.AssistantAvatar
import io.zer0.muse.ui.common.navigation.MuseTopBar
import io.zer0.muse.ui.common.navigation.MuseTopBarMenu
import io.zer0.muse.ui.common.state.MuseEmptyState
import io.zer0.muse.ui.common.state.MuseErrorStateBox
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.common.surface.MusePageScaffold
import io.zer0.muse.ui.theme.MuseDateFormats
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSpacing
import java.util.Date
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import org.koin.compose.koinInject

private const val INBOX_PAGE_SIZE = 50

private sealed interface UserInboxFeed {
    data object Loading : UserInboxFeed
    data object Failed : UserInboxFeed
    data class Ready(val messages: List<AgentMessageEntity>, val hasMore: Boolean) : UserInboxFeed
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun UserInboxScreen(
    onBack: () -> Unit,
    onOpenMessage: (String) -> Unit,
    repository: AgentDmRepository = koinInject(),
    assistantRepository: AssistantRepository = koinInject(),
) {
    val assistants by assistantRepository.observeAll.collectAsStateWithLifecycle(initialValue = emptyList())
    val assistantsById = remember(assistants) { assistants.associateBy { it.id } }
    val dateFormat = remember { MuseDateFormats.dateTimeShort() }
    var senderId by rememberSaveable { mutableStateOf<String?>(null) }
    var unreadOnly by rememberSaveable { mutableStateOf(false) }
    var allLimit by rememberSaveable { mutableIntStateOf(INBOX_PAGE_SIZE) }
    var filterLimit by rememberSaveable { mutableIntStateOf(INBOX_PAGE_SIZE) }
    var retry by remember { mutableIntStateOf(0) }
    val senders by remember(repository, retry) {
        repository.observeUserInboxSenders().catch { cause ->
            Logger.w("UserInbox", "Could not load inbox senders", cause)
            emit(emptyList())
        }
    }.collectAsStateWithLifecycle(initialValue = emptyList())
    val all = senderId == null && !unreadOnly
    val allScroll = rememberLazyListState()
    val filteredScroll = rememberLazyListState()
    val limit = if (all) allLimit else filterLimit
    val feed = remember(repository, senderId, unreadOnly, limit, retry) {
        repository.observeUserInbox(senderId, unreadOnly, limit)
            .map<AgentDmRepository.UserInbox, UserInboxFeed> { UserInboxFeed.Ready(it.messages, it.hasMore) }
            .catch { cause ->
                Logger.w("UserInbox", "Could not load inbox", cause)
                emit(UserInboxFeed.Failed)
            }
    }
    val state by feed.collectAsStateWithLifecycle(initialValue = UserInboxFeed.Loading)
    LaunchedEffect(senderId, unreadOnly) {
        if (!all) filteredScroll.requestScrollToItem(0)
    }

    MusePageScaffold(
        topBar = {
            MuseTopBar(title = stringResource(R.string.native_drawer_inbox), onBack = onBack, largeTitle = false, actions = {
                val allSenders = MuseFloatingActionItem(
                    "all", MuseIcons.users, stringResource(R.string.user_inbox_all_senders), checked = senderId == null,
                    onClick = {
                        senderId = null
                        filterLimit = INBOX_PAGE_SIZE
                    },
                )
                MuseTopBarMenu(
                    contentDescription = stringResource(R.string.user_inbox_filter_sender),
                    enabled = senders.isNotEmpty(),
                    items = listOf(allSenders) + senders.map { sender ->
                        MuseFloatingActionItem(
                            key = sender.fromAgentId,
                            icon = MuseIcons.user,
                            label = inboxSenderName(sender.senderName, assistantsById[sender.fromAgentId]),
                            checked = senderId == sender.fromAgentId,
                            onClick = {
                                senderId = sender.fromAgentId
                                filterLimit = INBOX_PAGE_SIZE
                            },
                        )
                    },
                )
            })
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            FlowRow(
                modifier = Modifier.padding(horizontal = MusePaddings.screen, vertical = MuseSpacing.xs),
                horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
            ) {
                MuseChip(
                    selected = !unreadOnly,
                    label = stringResource(R.string.user_inbox_all),
                    onClick = {
                        unreadOnly = false
                        filterLimit = INBOX_PAGE_SIZE
                    },
                )
                MuseChip(
                    selected = unreadOnly,
                    label = stringResource(R.string.agent_inbox_unread_state),
                    onClick = {
                        unreadOnly = true
                        filterLimit = INBOX_PAGE_SIZE
                    },
                )
                val sender = senders.firstOrNull { it.fromAgentId == senderId }
                if (sender != null) {
                    MuseChip(
                        selected = true,
                        label = inboxSenderName(sender.senderName, assistantsById[sender.fromAgentId]),
                        onClick = {
                        senderId = null
                        filterLimit = INBOX_PAGE_SIZE
                    },
                    )
                }
            }
            when (val loaded = state) {
                UserInboxFeed.Loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { MuseSpinner() }
                UserInboxFeed.Failed -> MuseErrorStateBox(
                    message = stringResource(R.string.common_load_failed),
                    onRetry = { retry++ },
                )
                is UserInboxFeed.Ready -> if (loaded.messages.isEmpty()) {
                    MuseEmptyState(
                        icon = MuseIcons.inbox,
                        title = stringResource(if (unreadOnly) R.string.user_inbox_no_unread else R.string.user_inbox_empty),
                    )
                } else {
                    LazyColumn(
                        state = if (all) allScroll else filteredScroll,
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(
                            horizontal = MusePaddings.screen,
                            vertical = MuseSpacing.sm,
                        ),
                        verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                    ) {
                        items(loaded.messages, key = { it.id }) { message ->
                            UserInboxRow(
                                message = message,
                                sender = assistantsById[message.fromAgentId],
                                date = dateFormat.format(Date(message.createdAt)),
                                onClick = { onOpenMessage(message.id) },
                            )
                        }
                        if (loaded.hasMore) {
                            item(key = "more") {
                                Box(Modifier.fillMaxWidth().padding(vertical = MuseSpacing.xs), contentAlignment = Alignment.Center) {
                                    MuseTextAction(
                                        text = stringResource(R.string.user_inbox_load_more),
                                        onClick = { if (all) allLimit += INBOX_PAGE_SIZE else filterLimit += INBOX_PAGE_SIZE },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun UserInboxRow(message: AgentMessageEntity, sender: AssistantEntity?, date: String, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val unread = stringResource(R.string.agent_inbox_unread_state)
    io.zer0.muse.ui.common.surface.MuseSurface(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .semantics { if (!message.isRead) stateDescription = unread },
        shape = io.zer0.muse.ui.theme.MuseShapes.extraLarge,
        color = colors.surface,
        border = androidx.compose.foundation.BorderStroke(
            io.zer0.muse.ui.theme.MuseBorderWidth.hairline,
            colors.outlineVariant,
        ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = MuseIconSizes.touchTarget)
                .padding(horizontal = MuseSpacing.lg, vertical = MuseSpacing.md),
            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.md),
            verticalAlignment = Alignment.Top,
        ) {
            if (sender != null) {
                AssistantAvatar(assistant = sender, showBuiltInBotPortrait = true)
            } else {
                Icon(MuseIcons.user, contentDescription = null, tint = colors.onSurfaceVariant)
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                ) {
                    Text(
                        text = inboxSenderName(message.senderName, sender),
                        style = MaterialTheme.typography.titleSmall,
                        color = colors.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = date,
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.onSurfaceVariant,
                        maxLines = 1,
                    )
                    if (!message.isRead) {
                        Box(
                            Modifier
                                .size(MuseSpacing.smTight)
                                .background(
                                    MaterialTheme.accentColors.accent,
                                    androidx.compose.foundation.shape.CircleShape,
                                ),
                        )
                    }
                }
                Text(
                    text = message.content,
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun inboxSenderName(snapshot: String, assistant: AssistantEntity?): String =
    assistant?.name?.takeIf(String::isNotBlank) ?: snapshot.ifBlank { stringResource(R.string.skill_unknown_agent) }

private sealed interface UserInboxMessageState {
    data object Loading : UserInboxMessageState
    data object Failed : UserInboxMessageState
    data object Missing : UserInboxMessageState
    data class Ready(val message: AgentMessageEntity) : UserInboxMessageState
}

internal data class UserInboxSource(
    val hasSession: Boolean,
    val hasOriginalMessage: Boolean,
    val canOpenTask: Boolean,
    val canOpenScheduledExecution: Boolean = false,
)

internal suspend fun resolveUserInboxSource(
    message: AgentMessageEntity,
    sessions: SessionRepository,
    tasks: AgentBotRepository,
    scheduledExecutions: ScheduledTaskExecutionDao,
): UserInboxSource {
    val session = sessions.getSearchConversation(message.originSessionId)?.takeIf { it.assistantId == message.fromAgentId }
        ?: return UserInboxSource(false, false, false)
    val sourceMessage = message.sourceMessageId.isNotBlank() && sessions.getSearchConversation(session.id, message.sourceMessageId) != null
    if (message.scheduledExecutionId.isNotBlank()) {
        val execution = scheduledExecutions.getExecution(message.taskId, message.scheduledExecutionId)
        val matches = execution != null && execution.resultSessionId == session.id && execution.resultAssistantId == message.fromAgentId
        return UserInboxSource(true, sourceMessage, canOpenTask = false, canOpenScheduledExecution = matches)
    }
    val task = message.taskId.takeIf(String::isNotBlank)?.let { tasks.getTask(it) }
    val canOpenTask = !session.archived && session.isAgentSession &&
        task != null && task.originSessionId == session.id && task.botId == message.fromAgentId
    return UserInboxSource(true, sourceMessage, canOpenTask)
}

@Composable
internal fun UserInboxMessageScreen(
    id: String,
    onBack: () -> Unit,
    onOpenConversation: suspend (String, String?) -> Boolean,
    onOpenTask: suspend (String, String) -> Boolean,
    onOpenScheduledExecution: (String, String) -> Unit,
    repository: AgentDmRepository = koinInject(),
    assistantRepository: AssistantRepository = koinInject(),
    sessions: SessionRepository = koinInject(),
    tasks: AgentBotRepository = koinInject(),
    scheduledExecutions: ScheduledTaskExecutionDao = koinInject(),
) {
    var retry by remember { mutableIntStateOf(0) }
    val messageFlow = remember(repository, id, retry) {
        repository.observeUserInboxMessage(id)
            .map<AgentMessageEntity?, UserInboxMessageState> {
                if (it == null) UserInboxMessageState.Missing else UserInboxMessageState.Ready(it)
            }
            .catch { cause ->
                Logger.w("UserInbox", "Could not load inbox message", cause)
                emit(UserInboxMessageState.Failed)
            }
    }
    val state by messageFlow.collectAsStateWithLifecycle(initialValue = UserInboxMessageState.Loading)
    val message = (state as? UserInboxMessageState.Ready)?.message
    val assistants by assistantRepository.observeAll.collectAsStateWithLifecycle(initialValue = emptyList())
    val sender = assistants.firstOrNull { it.id == message?.fromAgentId }
    val dateFormat = remember { MuseDateFormats.dateTimeShort() }
    val opening = rememberListAction()
    val markRead = rememberListAction()
    var sourceRetry by remember { mutableIntStateOf(0) }
    val source by produceState<Result<UserInboxSource>?>(null, message?.id, sourceRetry) {
        val target = message ?: return@produceState
        value = null
        value = resultOf { resolveUserInboxSource(target, sessions, tasks, scheduledExecutions) }
            .onError { _, cause -> Logger.w("UserInbox", "Could not resolve message source", cause) }
    }

    val markAsRead = {
        markRead.submit(onSuccess = {}) {
            resultOf { repository.markUserInboxMessageRead(id) }
                .onError { _, cause -> Logger.w("UserInbox", "Could not mark inbox message read", cause) }
                .isSuccess
        }
    }
    LaunchedEffect(id, message?.isRead) {
        if (message?.isRead == false) markAsRead()
    }
    MusePageScaffold(topBar = {
        MuseTopBar(
            title = if (message == null) stringResource(R.string.native_drawer_inbox) else inboxSenderName(message.senderName, sender),
            onBack = onBack,
            largeTitle = false,
        )
    }) { padding ->
        Column(
            modifier = Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState())
                .padding(horizontal = MusePaddings.screen, vertical = MuseSpacing.md),
            verticalArrangement = Arrangement.spacedBy(MuseSpacing.md),
        ) {
            when (val loaded = state) {
                UserInboxMessageState.Loading -> MuseSpinner()
                UserInboxMessageState.Failed -> MuseErrorStateBox(stringResource(R.string.common_load_failed), onRetry = { retry++ })
                UserInboxMessageState.Missing -> Text(stringResource(R.string.user_inbox_message_missing))
                is UserInboxMessageState.Ready -> {
                    val row = loaded.message
                    val colors = MaterialTheme.colorScheme
                    Text(
                        text = dateFormat.format(Date(row.createdAt)),
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.onSurfaceVariant,
                        modifier = Modifier.padding(start = MuseSpacing.xs),
                    )
                    io.zer0.muse.ui.common.surface.MuseSurface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = io.zer0.muse.ui.theme.MuseShapes.extraLarge,
                        color = colors.surface,
                        border = androidx.compose.foundation.BorderStroke(
                            io.zer0.muse.ui.theme.MuseBorderWidth.hairline,
                            colors.outlineVariant,
                        ),
                    ) {
                        Box(Modifier.padding(horizontal = MuseSpacing.lg, vertical = MuseSpacing.md)) {
                            SelectionContainer {
                                io.zer0.muse.ui.markdown.MarkdownText(
                                    text = row.content,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = colors.onSurface,
                                )
                            }
                        }
                    }
                    val resolved = source?.getOrNull()
                    when {
                        source == null -> MuseSpinner()
                        resolved == null -> MuseErrorStateBox(stringResource(R.string.common_load_failed), onRetry = { sourceRetry++ })
                        !resolved.hasSession -> Text(stringResource(R.string.user_inbox_source_unavailable))
                        else -> {
                            if (resolved.canOpenScheduledExecution) {
                                MuseTextAction(
                                    text = stringResource(R.string.user_inbox_open_execution),
                                    onClick = { onOpenScheduledExecution(row.taskId, row.scheduledExecutionId) },
                                )
                            } else if (resolved.canOpenTask) {
                                MuseTextAction(
                                    text = stringResource(R.string.agent_dm_open_task),
                                    enabled = !opening.pending,
                                    onClick = {
                                        opening.submit(onSuccess = {}) { onOpenTask(row.taskId, row.originSessionId) }
                                    },
                                )
                            } else if (row.taskId.isNotBlank()) {
                                Text(stringResource(R.string.agent_dm_task_unavailable))
                            }
                            MuseTextAction(
                                text = stringResource(if (resolved.hasOriginalMessage) R.string.user_inbox_open_original else R.string.user_inbox_open_conversation),
                                enabled = !opening.pending,
                                onClick = {
                                    opening.submit(onSuccess = {}) {
                                        onOpenConversation(row.originSessionId, row.sourceMessageId.takeIf { resolved.hasOriginalMessage })
                                    }
                                },
                            )
                            if (!resolved.hasOriginalMessage) Text(stringResource(R.string.user_inbox_original_missing))
                        }
                    }
                    ListActionFeedback(opening, R.string.chat_open_session_failed)
                    ListActionFeedback(markRead, R.string.common_save_failed)
                    if (markRead.failed) MuseTextAction(stringResource(R.string.common_retry), onClick = { markAsRead() })
                }
            }
        }
    }
}
