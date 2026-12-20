package io.zer0.muse.ui.agentbot

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.agentbot.AgentBotUiState
import io.zer0.muse.data.agentbot.BotLiveFeatures
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseDateFormats
import io.zer0.muse.ui.theme.MuseElevation
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.pill
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import java.text.NumberFormat
import java.util.Date

@Composable
internal fun BotCasualTranscriptJump(
    unreadState: State<BotCasualUnread>,
    timeline: BotCasualTimeline,
    firstMessageIndex: Int,
    follow: AgentTranscriptFollow,
    isConversationVisible: Boolean,
    autoScroll: Boolean,
    reducedMotion: Boolean,
    isCurrentConversation: () -> Boolean,
    modifier: Modifier = Modifier,
) {
    val unread by unreadState
    val offBottom by remember(follow, autoScroll) {
        derivedStateOf {
            follow.list.canScrollForward && !follow.list.isScrollInProgress && !follow.selection.active &&
                (!follow.following || !autoScroll || !follow.correctionPending)
        }
    }
    val scope = rememberCoroutineScope()
    AnimatedVisibility(
        visible = isConversationVisible && timeline.messages.isNotEmpty() && (unread.count > 0 || offBottom),
        enter = if (reducedMotion) EnterTransition.None else fadeIn(),
        exit = if (reducedMotion) ExitTransition.None else fadeOut(),
        modifier = modifier,
    ) {
        BotCasualJumpButton(unread.count) {
            if (isCurrentConversation() && !follow.jumpRailActive) {
                val target = unread.firstId?.let(timeline.positions::get)
                if (target != null) {
                    follow.following = false
                    follow.list.requestScrollToItem(firstMessageIndex + target)
                } else {
                    follow.following = true
                    scope.launch { follow.scrollToEnd(reducedMotion) }
                }
            }
        }
    }
}

@Composable
internal fun rememberBotCasualUnread(
    conversationId: String,
    timeline: BotCasualTimeline,
    list: LazyListState,
    ready: Boolean,
    isConversationVisible: Boolean,
    isCurrentConversation: () -> Boolean,
): State<BotCasualUnread> {
    val tracker = remember(conversationId, list) { BotCasualUnreadMemory.trackerFor(conversationId) }
    val unread = remember(tracker) { mutableStateOf(tracker.unread()) }
    val currentTimeline by rememberUpdatedState(timeline)
    val currentReady by rememberUpdatedState(ready)
    val currentVisible by rememberUpdatedState(isConversationVisible)
    val currentConversation by rememberUpdatedState(isCurrentConversation)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(tracker, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            snapshotFlow {
                BotCasualViewport(currentTimeline, currentReady, if (currentVisible) list.visibleAgentMessageKeys() else emptySet())
            }.collect { frame ->
                if (currentConversation()) {
                    tracker.update(frame.timeline, frame.ready)
                    tracker.markVisible(frame.visibleIds)
                    unread.value = tracker.unread()
                    BotCasualUnreadMemory.remember(conversationId, tracker)
                }
            }
        }
    }
    return unread
}

private data class BotCasualViewport(
    val timeline: BotCasualTimeline,
    val ready: Boolean,
    val visibleIds: Set<String>,
)

@Composable
private fun BotCasualJumpButton(unreadCount: Int, onClick: () -> Unit) {
    val label = if (unreadCount > 0) {
        pluralStringResource(R.plurals.ux91_casual_unread, unreadCount, unreadCount)
    } else {
        stringResource(R.string.agent_hub_scroll_bottom_cd)
    }
    val jumpAction = stringResource(
        if (unreadCount > 0) R.string.bot98_island_jump_to_unread else R.string.agent_hub_scroll_bottom_cd,
    )
    Surface(
        onClick = onClick,
        shape = MuseShapes.pill,
        color = MaterialTheme.colorScheme.surface,
        shadowElevation = MuseElevation.high,
        border = BorderStroke(MuseBorderWidth.hairline, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.testTag("bot_casual_transcript_jump").semantics {
            contentDescription = label
            this.onClick(label = jumpAction, action = null)
        },
    ) {
        if (unreadCount > 0) {
            val configuration = LocalConfiguration.current
            val compact = LocalAgentCompactConversation.current || LocalAgentCompactHeader.current
            val count = remember(configuration, unreadCount) { NumberFormat.getIntegerInstance().format(unreadCount) }
            Row(
                modifier = Modifier
                    .heightIn(min = MuseIconSizes.touchTarget)
                    .clearAndSetSemantics { }
                    .padding(horizontal = MusePaddings.contentGap),
                horizontalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(MuseIcons.arrowDown, contentDescription = null, modifier = Modifier.size(MuseIconSizes.iconSmall))
                Text(
                    text = if (compact) count else label,
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        } else {
            Box(Modifier.size(MuseIconSizes.touchTarget), contentAlignment = Alignment.Center) {
                Icon(MuseIcons.arrowDown, contentDescription = null, modifier = Modifier.size(MuseIconSizes.iconSmall))
            }
        }
    }
}

@Composable
internal fun BotCasualTimeDivider(timestamp: Long) {
    val configuration = LocalConfiguration.current
    val time = remember(timestamp, configuration) { MuseDateFormats.dateTimeShort().format(Date(timestamp)) }
    Text(
        text = time,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.labelMedium,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth().padding(vertical = MusePaddings.contentGap),
    )
}

@Composable
internal fun rememberBotCasualLiveStatuses(
    viewModel: AgentBotViewModel,
    botId: String,
    sessionId: String,
    settings: SettingsRepository?,
): State<Map<String, BotCasualLiveStatus>> {
    val rows = viewModel.liveConversation.tasks.collectAsStateWithLifecycle()
    val space = remember(settings) { settings?.currentSpaceIdFlow ?: flowOf("default") }
        .collectAsStateWithLifecycle(initialValue = "")
    val features = remember(botId) { BotLiveFeatures.observe(botId) }.collectAsStateWithLifecycle()
    val generation = ProcessWriteGate.generation
    return remember(rows, space, features, botId, sessionId, generation, viewModel) {
        derivedStateOf {
            if (ProcessWriteGate.restoring || !viewModel.isCurrentStatusScope(botId, sessionId)) {
                emptyMap()
            } else {
                buildMap {
                    for (row in rows.value) {
                        val binding = row.state.binding
                        if (binding.botId == botId && binding.originSessionId == sessionId &&
                            binding.spaceId == space.value && binding.generation == generation
                        ) {
                            put(binding.taskId, BotCasualLiveStatus(binding.revision, row.statusLabel(features.value.enabled)))
                        }
                    }
                }
            }
        }
    }
}

internal data class BotCasualLiveStatus(val revision: Int, val label: Int)

@Composable
internal fun BotCasualTaskStatus(
    row: AgentBotUiState.TaskRow,
    showStatus: Boolean,
    liveStatuses: State<Map<String, BotCasualLiveStatus>>,
    onOpen: (String) -> Unit,
    anchoredToSource: Boolean = false,
) {
    if (!showStatus || row.needsConversationAction()) return
    val statuses = liveStatuses.value
    val nativeStatus = statuses[row.taskId]?.takeIf { it.revision == row.revision }
    // The source bubble is already visible, and native task controls live in the footer.
    if (nativeStatus != null && (anchoredToSource || statuses.size == 1 && LocalAgentCompactConversation.current)) return
    val status = when {
        nativeStatus != null -> stringResource(nativeStatus.label)
        row.actions.isNotEmpty() -> agentStatusLabel(row.status)
        else -> ""
    }
    val label = when {
        anchoredToSource -> status.ifBlank { stringResource(R.string.agent_screen_open_task) }
        status.isBlank() && row.goal.isBlank() -> stringResource(R.string.agent_screen_open_task)
        status.isBlank() -> row.goal
        row.goal.isBlank() -> status
        else -> stringResource(R.string.ux91_casual_task_status, status, row.goal)
    }
    MuseCapsuleButton(
        text = label,
        onClick = { onOpen(row.taskId) },
        fillWidth = false,
        variant = IosCapsuleButtonVariant.Text,
        labelMaxLines = 2,
    )
}
