package io.zer0.muse.ui.settings

import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import io.zer0.muse.R
import io.zer0.muse.runtime.RuntimeInstallOrigin
import io.zer0.muse.runtime.RuntimeLocalCheck
import io.zer0.muse.runtime.RuntimeInstaller
import io.zer0.muse.runtime.RuntimeState
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.state.MuseIndeterminateProgressBar
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.destructiveItem
import io.zer0.muse.ui.runtime.RuntimeInstallProgress
import io.zer0.muse.ui.runtime.installedRuntimeCapabilityLabel
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.MuseDateFormats
import java.util.Locale

internal enum class RuntimeSettingsAction(val label: Int) {
    INSTALL(R.string.runtime_card_install),
    UPDATE(R.string.runtime_check_update),
    RECHECK(R.string.ui107_system_runtime_check),
    VERSIONS(R.string.runtime_manage_versions),
    OFFLINE(R.string.runtime_action_local_install),
    RESUME(R.string.runtime_action_resume),
    CANCEL(R.string.runtime_action_cancel),
    REPAIR(R.string.runtime_action_repair),
    TERMINAL(R.string.runtime_open_terminal),
    ROLLBACK(R.string.runtime_action_rollback),
    UNINSTALL(R.string.runtime_action_uninstall),
    CLEANUP(R.string.runtime_action_cleanup),
}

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
    retainedBytes: Long = 0L,
    origin: RuntimeInstallOrigin? = null,
    lastCheck: RuntimeLocalCheck? = null,
    checkFailed: Boolean = false,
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
            if (state is RuntimeState.Broken) add(RuntimeSettingsAction.REPAIR)
            if (state is RuntimeState.Ready) add(RuntimeSettingsAction.TERMINAL)
            add(RuntimeSettingsAction.OFFLINE)
            if (state is RuntimeState.Ready) {
                add(RuntimeSettingsAction.RECHECK)
                add(RuntimeSettingsAction.UPDATE)
                add(RuntimeSettingsAction.VERSIONS)
                add(RuntimeSettingsAction.REPAIR)
            } else {
                add(RuntimeSettingsAction.INSTALL)
            }
            if (hasRollback && state != RuntimeState.NotInstalled) add(RuntimeSettingsAction.ROLLBACK)
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.lg)) {
        CardGroup {
            content(key = "runtime_status") {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(MusePaddings.cardInner),
                    verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                ) {
                    val title = when (state) {
                        is RuntimeState.Ready -> if (lastCheck?.result?.healthy == false) {
                            R.string.onboarding_runtime_needs_repair
                        } else {
                            R.string.runtime_notif_done
                        }
                        is RuntimeState.Broken -> R.string.onboarding_runtime_needs_repair
                        RuntimeState.NotInstalled -> R.string.runtime_card_title
                    }
                    if (maintenanceLabel != null) {
                        Text(stringResource(maintenanceLabel), style = MaterialTheme.typography.titleMedium)
                        MuseIndeterminateProgressBar()
                    } else if (busy && (errorLabel == null || progress != null)) {
                        RuntimeInstallProgress(progress)
                    } else {
                        Text(
                            text = stringResource(title),
                            style = MaterialTheme.typography.titleLarge,
                            modifier = Modifier.semantics { heading() },
                        )
                        if (state is RuntimeState.Ready) {
                            Text(
                                text = stringResource(
                                    R.string.runtime_installed_size,
                                    state.revision,
                                    Formatter.formatFileSize(context, state.installedBytes),
                                ),
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            if (lastCheck == null) {
                                Text(
                                    text = stringResource(installedRuntimeCapabilityLabel(state)),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            val source = when (origin) {
                                RuntimeInstallOrigin.LOCAL_ARCHIVE -> R.string.ui107_system_runtime_source_file
                                RuntimeInstallOrigin.OFFICIAL -> R.string.ui107_system_runtime_source_official
                                RuntimeInstallOrigin.CUSTOM -> R.string.ui107_system_runtime_source_custom
                                null -> null
                            }
                            if (source != null) {
                                Text(stringResource(source), style = MaterialTheme.typography.bodySmall)
                            }
                        }
                        if (lastCheck != null) {
                            val localTime = MuseDateFormats.format(
                                MuseDateFormats.DATE_TIME_FULL_SEC, lastCheck.checkedAt, Locale.getDefault(),
                            )
                            val message = if (lastCheck.result.healthy) {
                                if (lastCheck.hasPython) R.string.ui107_system_runtime_checked_python
                                else R.string.ui107_system_runtime_checked
                            } else {
                                R.string.ui107_system_runtime_unhealthy
                            }
                            Text(
                                stringResource(message, localTime),
                                color = if (lastCheck.result.healthy) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                            )
                        } else if (checkFailed) {
                            Text(
                                stringResource(R.string.ui107_system_runtime_check_failed),
                                color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                            )
                        }
                        if (retainedBytes > 0L) {
                            Text(
                                text = stringResource(
                                    R.string.runtime_retained_size,
                                    Formatter.formatFileSize(context, retainedBytes),
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    if (errorLabel != null && maintenanceLabel == null && progress == null) {
                        Text(
                            stringResource(errorLabel),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        )
                    }
                }
            }
            actions.forEach { action ->
                item(
                    key = action.name,
                    onClick = { onAction(action) },
                    headlineContent = { Text(stringResource(action.label)) },
                    trailingContent = {
                        if (action != RuntimeSettingsAction.CANCEL) {
                            Icon(
                                imageVector = MuseIcons.chevronRight,
                                contentDescription = null,
                                modifier = Modifier.size(MuseIconSizes.iconSmall),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    },
                )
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
