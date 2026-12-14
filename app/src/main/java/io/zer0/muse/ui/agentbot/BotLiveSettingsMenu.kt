package io.zer0.muse.ui.agentbot

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.R
import io.zer0.muse.data.agentbot.BotLiveFeatures
import io.zer0.muse.ui.chat.ChatMoreRow
import io.zer0.muse.ui.common.icons.MuseIcons

@Composable
internal fun BotLiveSettingsMenuRows(
    viewModel: AgentBotViewModel,
    assistantId: String,
    boundSessionId: String,
    planVisible: Boolean,
): List<ChatMoreRow> {
    if (assistantId.isBlank() || !viewModel.isCurrentStatusScope(assistantId, boundSessionId)) return emptyList()
    val flags by remember(assistantId) { BotLiveFeatures.observe(assistantId) }.collectAsStateWithLifecycle()
    val generation = ProcessWriteGate.generation
    val canChange = {
        !ProcessWriteGate.restoring && ProcessWriteGate.generation == generation &&
            viewModel.isCurrentStatusScope(assistantId, boundSessionId)
    }
    return listOf(
        ChatMoreRow.Toggle(
            "bot_plan_visible",
            MuseIcons.activity,
            stringResource(R.string.mu316_planctl_show),
            checked = planVisible,
        ) { if (canChange()) viewModel.setBotPlanVisible(assistantId, boundSessionId, it) },
        ChatMoreRow.Toggle(
            "bot_live_enabled",
            MuseIcons.activity,
            stringResource(R.string.bot_live_panel_enabled),
            flags.enabled,
        ) { if (canChange()) BotLiveFeatures.setEnabled(assistantId, it) },
        ChatMoreRow.Toggle(
            "bot_live_auto_continue",
            MuseIcons.clock,
            stringResource(R.string.ux91_wake_auto_continue),
            checked = flags.enabled && flags.autoContinue,
            enabled = flags.enabled,
        ) { if (canChange()) BotLiveFeatures.setAutoContinue(assistantId, it) },
        ChatMoreRow.Toggle(
            "bot_live_progress",
            MuseIcons.clock,
            stringResource(R.string.bot_live_panel_progress),
            checked = flags.enabled && flags.progress,
            enabled = flags.enabled,
        ) { if (canChange() && BotLiveFeatures.enabled(assistantId)) BotLiveFeatures.setProgress(assistantId, it) },
        ChatMoreRow.Toggle(
            "bot_live_task_reactions",
            MuseIcons.heart,
            stringResource(R.string.bot98_ack_reactions_setting),
            flags.taskReactions,
        ) { if (canChange()) BotLiveFeatures.setTaskReactions(assistantId, it) },
        ChatMoreRow.Toggle(
            "bot_live_web",
            MuseIcons.globe,
            stringResource(R.string.bot_live_panel_web),
            flags.web,
            enabled = flags.enabled,
        ) { if (canChange() && BotLiveFeatures.enabled(assistantId)) BotLiveFeatures.setWeb(assistantId, it) },
    )
}
