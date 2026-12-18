package io.zer0.muse.ui.agentbot

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import io.zer0.muse.R
import io.zer0.muse.data.agentbot.BotLiveEnvironment
import io.zer0.muse.data.agentbot.BotLiveWorkClick
import io.zer0.muse.data.agentbot.BotLiveWorkFence
import io.zer0.muse.data.agentbot.BotLiveWorkGate
import io.zer0.muse.data.agentbot.BotRoutineEntity
import io.zer0.muse.data.agentbot.RoutineDryRun
import io.zer0.muse.data.agentbot.botLiveWorkAttempt
import io.zer0.muse.data.agentbot.hasSameWorkflowPlan
import io.zer0.muse.data.agentbot.isBotLiveWorkPreview
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.coroutines.launch

@Composable
internal fun BotLiveWorkRoutinePanel(fence: BotLiveWorkFence, gate: BotLiveWorkGate, enabled: Boolean, routines: List<BotRoutineEntity>) {
    var preview by remember { mutableStateOf<Pair<String, RoutineDryRun>?>(null) }
    var notice by remember { mutableStateOf<Int?>(null) }
    var loading by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    if (loading) MuseSpinner()
    notice?.let { BotLiveWorkNote(it) }
    routines.forEachIndexed { index, routine ->
        BotLiveWorkButton(routine.title, "bot_live_work_routine_$index", enabled && !loading) {
            if (loading) return@BotLiveWorkButton
            loading = true
            val click = BotLiveWorkClick(fence, routine)
            scope.launch {
                try {
                    notice = botLiveWorkAttempt({ R.string.bot_live_work_routine_changed }) {
                        var feedback: Int? = R.string.bot_live_work_locked
                        gate.useClick(click) { expected ->
                            val latest = BotLiveEnvironment.repository.getRoutine(expected.routineId)
                            if (latest == null || !latest.isBotLiveWorkPreview(fence.binding) ||
                                !expected.hasSameWorkflowPlan(latest)
                            ) {
                                feedback = R.string.bot_live_work_routine_changed
                                return@useClick
                            }
                            val plan = RoutineDryRun.inspect(latest, "", "", System.currentTimeMillis())
                            if (!gate.current()) return@useClick
                            if (!plan.validPlan) {
                                feedback = R.string.bot_live_work_routine_changed
                                return@useClick
                            }
                            preview = latest.title to plan
                            feedback = null
                        }
                        feedback
                    }
                } finally {
                    loading = false
                }
            }
        }
    }
    preview?.let { (title, plan) ->
        MuseDialog(
            onDismissRequest = { preview = null },
            title = title,
            confirmText = stringResource(R.string.common_confirm),
            onConfirm = { preview = null },
            dismissText = null,
            content = {
                Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                    BotLiveWorkNote(R.string.bot_live_work_routine_preview)
                    plan.steps.forEachIndexed { index, step ->
                        Text(stringResource(R.string.workflow_recovery_step, index + 1, step))
                    }
                }
            },
        )
    }
}
