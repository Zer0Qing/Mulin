package io.zer0.muse.ui.agentbot

import android.view.Display
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.muse.R
import io.zer0.muse.automation.vdisplay.UiAgentDisplayControl
import io.zer0.muse.data.agentbot.LiveMissionProgressBus.ActiveVirtualDisplay
import io.zer0.muse.ui.common.form.MuseBottomSheet
import io.zer0.muse.ui.common.form.MuseCapsuleButton

internal data class AgentTaskDisplaySelection(val display: ActiveVirtualDisplay, val recipient: String)

internal fun liveDisplaysInTaskScope(displays: Collection<ActiveVirtualDisplay>, taskIds: Set<String>): List<ActiveVirtualDisplay> =
    displays.filter {
        it.displayId > Display.DEFAULT_DISPLAY && (it.taskId.isBlank() || it.taskId in taskIds)
    }
        .sortedByDescending { it.updatedAt }

internal fun ActiveVirtualDisplay.matchesLiveDisplay(current: ActiveVirtualDisplay?): Boolean =
    current != null && displayId > Display.DEFAULT_DISPLAY && displayId == current.displayId &&
        taskId == current.taskId && control === current.control &&
        control.stateAllowsDisplay(displayId)

private fun UiAgentDisplayControl?.stateAllowsDisplay(displayId: Int): Boolean =
    this?.state?.value?.let { it.displayId == displayId && it.owner != UiAgentDisplayControl.Owner.CLOSED } ?: true

@Composable
internal fun AgentTaskDisplayPreview(
    display: ActiveVirtualDisplay?,
    showExecutionDetails: Boolean,
    screenIsCurrent: () -> Boolean,
    onClose: () -> Unit,
    onVoiceSteer: (() -> Unit)?,
) {
    val controlState = display?.control?.state?.collectAsStateWithLifecycle()?.value
    val current = display?.takeIf {
        controlState == null || (controlState.displayId == it.displayId && controlState.owner != UiAgentDisplayControl.Owner.CLOSED)
    }
    MuseBottomSheet(onDismissRequest = onClose, maxHeightFraction = 0.92f, securePolicy = SecureFlagPolicy.SecureOn) {
        if (current == null) {
            Text(stringResource(R.string.agent_task_live_display_ended), style = MaterialTheme.typography.bodyMedium)
        } else {
            key(current.displayId, current.control) {
                LiveVirtualDisplayCard(
                    displayId = current.displayId,
                    packageName = current.packageName,
                    previewOpen = true,
                    finishedHandoff = false,
                    showExecutionDetails = showExecutionDetails,
                    control = current.control,
                    onVoiceSteer = onVoiceSteer,
                    onTogglePreview = null,
                    onClose = onClose,
                    screenIsCurrent = screenIsCurrent,
                )
            }
        }
        MuseCapsuleButton(stringResource(R.string.common_close), onClick = onClose)
    }
}
