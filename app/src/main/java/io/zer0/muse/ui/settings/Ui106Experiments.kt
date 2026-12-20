package io.zer0.muse.ui.settings

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.muse.R
import io.zer0.muse.data.ExperimentsConfig
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.switchItem
import io.zer0.muse.ui.theme.MusePaddings
import org.koin.compose.koinInject

@Composable
internal fun Ui106ExperimentsContent(onBack: () -> Unit) {
    val settings: SettingsRepository = koinInject()
    val config by settings.experimentsFlow.collectAsStateWithLifecycle(initialValue = null)
    val persist = rememberSettingWrite()
    var confirmingCompression by rememberSaveable { mutableStateOf(false) }
    var pending by remember { mutableStateOf(emptySet<String>()) }

    fun update(key: String, transform: (ExperimentsConfig) -> ExperimentsConfig) {
        if (key in pending) return
        pending = pending + key
        persist {
            try {
                settings.updateExperiments(transform)
            } finally {
                pending = pending - key
            }
        }
    }

    val current = config
    SettingsSubPageScaffold(title = stringResource(R.string.settings_experiments_features), onBack = onBack) {
        if (current == null) {
            item("experiments_loading") {
                Box(
                    modifier = Modifier.fillMaxWidth().padding(MusePaddings.emptyStateGap),
                    contentAlignment = Alignment.Center,
                ) {
                    MuseSpinner()
                }
            }
        } else {
            item("experiments_features") {
                CardGroup(title = { Text(stringResource(R.string.ui106_settings_experiment_behavior)) }) {
                    switchItem(
                        key = "experiments_long_memory",
                        title = stringResource(R.string.settings_experiments_long_memory_compression),
                        checked = current.longMemoryCompression,
                        enabled = "experiments_long_memory" !in pending,
                        icon = MuseIcons.server,
                        modifier = Modifier.settingsSearchTarget(SettingsSearchFocus.MemoryCompression, requestKeyboardFocus = true),
                        titleMaxLines = SETTINGS_DIRECTORY_TITLE_LINES,
                        onCheckedChange = { enabled ->
                            if (enabled) {
                                confirmingCompression = true
                            } else {
                                update("experiments_long_memory") { it.copy(longMemoryCompression = false) }
                            }
                        },
                    )
                    switchItem(
                        key = "experiments_parallel_tools",
                        modifier = Modifier.settingsSearchTarget(SettingsSearchFocus.Parallel),
                        title = stringResource(R.string.settings_experiments_parallel_tools_choice),
                        checked = current.parallelReadOnlyTools,
                        enabled = "experiments_parallel_tools" !in pending,
                        icon = MuseIcons.sliders,
                        titleMaxLines = Int.MAX_VALUE,
                        onCheckedChange = { enabled ->
                            update("experiments_parallel_tools") { it.copy(parallelReadOnlyTools = enabled) }
                        },
                    )
                    switchItem(
                        key = "experiments_self_reflection",
                        modifier = Modifier.settingsSearchTarget(SettingsSearchFocus.Reflection),
                        title = stringResource(R.string.settings_experiments_self_reflection_choice),
                        checked = current.selfReflection,
                        enabled = "experiments_self_reflection" !in pending,
                        icon = MuseIcons.atom,
                        titleMaxLines = Int.MAX_VALUE,
                        onCheckedChange = { enabled ->
                            update("experiments_self_reflection") { it.copy(selfReflection = enabled) }
                        },
                    )
                    switchItem(
                        key = "experiments_force_mood",
                        modifier = Modifier.settingsSearchTarget(SettingsSearchFocus.MoodRequest),
                        title = stringResource(R.string.settings_experiments_force_mood_choice),
                        checked = current.forceMoodBlock,
                        enabled = "experiments_force_mood" !in pending,
                        icon = MuseIcons.sparkle,
                        titleMaxLines = Int.MAX_VALUE,
                        onCheckedChange = { enabled ->
                            update("experiments_force_mood") { it.copy(forceMoodBlock = enabled) }
                        },
                    )
                }
            }
            item("experiments_diagnostics") {
                CardGroup(title = { Text(stringResource(R.string.settings_directory_troubleshoot)) }) {
                    switchItem(
                        key = "experiments_debug_mode",
                        modifier = Modifier.settingsSearchTarget(SettingsSearchFocus.Logging),
                        title = stringResource(R.string.settings_experiments_debug_mode_choice),
                        checked = current.debugMode,
                        enabled = "experiments_debug_mode" !in pending,
                        icon = MuseIcons.bug,
                        titleMaxLines = Int.MAX_VALUE,
                        onCheckedChange = { enabled ->
                            update("experiments_debug_mode") { it.copy(debugMode = enabled) }
                        },
                    )
                }
            }
        }
    }
    if (confirmingCompression && current?.longMemoryCompression == false) {
        MuseDialog(
            onDismissRequest = { confirmingCompression = false },
            title = stringResource(R.string.settings_experiments_long_memory_compression),
            content = {
                Text(
                    text = stringResource(R.string.ui106_settings_memory_effect),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            },
            confirmText = stringResource(R.string.common_enable),
            onConfirm = {
                confirmingCompression = false
                update("experiments_long_memory") { it.copy(longMemoryCompression = true) }
            },
        )
    }
}

internal fun ui106EnabledExperimentCount(config: ExperimentsConfig): Int = listOf(
    config.longMemoryCompression,
    config.parallelReadOnlyTools,
    config.selfReflection,
    config.forceMoodBlock,
    config.debugMode,
).count { it }
