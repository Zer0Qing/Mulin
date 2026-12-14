package io.zer0.muse.ui.settings

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import io.zer0.muse.R
import io.zer0.muse.ui.theme.MusePaddings

@Composable
internal fun Ui106VisionProbeStatus(state: Ui106VisionProbeState) {
    val feedback = rememberSettingsFeedback(state)
    val text = when (state) {
        Ui106VisionProbeState.Idle -> return
        is Ui106VisionProbeState.Running -> stringResource(R.string.settings_vision_probe_running)
        Ui106VisionProbeState.Success -> stringResource(R.string.agent_route_probe_passed)
        is Ui106VisionProbeState.Failed -> stringResource(R.string.settings_vision_probe_failed, state.message)
    }
    Ui106SearchModelNote(
        text = text,
        modifier = Modifier.settingsFeedback(feedback, MaterialTheme.colorScheme.primary).padding(MusePaddings.cardInner),
        isError = state is Ui106VisionProbeState.Failed,
        announce = true,
    )
}

internal sealed interface Ui106VisionProbeState {
    data object Idle : Ui106VisionProbeState
    data class Running(val deviceControl: Boolean) : Ui106VisionProbeState
    data object Success : Ui106VisionProbeState
    data class Failed(val message: String) : Ui106VisionProbeState
}
