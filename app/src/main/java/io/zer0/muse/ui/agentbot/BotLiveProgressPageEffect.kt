package io.zer0.muse.ui.agentbot

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.agentbot.AgentBotProjection
import io.zer0.muse.data.agentbot.AgentBotUiState
import io.zer0.muse.data.agentbot.BotGoalPlan
import io.zer0.muse.data.agentbot.BotLiveProgressDelivery
import io.zer0.muse.data.agentbot.BotLiveProgressPage
import kotlinx.coroutines.flow.emptyFlow

internal val LocalAgentTranscriptVisible = compositionLocalOf { true }

@Composable
internal fun BotLiveConversationFooter(
    viewModel: AgentBotViewModel,
    botId: String,
    sessionId: String,
    settings: SettingsRepository?,
    workbench: AgentWorkbenchTab?,
    transcript: LazyListState,
    lastMessageId: String?,
    assistantName: String?,
    projection: AgentBotProjection? = null,
    navigation: BotPlanBarNavigation? = null,
    onOpenTask: (String) -> Unit = viewModel::openTaskDetails,
    onViewPlan: ((BotGoalPlan) -> Unit)? = null,
    planVisible: Boolean = true,
    messages: List<AgentBotUiState.PublishedMessage> = emptyList(),
) {
    BotLiveConversationPanel(
        viewModel, botId, sessionId, assistantName, projection, navigation, onOpenTask, onViewPlan, planVisible, messages,
    )
    val delivery = viewModel.liveProgress ?: return
    val spaces = remember(settings) { settings?.currentSpaceIdFlow ?: emptyFlow() }
    val space by spaces.collectAsStateWithLifecycle(initialValue = "")
    if (workbench == null && sessionId.isNotBlank() && space.isNotBlank() &&
        viewModel.isCurrentStatusScope(botId, sessionId)
    ) {
        val page = BotLiveProgressPage(botId, sessionId, space, ProcessWriteGate.generation)
        BotLiveProgressPageEffect(delivery, page, transcript, lastMessageId)
    }
}

@Composable
internal fun BotLiveProgressPageEffect(
    delivery: BotLiveProgressDelivery,
    page: BotLiveProgressPage?,
    list: LazyListState,
    lastMessageId: String?,
) {
    if (page == null || !LocalAgentTranscriptVisible.current) return
    LifecycleResumeEffect(delivery, page) {
        val lease = delivery.enterPage(page)
        onPauseOrDispose { lease.close() }
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(delivery, page, list, lastMessageId, lifecycle) {
        if (lastMessageId == null) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            snapshotFlow {
                val layout = list.layoutInfo
                layout.visibleItemsInfo.any { it.key == lastMessageId && layout.isAgentItemReadable(it) }
            }
                .collect { visible ->
                    if (visible) delivery.markReadThrough(page, lastMessageId)
                }
        }
    }
}
