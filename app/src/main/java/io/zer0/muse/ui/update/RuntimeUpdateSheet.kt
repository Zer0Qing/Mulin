package io.zer0.muse.ui.update

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.zer0.muse.R
import io.zer0.muse.runtime.RuntimeInstaller
import io.zer0.muse.runtime.RuntimeUpdate
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.runtime.RuntimeInstallProgress
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.accentColors
import io.zer0.muse.ui.theme.titleSmallStrong

@Composable
internal fun RuntimeUpdateSheet(
    update: RuntimeUpdate,
    phase: RuntimeUpdatePhase,
    progress: RuntimeInstaller.Progress?,
    appCheckFailed: Boolean,
    onShown: () -> Unit,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
    onClose: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val failed = phase == RuntimeUpdatePhase.Failed
    val installing = phase == RuntimeUpdatePhase.Starting || phase == RuntimeUpdatePhase.Installing
    val close = stringResource(R.string.runtime_update_close)
    val title = when (phase) {
        RuntimeUpdatePhase.Offer -> R.string.runtime_update_offer
        RuntimeUpdatePhase.Starting, RuntimeUpdatePhase.Installing -> R.string.runtime_update_busy
        RuntimeUpdatePhase.Failed -> R.string.runtime_install_failed
        RuntimeUpdatePhase.Done -> R.string.runtime_update_done
    }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        UpdateSheetSurface {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()).padding(MuseSpacing.lg),
                verticalArrangement = Arrangement.spacedBy(MuseSpacing.md),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                ) {
                    UpdateLeadingBadge(
                        icon = when (phase) {
                            RuntimeUpdatePhase.Done -> MuseIcons.check
                            RuntimeUpdatePhase.Failed -> MuseIcons.alertCircle
                            RuntimeUpdatePhase.Offer -> MuseIcons.terminal
                            RuntimeUpdatePhase.Starting, RuntimeUpdatePhase.Installing -> MuseIcons.download
                        },
                        containerColor = if (failed) colors.errorContainer else colors.surfaceContainerHigh,
                        tint = if (failed) colors.error else colors.onSurface,
                    )
                    Text(
                        text = stringResource(title),
                        style = MaterialTheme.typography.titleMedium,
                        color = colors.onSurface,
                        modifier = Modifier.weight(1f).semantics {
                            heading()
                            liveRegion = LiveRegionMode.Polite
                        }.onGloballyPositioned { if (it.isAttached && it.size.height > 0) onShown() },
                    )
                    IconButton(onClick = onClose) {
                        Icon(MuseIcons.x, contentDescription = close, tint = colors.onSurfaceVariant)
                    }
                }
                RuntimeVersionDetails(update)
                if (installing) RuntimeInstallProgress(progress)
                if (failed) {
                    Text(
                        text = stringResource(R.string.runtime_update_recovery),
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.onSurfaceVariant,
                    )
                }
                if (appCheckFailed && (phase == RuntimeUpdatePhase.Offer || installing)) {
                    Text(
                        text = stringResource(R.string.runtime_update_app_error),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                    )
                }
                Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
                    if (phase == RuntimeUpdatePhase.Offer || failed) {
                        MuseCapsuleButton(
                            text = stringResource(R.string.runtime_update_download),
                            onClick = onConfirm,
                            leadingIcon = MuseIcons.download,
                            labelMaxLines = Int.MAX_VALUE,
                        )
                    }
                    MuseCapsuleButton(
                        text = when {
                            installing -> stringResource(R.string.runtime_update_background)
                            phase == RuntimeUpdatePhase.Offer -> stringResource(R.string.runtime_update_defer)
                            else -> close
                        },
                        onClick = onClose,
                        variant = IosCapsuleButtonVariant.Secondary,
                        labelMaxLines = Int.MAX_VALUE,
                    )
                    if (phase == RuntimeUpdatePhase.Installing && progress is RuntimeInstaller.Progress.Downloading) {
                        MuseCapsuleButton(
                            text = stringResource(R.string.runtime_update_cancel),
                            onClick = onCancel,
                            variant = IosCapsuleButtonVariant.Text,
                            labelMaxLines = Int.MAX_VALUE,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun RuntimeVersionDetails(update: RuntimeUpdate) {
    val colors = MaterialTheme.colorScheme
    val from = update.installed.revision
    val manifest = update.manifest
    val to = manifest.revision
    val versions = stringResource(R.string.runtime_update_versions, from, to)
    Surface(
        shape = MuseShapes.medium,
        color = colors.background,
        border = BorderStroke(MuseBorderWidth.hairline, colors.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(MuseSpacing.md),
            verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
        ) {
            Text(
                text = "$from → $to",
                style = MaterialTheme.typography.titleSmallStrong,
                color = MaterialTheme.accentColors.accent,
                modifier = Modifier.clearAndSetSemantics { contentDescription = versions },
            )
            Text(
                text = stringResource(
                    if (manifest.upstream["python"].isNullOrBlank()) R.string.runtime_package_node else R.string.runtime_package_python,
                ),
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurface,
            )
            Text(
                text = stringResource(R.string.runtime_update_size, formatSize(LocalContext.current, manifest.archive.sizeBytes)),
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
            )
        }
    }
}
