package io.zer0.muse.ui.settings

import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import io.zer0.muse.R
import io.zer0.muse.runtime.RuntimeInstaller
import io.zer0.muse.runtime.RuntimeState
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.state.MuseIndeterminateProgressBar
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.destructiveItem
import io.zer0.muse.ui.runtime.RuntimeInstallProgress
import io.zer0.muse.ui.theme.MuseButtonSize
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSpacing

internal enum class RuntimeSettingsAction(val label: Int) {
    INSTALL(R.string.runtime_card_install),
    UPDATE(R.string.runtime_check_update),
    VERSIONS(R.string.runtime_manage_versions),
    RESUME(R.string.runtime_action_resume),
    CANCEL(R.string.runtime_action_cancel),
    REPAIR(R.string.runtime_action_repair),
    TERMINAL(R.string.runtime_open_terminal),
    ROLLBACK(R.string.runtime_action_rollback),
    UNINSTALL(R.string.runtime_action_uninstall),
    CLEANUP(R.string.runtime_action_cleanup),
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RuntimeManagementCard(
    state: RuntimeState,
    progress: RuntimeInstaller.Progress?,
    serviceActive: Boolean,
    maintenanceLabel: Int?,
    errorLabel: Int?,
    canResume: Boolean,
    hasRollback: Boolean,
    hasFiles: Boolean,
    onAction: (RuntimeSettingsAction) -> Unit,
) {
    val context = LocalContext.current
    val busy = serviceActive || progress != null || maintenanceLabel != null
    val actions = if (busy) {
        if (serviceActive && progress != RuntimeInstaller.Progress.Done && maintenanceLabel == null && errorLabel == null) {
            listOf(RuntimeSettingsAction.CANCEL)
        } else {
            emptyList()
        }
    } else {
        buildList {
            if (canResume) add(RuntimeSettingsAction.RESUME)
            if (state is RuntimeState.Ready) add(RuntimeSettingsAction.TERMINAL)
            add(if (state is RuntimeState.Ready) RuntimeSettingsAction.UPDATE else RuntimeSettingsAction.INSTALL)
            if (state is RuntimeState.Ready) add(RuntimeSettingsAction.VERSIONS)
            if (state != RuntimeState.NotInstalled) add(RuntimeSettingsAction.REPAIR)
            if (hasRollback && state != RuntimeState.NotInstalled) add(RuntimeSettingsAction.ROLLBACK)
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
        CardGroup(title = { Text(stringResource(R.string.offline_resources_runtime)) }) {
            if (!busy) {
                val title = when (state) {
                    is RuntimeState.Ready -> R.string.runtime_notif_done
                    is RuntimeState.Broken -> R.string.onboarding_runtime_needs_repair
                    RuntimeState.NotInstalled -> R.string.runtime_card_title
                }
                val description = if (state is RuntimeState.Ready) {
                    stringResource(R.string.runtime_installed_size, state.revision, Formatter.formatFileSize(context, state.installedBytes))
                } else {
                    stringResource(R.string.runtime_card_desc)
                }
                item(
                    key = "runtime_status",
                    leadingContent = {
                        Icon(MuseIcons.terminal, contentDescription = null, modifier = Modifier.size(MuseIconSizes.iconMedium))
                    },
                    headlineContent = { Text(stringResource(title)) },
                    supportingContent = { Text(description) },
                )
            }
            content(key = "runtime_actions") {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(MusePaddings.cardInner),
                    verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                ) {
                    if (maintenanceLabel != null) {
                        Text(stringResource(maintenanceLabel), style = MaterialTheme.typography.bodyLarge)
                        MuseIndeterminateProgressBar()
                    } else if (busy && (errorLabel == null || progress != null)) {
                        RuntimeInstallProgress(progress)
                    }
                    if (errorLabel != null && maintenanceLabel == null && progress == null) {
                        Text(
                            stringResource(errorLabel),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        )
                    }
                    if (actions.isNotEmpty()) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                            verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                        ) {
                            actions.forEachIndexed { index, action ->
                                MuseCapsuleButton(
                                    text = stringResource(action.label),
                                    onClick = { onAction(action) },
                                    variant = if (index == 0 && !busy) IosCapsuleButtonVariant.Primary else IosCapsuleButtonVariant.Secondary,
                                    size = MuseButtonSize.Compact,
                                    fillWidth = false,
                                )
                            }
                        }
                    }
                }
            }
        }
        if (!busy && (state != RuntimeState.NotInstalled || hasFiles)) {
            val removal = if (state == RuntimeState.NotInstalled) RuntimeSettingsAction.CLEANUP else RuntimeSettingsAction.UNINSTALL
            CardGroup {
                destructiveItem(title = stringResource(removal.label), onClick = { onAction(removal) })
            }
        }
    }
}
