package io.zer0.muse.ui.agentdm

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.common.Logger
import io.zer0.common.Result
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.agentbot.AgentBotRepository
import io.zer0.muse.data.agentbot.BotTaskEntity
import io.zer0.muse.data.agentdm.AgentDmRepository
import io.zer0.muse.data.agentdm.AgentMessageEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.tools.TeamReplyKey
import io.zer0.muse.ui.agentbot.Ui106BotDeskSurface
import io.zer0.muse.ui.chat.ListActionFeedback
import io.zer0.muse.ui.chat.rememberListAction
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.form.MuseTextAction
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.navigation.MuseTopBar
import io.zer0.muse.ui.common.state.MuseEmptyState
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.common.surface.MuseDivider
import io.zer0.muse.ui.common.surface.MusePageScaffold
import io.zer0.muse.ui.common.surface.MuseSurface
import io.zer0.muse.ui.theme.MuseBotHeaderSizes
import io.zer0.muse.ui.theme.MuseDateFormats
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.accentColors
import java.util.Date
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import org.koin.compose.koinInject

private const val PageSize = 50

private sealed interface InboxState {
    data object Loading : InboxState
    data object Failed : InboxState
    data class Ready(val inbox: AgentDmRepository.Inbox, val limit: Int) : InboxState
}

@Composable
fun AgentDmScreen(
    onBack: () -> Unit,
    onOpenTask: (suspend (taskId: String, originSessionId: String) -> Boolean)? = null,
    repository: AgentDmRepository = koinInject(),
    assistantRepository: AssistantRepository = koinInject(),
    taskRepository: AgentBotRepository = koinInject(),
) {
    val assistants by assistantRepository.observeAll.collectAsStateWithLifecycle(initialValue = emptyList())
    val names = remember(assistants) { assistants.associate { it.id to it.name } }
    val unknownAgent = stringResource(R.string.skill_unknown_agent)
    val dateFormat = remember { MuseDateFormats.dateTimeShort() }
    var selected by remember { mutableStateOf<AgentMessageEntity?>(null) }
    var limit by remember { mutableIntStateOf(PageSize) }
    var reload by remember { mutableIntStateOf(0) }
    val feed by remember(repository, limit, reload) {
        val requested = limit
        repository.observeInbox(requested).map<AgentDmRepository.Inbox, InboxState> { InboxState.Ready(it, requested) }
            .catch { cause ->
                Logger.w("AgentDmScreen", "Could not load the Agent inbox", cause)
                emit(InboxState.Failed)
            }
    }.collectAsStateWithLifecycle(initialValue = InboxState.Loading)
    val inbox = (feed as? InboxState.Ready)?.inbox
    val markAll = rememberListAction()

    MusePageScaffold(
        topBar = {
            MuseTopBar(title = stringResource(R.string.settings141_scope_dm), onBack = onBack, actions = {
                if ((inbox?.unread ?: 0) > 0 || markAll.pending) {
                    MuseTactileButton(
                        icon = MuseIcons.check,
                        enabled = !markAll.pending,
                        onClick = {
                            markAll.submit(onSuccess = {}) {
                                markReadInInbox {
                                    repository.markInboxRead()
                                    true
                                }
                            }
                        },
                        contentDescription = stringResource(R.string.agent_dm_mark_all_read),
                    )
                }
            })
        },
    ) { padding ->
        when (val state = feed) {
            InboxState.Loading -> Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) { MuseSpinner() }
            InboxState.Failed -> Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                MuseEmptyState(
                    icon = MuseIcons.inbox,
                    title = stringResource(R.string.common_load_failed),
                    actionText = stringResource(R.string.common_retry),
                    onAction = { reload++ },
                )
            }
            is InboxState.Ready -> if (state.inbox.messages.isEmpty()) {
                Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                    MuseEmptyState(
                        icon = MuseIcons.inbox,
                        title = stringResource(R.string.agent_dm_empty),
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize().padding(padding).padding(horizontal = MusePaddings.screen),
                ) {
                    item(key = "inbox_status") {
                        if (state.inbox.unread > 0) {
                            Text(
                                stringResource(R.string.agent_dm_unread_count, state.inbox.unread),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(vertical = MuseSpacing.xs),
                            )
                        }
                        ListActionFeedback(markAll, R.string.common_save_failed)
                    }
                    items(state.inbox.messages, key = { "message:${it.id}" }) { message ->
                        if (message.id != state.inbox.messages.first().id) {
                            MuseDivider(startIndent = MuseSpacing.md)
                        }
                        AgentMessageCard(
                            message = message,
                            participants = message.participantLabel(names, unknownAgent),
                            date = dateFormat.format(Date(message.createdAt)),
                            onClick = { selected = message },
                        )
                    }
                    if (state.inbox.hasMore) {
                        item(key = "more") {
                            if (state.limit == limit) {
                                MuseTextAction(text = stringResource(R.string.quick_notes_load_more), onClick = { limit += PageSize })
                            } else {
                                MuseSpinner()
                            }
                        }
                    }
                }
            }
        }
    }

    selected?.let { entry ->
        val message = inbox?.messages?.firstOrNull { it.id == entry.id } ?: entry
        key(message.id) {
            MessageDetail(
                message = message,
                participants = message.participantLabel(names, unknownAgent),
                date = dateFormat.format(Date(message.createdAt)),
                repository = repository,
                taskRepository = taskRepository,
                onOpenTask = onOpenTask,
                onClose = { selected = null },
            )
        }
    }
}

@Composable
private fun AgentMessageCard(message: AgentMessageEntity, participants: String, date: String, onClick: () -> Unit) {
    val readState = stringResource(if (message.isRead) R.string.agent_inbox_read_state else R.string.agent_inbox_unread_state)
    MuseSurface(
        onClick = onClick,
        shape = MuseShapes.small,
        modifier = Modifier.fillMaxWidth().heightIn(min = MuseIconSizes.touchTarget).semantics {
            stateDescription = readState
        },
    ) {
        Column(Modifier.padding(MuseSpacing.md), verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
                Box(
                    Modifier.size(MuseBotHeaderSizes.statusDot)
                        .background(
                            if (message.isRead) androidx.compose.ui.graphics.Color.Transparent else MaterialTheme.accentColors.accent,
                            CircleShape,
                        ),
                )
                Text(
                    participants,
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(displayAgentMessage(message), style = MaterialTheme.typography.bodyMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
            Text(date, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun MessageDetail(
    message: AgentMessageEntity,
    participants: String,
    date: String,
    repository: AgentDmRepository,
    taskRepository: AgentBotRepository,
    onOpenTask: (suspend (String, String) -> Boolean)?,
    onClose: () -> Unit,
) {
    val markRead = rememberListAction()
    val opening = rememberListAction()
    val hasTaskReference = message.taskId.isNotBlank() && onOpenTask != null
    var lookupRetry by remember { mutableIntStateOf(0) }
    val linkedTask by produceState<Result<BotTaskEntity?>?>(null, message.id, lookupRetry) {
        if (hasTaskReference) {
            value = null
            value = resultOf { resolveInboxTask(message, repository, taskRepository) }
                .onError { _, cause -> Logger.w("AgentDmScreen", "Could not resolve a linked task", cause) }
        }
    }
    val task = linkedTask?.getOrNull()
    val markMessage = { markRead.submit(onSuccess = {}) { markReadInInbox { repository.markRead(message.id) > 0 } } }
    LaunchedEffect(message.id, message.isRead) { if (!message.isRead) markMessage() }
    val dismiss = { if (!opening.pending) onClose() }
    MuseDialog(
        onDismissRequest = dismiss,
        title = participants,
        content = {
            Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                Ui106BotDeskSurface {
                    Column(Modifier.padding(MusePaddings.cardInner), verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                        Text(date, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        SelectionContainer { Text(displayAgentMessage(message), style = MaterialTheme.typography.bodyMedium) }
                    }
                }
                if (hasTaskReference) {
                    when {
                        linkedTask == null -> MuseSpinner()
                        linkedTask?.isSuccess == false -> {
                            Text(stringResource(R.string.common_load_failed), style = MaterialTheme.typography.bodySmall)
                            MuseTextAction(text = stringResource(R.string.common_retry), onClick = { lookupRetry++ })
                        }
                        task == null -> Text(stringResource(R.string.agent_dm_task_unavailable), style = MaterialTheme.typography.bodySmall)
                        else -> MuseTextAction(
                            text = stringResource(R.string.agent_dm_open_task),
                            enabled = !opening.pending,
                            onClick = {
                                if (onOpenTask != null) {
                                    opening.submit(onSuccess = onClose) {
                                        val current = resultOf { resolveInboxTask(message, repository, taskRepository) }
                                            .onError { _, cause -> Logger.w("AgentDmScreen", "Could not recheck task", cause) }
                                            .getOrNull()
                                        current != null && current.taskId == task.taskId &&
                                            current.originSessionId == task.originSessionId &&
                                            onOpenTask(current.taskId, current.originSessionId)
                                    }
                                }
                            },
                        )
                    }
                }
                ListActionFeedback(markRead, R.string.common_save_failed)
                if (markRead.failed && !message.isRead) {
                    MuseTextAction(text = stringResource(R.string.common_retry), onClick = markMessage)
                }
                ListActionFeedback(opening, R.string.chat_open_session_failed)
            }
        },
        confirmText = stringResource(R.string.common_close),
        confirmEnabled = !opening.pending,
        onConfirm = dismiss,
        dismissText = null,
        onDismiss = dismiss,
    )
}

private suspend fun markReadInInbox(operation: suspend () -> Boolean): Boolean = resultOf { operation() }
    .onError { _, cause -> Logger.w("AgentDmScreen", "Could not mark inbox messages read", cause) }
    .getOrNull() == true

private fun AgentMessageEntity.participantLabel(names: Map<String, String>, fallback: String): String =
    "${names[fromAgentId]?.ifBlank { fallback } ?: fallback} → ${names[toAgentId]?.ifBlank { fallback } ?: fallback}"

internal fun displayAgentMessage(message: AgentMessageEntity): String =
    TeamReplyKey.replyBody(message.requestId, message.content) ?: message.content

internal suspend fun resolveInboxTask(
    message: AgentMessageEntity,
    repository: AgentDmRepository,
    tasks: AgentBotRepository,
): BotTaskEntity? {
    val request = TeamReplyKey.requestId(message.requestId)
    val direct = message.taskId.takeIf { it != request }?.let { tasks.getTask(it) }
    if (direct != null) return direct.takeIf { it.originSessionId.isNotBlank() }
    val parent = repository.legacyParentTaskId(message) ?: return null
    return tasks.getTask(parent)?.takeIf { it.originSessionId.isNotBlank() }
}
