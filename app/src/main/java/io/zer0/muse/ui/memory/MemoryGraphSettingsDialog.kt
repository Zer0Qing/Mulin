@file:Suppress("FunctionNaming")

package io.zer0.muse.ui.memory

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import io.zer0.muse.R
import io.zer0.muse.data.EdgeBuildFrequency
import io.zer0.muse.data.MemoryGraphConfig
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.settings.SettingsSegmentedRow
import io.zer0.muse.ui.common.settings.SettingsSwitchRow
import io.zer0.muse.ui.common.surface.MuseDivider
import io.zer0.muse.ui.common.surface.MuseListItem

@Composable
fun MemoryGraphSettingsDialog(
    config: MemoryGraphConfig,
    onDismiss: () -> Unit,
    onSave: (MemoryGraphConfig) -> Unit,
    onRebuildNow: (MemoryGraphConfig) -> Unit,
) {
    var aiEnhance by rememberSaveable(config.aiEnhanceEnabled) { mutableStateOf(config.aiEnhanceEnabled) }
    var frequency by rememberSaveable(config.edgeBuildFrequency) { mutableStateOf(config.edgeBuildFrequency) }
    val frequencies = listOf(EdgeBuildFrequency.SESSION_END, EdgeBuildFrequency.ON_OPEN, EdgeBuildFrequency.MANUAL)
    val draft = config.copy(aiEnhanceEnabled = aiEnhance, edgeBuildFrequency = frequency)

    MuseDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.memory_graph_settings_title),
        confirmText = stringResource(R.string.common_save),
        onConfirm = { onSave(draft) },
        onDismiss = onDismiss,
        content = {
            Column {
                SettingsSwitchRow(
                    title = stringResource(R.string.memory_graph_ai_enhance_title),
                    checked = aiEnhance,
                    onCheckedChange = { aiEnhance = it },
                )
                SettingsSegmentedRow(
                    title = stringResource(R.string.memory_graph_frequency_title),
                    options = listOf(
                        stringResource(R.string.memory_graph_frequency_session_end),
                        stringResource(R.string.memory_graph_frequency_on_open),
                        stringResource(R.string.memory_graph_frequency_manual),
                    ),
                    selectedIndex = frequencies.indexOf(frequency),
                    onSelectedChange = { frequency = frequencies[it] },
                )
                MuseDivider()
                MuseListItem(
                    onClick = { onRebuildNow(draft) },
                    headlineContent = { Text(stringResource(R.string.memory_graph_rebuild_now)) },
                    supportingContent = { Text(stringResource(R.string.memory_graph_rebuild_hint)) },
                )
            }
        },
    )
}
