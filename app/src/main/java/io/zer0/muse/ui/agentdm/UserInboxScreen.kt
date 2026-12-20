package io.zer0.muse.ui.agentdm

import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.common.Logger
import io.zer0.common.Result
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.agentbot.AgentBotRepository
import io.zer0.muse.data.agentdm.AgentDmRepository
import io.zer0.muse.data.agentdm.UserInboxSender
import io.zer0.muse.data.agentdm.AgentMessageEntity
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.schedule.ScheduledTaskExecutionDao
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.ui.agentbot.Ui106BotDeskSurface
import io.zer0.muse.ui.chat.ListActionFeedback
import io.zer0.muse.ui.chat.rememberListAction
import io.zer0.muse.ui.common.form.MuseBottomSheet
import io.zer0.muse.ui.common.form.MuseChip
import io.zer0.muse.ui.common.form.MuseChipRole
import io.zer0.muse.ui.common.form.MuseChoiceRow
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.form.MuseTextAction
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.media.AssistantAvatar
import io.zer0.muse.ui.common.navigation.MuseTopBar
import io.zer0.muse.ui.common.state.MuseEmptyState
import io.zer0.muse.ui.common.state.MuseErrorStateBox
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.common.surface.MuseDivider
import io.zer0.muse.ui.common.surface.MusePageScaffold
import io.zer0.muse.ui.common.surface.MuseSurface
import io.zer0.muse.ui.theme.MuseDateFormats
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.accentColors
import java.util.Date
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import org.koin.compose.koinInject

private const val INBOX_PAGE_SIZE = 50

private sealed interface UserInboxFeed {
    data object Loading : UserInboxFeed
    data object Failed : UserInboxFeed
    data class Ready(val inbox: AgentDmRepository.UserInbox, val requestedLimit: Int) : UserInboxFeed
}

private sealed interface InboxSenders {
    data object Loading : InboxSenders
    data object Failed : InboxSenders
    data class Ready(val senders: List<UserInboxSender>) : InboxSenders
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
    var senderPickerOpen by rememberSaveable { mutableStateOf(false) }
    var allLimit by rememberSaveable { mutableIntStateOf(INBOX_PAGE_SIZE) }
    var filterLimit by rememberSaveable { mutableIntStateOf(INBOX_PAGE_SIZE) }
    var retry by remember { mutableIntStateOf(0) }
    var senderRetry by remember { mutableIntStateOf(0) }
    val senderState by key(repository, senderRetry) {
        remember(repository, senderRetry) {
            repository.observeUserInboxSenders()
                .map<List<UserInboxSender>, InboxSenders> { InboxSenders.Ready(it) }
                .catch { cause ->
                    Logger.w("UserInbox", "Could not load inbox senders", cause)
                    emit(InboxSenders.Failed)
                }
        }.collectAsStateWithLifecycle(initialValue = InboxSenders.Loading)
    }
    val senders = (senderState as? InboxSenders.Ready)?.senders.orEmpty()
    val all = senderId == null && !unreadOnly
    val allScroll = rememberLazyListState()
    val filteredScroll = key(senderId, unreadOnly) { rememberLazyListState() }
    val limit = if (all) allLimit else filterLimit
    val feed = remember(repository, senderId, unreadOnly, limit, retry) {
        repository.observeUserInbox(senderId, unreadOnly, limit)
            .map<AgentDmRepository.UserInbox, UserInboxFeed> { UserInboxFeed.Ready(it, limit) }
            .catch { cause ->
                Logger.w("UserInbox", "Could not load inbox", cause)
                emit(UserInboxFeed.Failed)
            }
    }
    val state by key(repository, senderId, unreadOnly) {
        feed.collectAsStateWithLifecycle(initialValue = UserInboxFeed.Loading)
    }

    MusePageScaffold(
        topBar = {
            MuseTopBar(title = stringResource(R.string.native_drawer_inbox), onBack = onBack, largeTitle = false, actions = {
                MuseTactileButton(
                    icon = MuseIcons.filter,
                    contentDescription = stringResource(R.string.user_inbox_filter_sender),
                    enabled = senderState !is InboxSenders.Ready || senders.isNotEmpty() || senderId != null,
                    onClick = { senderPickerOpen = true },
                )
            })
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            FlowRow(
                modifier = Modifier.selectableGroup().padding(horizontal = MusePaddings.screen, vertical = MuseSpacing.xs),
                horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
            ) {
                MuseChip(
                    chipRole = MuseChipRole.RadioButton,
                    selected = !unreadOnly,
                    label = stringResource(R.string.user_inbox_all),
                    onClick = {
                        if (unreadOnly) {
                            unreadOnly = false
                            filterLimit = INBOX_PAGE_SIZE
                        }
                    },
                )
                MuseChip(
                    chipRole = MuseChipRole.RadioButton,
                    selected = unreadOnly,
                    label = stringResource(R.string.agent_inbox_unread_state),
                    onClick = {
                        if (!unreadOnly) {
                            unreadOnly = true
                            filterLimit = INBOX_PAGE_SIZE
                        }
                    },
                )
                val sender = senders.firstOrNull { it.fromAgentId == senderId }
                senderId?.let { selected ->
                    MuseChip(
                        chipRole = MuseChipRole.Button,
                        selected = true,
                        label = inboxSenderFilterName(sender?.senderName.orEmpty(), assistantsById[selected]),
                        onClick = { senderPickerOpen = true },
                        trailingIcon = { Icon(MuseIcons.chevronDown, contentDescription = null) },
                    )
                }
            }
            when (val loaded = state) {
                UserInboxFeed.Loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { MuseSpinner() }
                UserInboxFeed.Failed -> MuseErrorStateBox(
                    message = stringResource(R.string.common_load_failed),
                    onRetry = { retry++ },
                )
                is UserInboxFeed.Ready -> if (loaded.inbox.isEmpty) {
                    MuseEmptyState(
                        icon = MuseIcons.inbox,
                        title = stringResource(if (unreadOnly) R.string.user_inbox_no_unread else R.string.user_inbox_empty),
                        actionText = when {
                            unreadOnly -> stringResource(R.string.user_inbox_all)
                            senderId != null -> stringResource(R.string.user_inbox_all_senders)
                            else -> null
                        },
                        onAction = if (unreadOnly || senderId != null) {
                            {
                                if (unreadOnly) unreadOnly = false else senderId = null
                                filterLimit = INBOX_PAGE_SIZE
                            }
                        } else {
                            null
                        },
                    )
                } else {
                    LazyColumn(
                        state = if (all) allScroll else filteredScroll,
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(
                            horizontal = MusePaddings.screen,
                            vertical = MuseSpacing.sm,
                        ),
                    ) {
                        items(loaded.inbox.messages, key = { it.id }) { message ->
                            if (message.id != loaded.inbox.messages.first().id) {
                                MuseDivider(startIndent = MuseSpacing.md)
                            }
                            UserInboxRow(
                                message = message,
                                sender = assistantsById[message.fromAgentId],
                                date = dateFormat.format(Date(message.createdAt)),
                                onClick = { onOpenMessage(message.id) },
                            )
                        }
                        if (loaded.inbox.hasMore) {
                            item(key = "more") {
                                Box(Modifier.fillMaxWidth().padding(vertical = MuseSpacing.xs), contentAlignment = Alignment.Center) {
                                    if (loaded.requestedLimit == limit) {
                                        MuseTextAction(
                                            text = stringResource(R.string.user_inbox_load_more),
                                            onClick = {
                                                if (all && allLimit == loaded.requestedLimit) {
                                                    allLimit += INBOX_PAGE_SIZE
                                                } else if (!all && filterLimit == loaded.requestedLimit) {
                                                    filterLimit += INBOX_PAGE_SIZE
                                                }
                                            },
                                        )
                                    } else {
                                        MuseSpinner()
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    if (senderPickerOpen) {
        val title = stringResource(R.string.user_inbox_filter_sender)
        MuseBottomSheet(
            onDismissRequest = { senderPickerOpen = false },
            paneTitle = title,
            headerContent = {
                Text(
                    title,
                    Modifier.semantics { heading() },
                    style = MaterialTheme.typography.titleMedium,
                )
            },
        ) {
            Ui106BotDeskSurface {
                Column(
                    modifier = Modifier.fillMaxWidth().selectableGroup(),
                    verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                ) {
                    val updateSender: (String?) -> Unit = { selected ->
                        if (senderId != selected) {
                            senderId = selected
                            filterLimit = INBOX_PAGE_SIZE
                        }
                        senderPickerOpen = false
                    }
                    MuseChoiceRow(
                        title = stringResource(R.string.user_inbox_all_senders),
                        selected = senderId == null,
                        onClick = { updateSender(null) },
                    )
                    when (senderState) {
                        InboxSenders.Loading -> MuseSpinner()
                        InboxSenders.Failed -> MuseErrorStateBox(
                            message = stringResource(R.string.common_load_failed),
                            onRetry = { senderRetry++ },
                        )
                        is InboxSenders.Ready -> Unit
                    }
                    senders.forEach { sender ->
                        MuseChoiceRow(
                            title = inboxSenderFilterName(sender.senderName, assistantsById[sender.fromAgentId]),
                            selected = senderId == sender.fromAgentId,
                            onClick = { updateSender(sender.fromAgentId) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun UserInboxRow(message: AgentMessageEntity, sender: AssistantEntity?, date: String, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val readState = stringResource(if (message.isRead) R.string.agent_inbox_read_state else R.string.agent_inbox_unread_state)
    MuseSurface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().semantics { stateDescription = readState },
        shape = MuseShapes.small,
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
                    if (!message.isRead) {
                        Box(
                            Modifier
                                .size(MuseSpacing.smTight)
                                .background(
                                    MaterialTheme.accentColors.accent,
                                    CircleShape,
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
                Text(date, style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun inboxSenderName(snapshot: String, assistant: AssistantEntity?): String =
    snapshot.ifBlank { assistant?.name.orEmpty().ifBlank { stringResource(R.string.skill_unknown_agent) } }

@Composable
private fun inboxSenderFilterName(snapshot: String, assistant: AssistantEntity?): String =
    assistant?.name?.takeIf(String::isNotBlank) ?: inboxSenderName(snapshot, assistant)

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

internal enum class InboxSourceAction {
    ORIGINAL, CONVERSATION, TASK, EXECUTION;

    fun available(source: UserInboxSource): Boolean = source.hasSession && when (this) {
        ORIGINAL -> source.hasOriginalMessage
        CONVERSATION -> true
        TASK -> source.canOpenTask
        EXECUTION -> source.canOpenScheduledExecution
    }

    fun matches(row: AgentMessageEntity, current: AgentMessageEntity?): Boolean {
        if (current == null || current.id != row.id || current.createdAt != row.createdAt ||
            current.fromAgentId != row.fromAgentId || current.toAgentId != row.toAgentId ||
            current.originSessionId != row.originSessionId || !current.localUserDelivery
        ) return false
        return when (this) {
            ORIGINAL -> current.sourceMessageId == row.sourceMessageId && row.sourceMessageId.isNotBlank()
            CONVERSATION -> true
            TASK -> current.taskId == row.taskId && row.taskId.isNotBlank() && current.scheduledExecutionId.isBlank()
            EXECUTION -> current.taskId == row.taskId && row.taskId.isNotBlank() &&
                current.scheduledExecutionId == row.scheduledExecutionId && row.scheduledExecutionId.isNotBlank()
        }
    }
}

internal suspend fun resolveUserInboxSource(
    message: AgentMessageEntity,
    sessions: SessionRepository,
    tasks: AgentBotRepository,
    scheduledExecutions: ScheduledTaskExecutionDao,
    requested: InboxSourceAction? = null,
): UserInboxSource {
    val session = sessions.getSearchConversation(message.originSessionId)?.takeIf { it.assistantId == message.fromAgentId }
        ?: return UserInboxSource(false, false, false)
    // Rechecking a tap must not read unrelated sources or change the requested destination.
    val sourceMessage = (requested == null || requested == InboxSourceAction.ORIGINAL) &&
        message.sourceMessageId.isNotBlank() &&
        sessions.getSearchConversation(session.id, message.sourceMessageId)?.assistantId == message.fromAgentId
    if (requested == InboxSourceAction.CONVERSATION || requested == InboxSourceAction.ORIGINAL) {
        return UserInboxSource(true, sourceMessage, false)
    }
    if (message.scheduledExecutionId.isNotBlank()) {
        val execution = scheduledExecutions.getExecution(message.taskId, message.scheduledExecutionId)
        val matches = execution != null && execution.taskId == message.taskId && execution.id == message.scheduledExecutionId &&
            execution.resultSessionId == session.id && execution.resultAssistantId == message.fromAgentId
        return UserInboxSource(true, sourceMessage, canOpenTask = false, canOpenScheduledExecution = matches)
    }
    val task = message.taskId.takeIf(String::isNotBlank)?.let { tasks.getTask(it) }
    val canOpenTask = !session.archived && session.isAgentSession &&
        task != null && task.taskId == message.taskId && tasks.ownsBoardTask(task, message.fromAgentId, session.id)
    return UserInboxSource(true, sourceMessage, canOpenTask)
}

@Composable
internal fun UserInboxMessageScreen(
    id: String,
    onBack: () -> Unit,
    onOpenConversation: suspend (String, String?) -> Boolean,
    onOpenTask: suspend (String, String) -> Boolean,
    onOpenScheduledExecution: suspend (String, String) -> Boolean,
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
    val state by key(repository, id) {
        messageFlow.collectAsStateWithLifecycle(initialValue = UserInboxMessageState.Loading)
    }
    val message = (state as? UserInboxMessageState.Ready)?.message
    val assistants by assistantRepository.observeAll.collectAsStateWithLifecycle(initialValue = emptyList())
    val sender = assistants.firstOrNull { it.id == message?.fromAgentId }
    val dateFormat = remember { MuseDateFormats.dateTimeShort() }
    val opening = key(id) { rememberListAction() }
    val currentMessage by rememberUpdatedState(message)
    val navigation = remember(id) { InboxNavigation() }
    var sourceRetry by remember(id) { mutableIntStateOf(0) }
    LifecycleResumeEffect(id) {
        if (navigation.resume()) sourceRetry++
        onPauseOrDispose { navigation.leave() }
    }
    fun openSource(row: AgentMessageEntity, requested: InboxSourceAction, action: suspend () -> Boolean) {
        if (row.id != id || !navigation.available || opening.pending) return
        opening.submit(onSuccess = {}) {
            navigation.open(
                valid = {
                    val valid = resultOf {
                        val live = repository.observeUserInboxMessage(id).first()
                        requested.matches(row, live) &&
                            requested.available(resolveUserInboxSource(row, sessions, tasks, scheduledExecutions, requested)) &&
                            requested.matches(row, currentMessage)
                    }.onError { _, cause -> Logger.w("UserInbox", "Could not recheck source", cause) }
                        .getOrNull() == true
                    if (!valid) sourceRetry++
                    valid
                },
                action = action,
            )
        }
    }
    val markRead = key(id) { rememberListAction() }
    val source by key(id, message?.copy(isRead = false), sourceRetry) {
        produceState<Result<UserInboxSource>?>(null, message?.id) {
            val target = message ?: return@produceState
            value = resultOf { resolveUserInboxSource(target, sessions, tasks, scheduledExecutions) }
                .onError { _, cause -> Logger.w("UserInbox", "Could not resolve message source", cause) }
        }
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
            title = stringResource(R.string.ui106_botdesk_inbox_detail),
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
                    Ui106BotDeskSurface {
                        Column(
                            Modifier.padding(MusePaddings.cardInner),
                            verticalArrangement = Arrangement.spacedBy(MuseSpacing.md),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(MuseSpacing.md),
                            ) {
                                if (sender != null) AssistantAvatar(assistant = sender, showBuiltInBotPortrait = true)
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(MuseSpacing.xxs)) {
                                    Text(
                                        inboxSenderName(row.senderName, sender), Modifier.semantics { heading() },
                                        style = MaterialTheme.typography.titleMedium,
                                    )
                                    Text(dateFormat.format(Date(row.createdAt)), style = MaterialTheme.typography.labelMedium,
                                        color = colors.onSurfaceVariant)
                                }
                            }
                            MuseDivider(startIndent = MuseSpacing.xxs)
                            SelectionContainer {
                                io.zer0.muse.ui.markdown.MarkdownText(
                                    text = row.content,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = colors.onSurface,
                                )
                            }
                        }
                    }
                    Text(
                        stringResource(R.string.ui106_botdesk_inbox_source), Modifier.semantics { heading() },
                        style = MaterialTheme.typography.titleMedium,
                    )
                    val resolved = source?.getOrNull()
                    when {
                        source == null -> MuseSpinner()
                        resolved == null -> MuseErrorStateBox(stringResource(R.string.common_load_failed), onRetry = { sourceRetry++ })
                        !resolved.hasSession -> Text(stringResource(R.string.user_inbox_source_unavailable))
                        else -> {
                            if (resolved.canOpenScheduledExecution) {
                                MuseTextAction(
                                    text = stringResource(R.string.user_inbox_open_execution),
                                    enabled = navigation.available && !opening.pending,
                                    onClick = {
                                        openSource(row, InboxSourceAction.EXECUTION) {
                                            onOpenScheduledExecution(row.taskId, row.scheduledExecutionId)
                                        }
                                    },
                                )
                            } else if (resolved.canOpenTask) {
                                MuseTextAction(
                                    text = stringResource(R.string.agent_dm_open_task),
                                    enabled = navigation.available && !opening.pending,
                                    onClick = {
                                        openSource(row, InboxSourceAction.TASK) { onOpenTask(row.taskId, row.originSessionId) }
                                    },
                                )
                            } else if (row.taskId.isNotBlank()) {
                                Text(stringResource(R.string.agent_dm_task_unavailable))
                            }
                            MuseTextAction(
                                text = stringResource(
                                    if (resolved.hasOriginalMessage) R.string.user_inbox_open_original else R.string.user_inbox_open_conversation,
                                ),
                                enabled = navigation.available && !opening.pending,
                                onClick = {
                                    if (resolved.hasOriginalMessage) {
                                        openSource(row, InboxSourceAction.ORIGINAL) {
                                            onOpenConversation(row.originSessionId, row.sourceMessageId)
                                        }
                                    } else {
                                        openSource(row, InboxSourceAction.CONVERSATION) {
                                            onOpenConversation(row.originSessionId, null)
                                        }
                                    }
                                },
                            )
                            if (!resolved.hasOriginalMessage) Text(stringResource(R.string.user_inbox_original_missing))
                        }
                    }
                    ListActionFeedback(opening, R.string.chat_open_session_failed)
                    if (resolved != null && (opening.failed || !resolved.hasSession)) {
                        MuseTextAction(
                            text = stringResource(R.string.common_retry),
                            enabled = navigation.available && !opening.pending,
                            onClick = { sourceRetry++ },
                        )
                    }
                    ListActionFeedback(markRead, R.string.user_inbox_mark_read_failed)
                    if (markRead.failed) {
                        MuseTextAction(stringResource(R.string.user_inbox_mark_read), onClick = { markAsRead() })
                    }
                }
            }
        }
    }
}

// A successful synchronous navigation must stay consumed until the entry resumes.
internal class InboxNavigation {
    private var revision = 0
    var available by mutableStateOf(false)
        private set

    fun resume(): Boolean {
        val returning = revision != 0
        revision++
        available = true
        return returning
    }

    fun leave() {
        revision++
        available = false
    }

    suspend fun open(valid: suspend () -> Boolean, action: suspend () -> Boolean): Boolean {
        if (!available) return false
        val started = revision
        available = false
        var accepted = false
        try {
            if (!valid() || revision != started) return false
            accepted = action()
            return accepted
        } finally {
            if (!accepted && revision == started) available = true
        }
    }
}
