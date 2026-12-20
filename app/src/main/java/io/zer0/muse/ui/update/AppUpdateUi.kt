package io.zer0.muse.ui.update

import android.content.Context
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.common.Logger
import io.zer0.muse.R
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.markdown.MarkdownText
import io.zer0.muse.ui.theme.LaurelGreen
import io.zer0.muse.ui.theme.LaurelGreenBright
import io.zer0.muse.ui.theme.LaurelGreenDarkContainer
import io.zer0.muse.ui.theme.LaurelGreenLightContainer
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseElevation
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.huge
import io.zer0.muse.ui.theme.pill
import io.zer0.muse.ui.theme.titleSmallStrong
import io.zer0.muse.update.AppUpdateDownloadState
import io.zer0.muse.update.AppUpdateInstaller
import io.zer0.muse.update.AppUpdateManager
import io.zer0.muse.update.AppUpdateSelector
import io.zer0.muse.update.InstallLaunchResult
import io.zer0.muse.update.UpdateChecker
import io.zer0.muse.update.UpdateDownloadChannel
import io.zer0.muse.update.UpdateFailureReason
import io.zer0.muse.update.UpdateNotifier
import io.zer0.muse.util.ShareIntentHelper
import org.koin.compose.koinInject

internal class InstallPermissionGuideState(
    private val context: Context,
    private val appUpdateManager: AppUpdateManager,
    private val onShowDialog: () -> Unit,
) {
    fun launchInstall() {
        when (appUpdateManager.installReadyApk(context)) {
            InstallLaunchResult.LAUNCHED -> Unit
            InstallLaunchResult.NEEDS_PERMISSION -> onShowDialog()
            InstallLaunchResult.MISSING_FILE -> Unit
            InstallLaunchResult.LAUNCH_FAILED -> {
                MuseToast.show(context.getString(R.string.app_update_install_launch_failed))
            }
        }
    }
}

@Composable
internal fun rememberInstallPermissionGuide(
    appUpdateManager: AppUpdateManager = koinInject(),
): InstallPermissionGuideState {
    val context = LocalContext.current
    var showPermissionDialog by remember { mutableStateOf(false) }

    val settingsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult(),
    ) {
        if (AppUpdateInstaller.canInstallPackages(context)) {
            when (appUpdateManager.installReadyApk(context)) {
                InstallLaunchResult.LAUNCH_FAILED -> {
                    MuseToast.show(context.getString(R.string.app_update_install_launch_failed))
                }
                else -> Unit
            }
        }
    }

    if (showPermissionDialog) {
        TrackAppUpdateDialog()
        MuseDialog(
            onDismissRequest = { showPermissionDialog = false },
            title = stringResource(R.string.app_update_perm_title),
            content = {
                Text(
                    text = stringResource(R.string.app_update_perm_desc),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            },
            confirmText = stringResource(R.string.app_update_perm_settings),
            onConfirm = {
                showPermissionDialog = false
                runCatching {
                    settingsLauncher.launch(AppUpdateInstaller.buildInstallPermissionSettingsIntent(context))
                }.onFailure { error ->
                    Logger.w("AppUpdateUi", "Failed to open install permission settings: ${error.message}")
                    MuseToast.show(context.getString(R.string.app_update_install_launch_failed))
                }
            },
            dismissText = stringResource(R.string.common_cancel),
            onDismiss = { showPermissionDialog = false },
        )
    }

    return remember(context, appUpdateManager) {
        InstallPermissionGuideState(context, appUpdateManager) {
            showPermissionDialog = true
        }
    }
}

@Composable
internal fun HomeAppUpdateCard(
    release: UpdateChecker.ReleaseInfo?,
    downloadState: AppUpdateDownloadState,
    onOpenDialog: (UpdateChecker.ReleaseInfo) -> Unit,
    onIgnoreRelease: (String) -> Unit,
    onCancelDownload: () -> Unit,
    onRetryDownload: (UpdateChecker.ReleaseInfo) -> Unit,
    onInstallReady: () -> Unit,
    onDismissFailed: () -> Unit,
    onOpenOfficialPage: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (downloadState is AppUpdateDownloadState.Idle && release == null) return

    val context = LocalContext.current
    val dark = isSystemInDarkTheme()
    val colors = MaterialTheme.colorScheme
    val accent = if (dark) LaurelGreenBright else LaurelGreen
    val accentBg = if (dark) LaurelGreenDarkContainer else LaurelGreenLightContainer
    val cardBorderColor = when (downloadState) {
        is AppUpdateDownloadState.ReadyToInstall -> accent.copy(alpha = 0.36f)
        is AppUpdateDownloadState.Failed -> colors.error.copy(alpha = 0.36f)
        else -> colors.outlineVariant
    }
    val cardBgColor = when (downloadState) {
        is AppUpdateDownloadState.ReadyToInstall -> accentBg.copy(alpha = 0.35f)
        else -> colors.surface
    }
    val targetRelease = when (downloadState) {
        is AppUpdateDownloadState.Downloading -> downloadState.release
        is AppUpdateDownloadState.Verifying -> downloadState.release
        is AppUpdateDownloadState.ReadyToInstall -> downloadState.release
        is AppUpdateDownloadState.Failed -> downloadState.release
        AppUpdateDownloadState.Idle -> release ?: return
    }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = MusePaddings.screen, vertical = MuseSpacing.xs)
            .clip(MuseShapes.extraLarge)
            .clickable(role = Role.Button) {
                when (downloadState) {
                    is AppUpdateDownloadState.ReadyToInstall -> onInstallReady()
                    is AppUpdateDownloadState.Failed -> onRetryDownload(targetRelease)
                    else -> onOpenDialog(targetRelease)
                }
            },
        shape = MuseShapes.extraLarge,
        color = cardBgColor,
        border = BorderStroke(MuseBorderWidth.hairline, cardBorderColor),
        tonalElevation = MuseElevation.none,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(MusePaddings.cardInner),
            verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
        ) {
            when (downloadState) {
                AppUpdateDownloadState.Idle -> {
                    val matched = remember(targetRelease) {
                        AppUpdateSelector.selectApkAssetForDevice(targetRelease.apkAssets)
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                    ) {
                        AppUpdateBrandIcon(modifier = Modifier.size(36.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.app_update_home_offer_title, targetRelease.tagName),
                                style = MaterialTheme.typography.titleSmallStrong,
                                color = colors.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val subtitle = matched?.let { (asset, arch) ->
                                if (asset.size > 0L) {
                                    "${stringResource(R.string.app_update_arch_matched, arch)} · ${formatSize(context, asset.size)}"
                                } else {
                                    stringResource(R.string.app_update_arch_matched, arch)
                                }
                            } ?: targetRelease.name.ifBlank { stringResource(R.string.app_update_action_view) }
                            Text(
                                text = subtitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        MuseCapsuleButton(
                            text = stringResource(R.string.app_update_action_view),
                            onClick = { onOpenDialog(targetRelease) },
                            variant = IosCapsuleButtonVariant.Primary,
                            fillWidth = false,
                        )
                        IconButton(
                            onClick = { onIgnoreRelease(targetRelease.tagName) },
                            modifier = Modifier.size(32.dp),
                        ) {
                            Icon(
                                imageVector = MuseIcons.x,
                                contentDescription = stringResource(R.string.update_banner_close_cd),
                                tint = colors.onSurfaceVariant,
                                modifier = Modifier.size(MuseIconSizes.iconSmall),
                            )
                        }
                    }
                }

                is AppUpdateDownloadState.Downloading -> {
                    val isDirect = downloadState.channel == UpdateDownloadChannel.DIRECT
                    val channelLabel = stringResource(
                        if (isDirect) R.string.app_update_channel_direct else R.string.app_update_channel_mirror,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                    ) {
                        UpdateLeadingBadge(
                            icon = MuseIcons.download,
                            containerColor = if (isDirect) colors.tertiaryContainer else colors.surfaceContainerHigh,
                            tint = if (isDirect) colors.onTertiaryContainer else colors.onSurface,
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                            ) {
                                Text(
                                    text = stringResource(R.string.app_update_home_downloading_title, targetRelease.tagName),
                                    style = MaterialTheme.typography.titleSmallStrong,
                                    color = colors.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false),
                                )
                                UpdateStatusChip(
                                    label = channelLabel,
                                    containerColor = if (isDirect) colors.tertiaryContainer else colors.surfaceContainer,
                                    contentColor = if (isDirect) colors.onTertiaryContainer else colors.onSurfaceVariant,
                                )
                            }
                            Text(
                                text = formatProgressSummary(context, downloadState),
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        downloadState.progressPercent?.let { percent ->
                            Text(
                                text = "$percent%",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.onSurface,
                            )
                        }
                        IconButton(
                            onClick = onCancelDownload,
                            modifier = Modifier.size(MuseIconSizes.touchTarget),
                        ) {
                            Icon(
                                imageVector = MuseIcons.x,
                                contentDescription = stringResource(R.string.common_cancel),
                                tint = colors.onSurfaceVariant,
                                modifier = Modifier.size(MuseIconSizes.iconSmall),
                            )
                        }
                    }
                    val fraction = downloadState.progressFraction
                    if (fraction != null) {
                        LinearProgressIndicator(
                            progress = { fraction },
                            modifier = Modifier.fillMaxWidth().clip(MuseShapes.pill),
                            color = if (isDirect) colors.tertiary else accent,
                            trackColor = colors.surfaceContainerHigh,
                        )
                    } else {
                        LinearProgressIndicator(
                            modifier = Modifier.fillMaxWidth().clip(MuseShapes.pill),
                            color = if (isDirect) colors.tertiary else accent,
                            trackColor = colors.surfaceContainerHigh,
                        )
                    }
                    if (downloadState.fallbackNotice) {
                        Text(
                            text = stringResource(R.string.app_update_fallback_notice),
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.tertiary,
                        )
                    }
                }

                is AppUpdateDownloadState.Verifying -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                    ) {
                        UpdateLeadingBadge(MuseIcons.shieldCheck, colors.surfaceContainerHigh, accent)
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.app_update_home_verifying_title, targetRelease.tagName),
                                style = MaterialTheme.typography.titleSmallStrong,
                                color = colors.onSurface,
                            )
                            Text(
                                text = stringResource(R.string.app_update_verifying_hint),
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurfaceVariant,
                            )
                        }
                    }
                    LinearProgressIndicator(
                        modifier = Modifier.fillMaxWidth().clip(MuseShapes.pill),
                        color = accent,
                        trackColor = colors.surfaceContainerHigh,
                    )
                }

                is AppUpdateDownloadState.ReadyToInstall -> {
                    val sizeText = formatSize(context, downloadState.apkFile.length())
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                    ) {
                        UpdateLeadingBadge(MuseIcons.check, accentBg, accent)
                        Column(modifier = Modifier.weight(1f)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                            ) {
                                Text(
                                    text = stringResource(R.string.app_update_home_ready_title, targetRelease.tagName),
                                    style = MaterialTheme.typography.titleSmallStrong,
                                    color = colors.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false),
                                )
                                UpdateStatusChip(
                                    label = stringResource(R.string.app_update_badge_verified),
                                    containerColor = accentBg,
                                    contentColor = accent,
                                )
                            }
                            Text(
                                text = stringResource(
                                    if (downloadState.sha256Verified) {
                                        R.string.app_update_ready_sub_sha
                                    } else {
                                        R.string.app_update_ready_sub
                                    },
                                    sizeText,
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        MuseCapsuleButton(
                            text = stringResource(R.string.app_update_action_install),
                            onClick = onInstallReady,
                            variant = IosCapsuleButtonVariant.Primary,
                            fillWidth = false,
                        )
                    }
                }

                is AppUpdateDownloadState.Failed -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                    ) {
                        UpdateLeadingBadge(MuseIcons.alertCircle, colors.errorContainer, colors.error)
                        Column(modifier = Modifier.weight(1f)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                            ) {
                                Text(
                                    text = stringResource(R.string.app_update_home_failed_title, targetRelease.tagName),
                                    style = MaterialTheme.typography.titleSmallStrong,
                                    color = colors.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false),
                                )
                                UpdateStatusChip(
                                    label = stringResource(R.string.app_update_badge_failed),
                                    containerColor = colors.errorContainer,
                                    contentColor = colors.error,
                                )
                            }
                            Text(
                                text = stringResource(R.string.app_update_home_failed_sub),
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        IconButton(onClick = onDismissFailed, modifier = Modifier.size(32.dp)) {
                            Icon(
                                imageVector = MuseIcons.x,
                                contentDescription = stringResource(R.string.common_close),
                                tint = colors.onSurfaceVariant,
                                modifier = Modifier.size(MuseIconSizes.iconSmall),
                            )
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                        MuseCapsuleButton(
                            text = stringResource(R.string.app_update_action_retry),
                            onClick = { onRetryDownload(targetRelease) },
                            variant = IosCapsuleButtonVariant.Primary,
                            fillWidth = false,
                        )
                        MuseCapsuleButton(
                            text = stringResource(R.string.app_update_action_official),
                            onClick = onOpenOfficialPage,
                            variant = IosCapsuleButtonVariant.Secondary,
                            fillWidth = false,
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun InAppUpdateSheetDialog(
    release: UpdateChecker.ReleaseInfo,
    matchedAsset: UpdateChecker.ApkAsset,
    matchedArch: String,
    onDismiss: () -> Unit,
    onIgnoreRelease: (() -> Unit)? = null,
    appUpdateManager: AppUpdateManager = koinInject(),
) {
    val context = LocalContext.current
    val downloadState by appUpdateManager.state.collectAsStateWithLifecycle()
    val permissionGuide = rememberInstallPermissionGuide(appUpdateManager)
    val dark = isSystemInDarkTheme()
    val colors = MaterialTheme.colorScheme
    val accent = if (dark) LaurelGreenBright else LaurelGreen
    val accentBg = if (dark) LaurelGreenDarkContainer else LaurelGreenLightContainer
    val currentVersion = remember(context) { UpdateNotifier.getCurrentVersionName(context) }

    val matchingState = when (val st = downloadState) {
        is AppUpdateDownloadState.Downloading -> st.takeIf { it.release.tagName == release.tagName }
        is AppUpdateDownloadState.Verifying -> st.takeIf { it.release.tagName == release.tagName }
        is AppUpdateDownloadState.ReadyToInstall -> st.takeIf { it.release.tagName == release.tagName }
        is AppUpdateDownloadState.Failed -> st.takeIf { it.release.tagName == release.tagName }
        AppUpdateDownloadState.Idle -> null
    } ?: AppUpdateDownloadState.Idle

    val openOfficial: () -> Unit = {
        runCatching {
            ShareIntentHelper.startChooserSafely(context, UpdateNotifier.buildOfficialDownloadIntent())
        }.onFailure { error ->
            Logger.w("AppUpdateUi", "Failed to open official download page: ${error.message}")
            MuseToast.show(context.getString(R.string.settings_fix_browser_failed))
        }
    }

    val headingRes = when (matchingState) {
        AppUpdateDownloadState.Idle -> R.string.app_update_dialog_title
        is AppUpdateDownloadState.Downloading -> R.string.app_update_dialog_downloading_title
        is AppUpdateDownloadState.Verifying -> R.string.app_update_dialog_verifying_title
        is AppUpdateDownloadState.ReadyToInstall -> R.string.app_update_dialog_ready_title
        is AppUpdateDownloadState.Failed -> R.string.app_update_dialog_failed_title
    }

    val screenHeightDp = LocalConfiguration.current.screenHeightDp
    val changelogMaxHeight = (screenHeightDp * 0.28f).dp.coerceIn(140.dp, 240.dp)
    TrackAppUpdateDialog()
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        UpdateSheetSurface {
            Column(
                modifier = Modifier.padding(MuseSpacing.lg),
                verticalArrangement = Arrangement.spacedBy(MuseSpacing.md),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                ) {
                    if (matchingState is AppUpdateDownloadState.Idle || matchingState is AppUpdateDownloadState.Downloading) {
                        AppUpdateBrandIcon(modifier = Modifier.size(44.dp))
                    } else {
                        UpdateLeadingBadge(
                            icon = when (matchingState) {
                                is AppUpdateDownloadState.ReadyToInstall -> MuseIcons.check
                                is AppUpdateDownloadState.Failed -> MuseIcons.alertCircle
                                is AppUpdateDownloadState.Verifying -> MuseIcons.shieldCheck
                                else -> MuseIcons.download
                            },
                            containerColor = when (matchingState) {
                                is AppUpdateDownloadState.ReadyToInstall -> accentBg
                                is AppUpdateDownloadState.Failed -> colors.errorContainer
                                else -> colors.surfaceContainerHigh
                            },
                            tint = when (matchingState) {
                                is AppUpdateDownloadState.ReadyToInstall -> accent
                                is AppUpdateDownloadState.Failed -> colors.error
                                else -> colors.onSurface
                            },
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(headingRes),
                            style = MaterialTheme.typography.titleMedium,
                            color = colors.onSurface,
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                        ) {
                            Text(
                                text = currentVersion,
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurfaceVariant,
                                modifier = Modifier.weight(1f, fill = false),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = "→",
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurfaceVariant,
                                maxLines = 1,
                            )
                            UpdateStatusChip(
                                label = release.tagName,
                                containerColor = accentBg,
                                contentColor = accent,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                        }
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(
                            imageVector = MuseIcons.x,
                            contentDescription = stringResource(R.string.common_close),
                            tint = colors.onSurfaceVariant,
                        )
                    }
                }

                when (matchingState) {
                    AppUpdateDownloadState.Idle -> {
                        Surface(
                            shape = MuseShapes.medium,
                            color = colors.background,
                            border = BorderStroke(MuseBorderWidth.hairline, colors.outlineVariant),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = MuseSpacing.md, vertical = MuseSpacing.sm),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = stringResource(R.string.app_update_arch_matched, matchedArch),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.onSurfaceVariant,
                                )
                                if (matchedAsset.size > 0L) {
                                    Text(
                                        text = formatSize(context, matchedAsset.size),
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        color = colors.onSurface,
                                    )
                                }
                            }
                        }

                        val changelogScrollState = rememberScrollState()
                        val changelogText = remember(release.body) { release.body.trim() }
                        Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
                            Text(
                                text = stringResource(R.string.app_update_changelog_title),
                                style = MaterialTheme.typography.labelMedium,
                                color = colors.onSurfaceVariant,
                            )
                            Surface(
                                shape = MuseShapes.medium,
                                color = colors.background,
                                border = BorderStroke(MuseBorderWidth.hairline, colors.outlineVariant),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Box(modifier = Modifier.fillMaxWidth()) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .heightIn(min = 64.dp, max = changelogMaxHeight)
                                            .verticalScroll(changelogScrollState)
                                            .padding(horizontal = MuseSpacing.md, vertical = MuseSpacing.sm),
                                    ) {
                                        MarkdownText(
                                            text = changelogText.ifEmpty {
                                                stringResource(R.string.app_update_changelog_empty)
                                            },
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = colors.onSurface,
                                        )
                                    }
                                    if (changelogScrollState.canScrollForward) {
                                        Box(
                                            modifier = Modifier
                                                .align(Alignment.BottomCenter)
                                                .fillMaxWidth()
                                                .height(24.dp)
                                                .background(
                                                    Brush.verticalGradient(
                                                        colors = listOf(Color.Transparent, colors.background),
                                                    ),
                                                ),
                                        )
                                    }
                                }
                            }
                        }

                        Surface(
                            shape = MuseShapes.medium,
                            color = colors.surfaceContainer,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = MuseSpacing.sm, vertical = MuseSpacing.sm),
                                verticalAlignment = Alignment.Top,
                                horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                            ) {
                                Icon(
                                    imageVector = MuseIcons.shieldCheck,
                                    contentDescription = null,
                                    tint = accent,
                                    modifier = Modifier.size(MuseIconSizes.iconSmall),
                                )
                                Text(
                                    text = stringResource(R.string.app_update_route_security_note),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.onSurfaceVariant,
                                )
                            }
                        }

                        Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
                            MuseCapsuleButton(
                                text = if (matchedAsset.size > 0L) {
                                    stringResource(R.string.app_update_action_download_size, formatSize(context, matchedAsset.size))
                                } else {
                                    stringResource(R.string.app_update_action_download)
                                },
                                onClick = { appUpdateManager.startDownload(context, release) },
                                variant = IosCapsuleButtonVariant.Primary,
                                fillWidth = true,
                            )
                            MuseCapsuleButton(
                                text = stringResource(R.string.app_update_action_later),
                                onClick = onDismiss,
                                variant = IosCapsuleButtonVariant.Secondary,
                                fillWidth = true,
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (onIgnoreRelease != null) {
                                TextButton(onClick = {
                                    onIgnoreRelease()
                                    onDismiss()
                                }) {
                                    Text(
                                        text = stringResource(R.string.app_update_action_ignore),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = colors.onSurfaceVariant,
                                    )
                                }
                            }
                            TextButton(onClick = openOfficial) {
                                Text(
                                    text = stringResource(R.string.app_update_action_official),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.onSurfaceVariant,
                                )
                            }
                        }
                    }

                    is AppUpdateDownloadState.Downloading -> {
                        val isDirect = matchingState.channel == UpdateDownloadChannel.DIRECT
                        Surface(
                            shape = MuseShapes.large,
                            color = colors.background,
                            border = BorderStroke(MuseBorderWidth.hairline, colors.outlineVariant),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                modifier = Modifier.padding(MuseSpacing.md),
                                verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    UpdateStatusChip(
                                        label = stringResource(
                                            if (isDirect) R.string.app_update_channel_direct else R.string.app_update_channel_mirror,
                                        ),
                                        containerColor = if (isDirect) colors.tertiaryContainer else colors.surfaceContainer,
                                        contentColor = if (isDirect) colors.onTertiaryContainer else colors.onSurfaceVariant,
                                    )
                                    matchingState.progressPercent?.let { percent ->
                                        Text(
                                            text = "$percent%",
                                            style = MaterialTheme.typography.titleSmallStrong,
                                            color = colors.onSurface,
                                        )
                                    }
                                }
                                val fraction = matchingState.progressFraction
                                if (fraction != null) {
                                    LinearProgressIndicator(
                                        progress = { fraction },
                                        modifier = Modifier.fillMaxWidth().clip(MuseShapes.pill),
                                        color = if (isDirect) colors.tertiary else accent,
                                        trackColor = colors.surfaceContainerHigh,
                                    )
                                } else {
                                    LinearProgressIndicator(
                                        modifier = Modifier.fillMaxWidth().clip(MuseShapes.pill),
                                        color = if (isDirect) colors.tertiary else accent,
                                        trackColor = colors.surfaceContainerHigh,
                                    )
                                }
                                Text(
                                    text = formatProgressSummary(context, matchingState),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.onSurfaceVariant,
                                )
                                if (matchingState.fallbackNotice) {
                                    Text(
                                        text = stringResource(R.string.app_update_fallback_notice),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = colors.tertiary,
                                    )
                                }
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                        ) {
                            MuseCapsuleButton(
                                text = stringResource(R.string.common_cancel),
                                onClick = {
                                    appUpdateManager.cancelDownload(context)
                                    onDismiss()
                                },
                                variant = IosCapsuleButtonVariant.Secondary,
                                fillWidth = false,
                                modifier = Modifier.weight(1f),
                            )
                            MuseCapsuleButton(
                                text = stringResource(R.string.app_update_action_background),
                                onClick = onDismiss,
                                variant = IosCapsuleButtonVariant.Primary,
                                fillWidth = false,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }

                    is AppUpdateDownloadState.Verifying -> {
                        Text(
                            text = stringResource(R.string.app_update_verifying_hint),
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.onSurfaceVariant,
                        )
                        LinearProgressIndicator(
                            modifier = Modifier.fillMaxWidth().clip(MuseShapes.pill),
                            color = accent,
                            trackColor = colors.surfaceContainerHigh,
                        )
                        MuseCapsuleButton(
                            text = stringResource(R.string.app_update_action_background),
                            onClick = onDismiss,
                            variant = IosCapsuleButtonVariant.Secondary,
                            fillWidth = true,
                        )
                    }

                    is AppUpdateDownloadState.ReadyToInstall -> {
                        Text(
                            text = stringResource(
                                if (matchingState.sha256Verified) {
                                    R.string.app_update_ready_desc_sha
                                } else {
                                    R.string.app_update_ready_desc
                                },
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(MuseSpacing.xxs))
                        MuseCapsuleButton(
                            text = stringResource(R.string.app_update_action_install),
                            onClick = { permissionGuide.launchInstall() },
                            variant = IosCapsuleButtonVariant.Primary,
                            fillWidth = true,
                        )
                        MuseCapsuleButton(
                            text = stringResource(R.string.app_update_action_later),
                            onClick = onDismiss,
                            variant = IosCapsuleButtonVariant.Secondary,
                            fillWidth = true,
                        )
                    }

                    is AppUpdateDownloadState.Failed -> {
                        val descRes = when (matchingState.reason) {
                            UpdateFailureReason.VERIFICATION_FAILED -> R.string.app_update_failed_verify_desc
                            UpdateFailureReason.NO_MATCHING_APK -> R.string.app_update_failed_no_apk
                            else -> R.string.app_update_failed_desc
                        }
                        Text(
                            text = stringResource(descRes),
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.onSurfaceVariant,
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                        ) {
                            MuseCapsuleButton(
                                text = stringResource(R.string.app_update_action_official),
                                onClick = openOfficial,
                                variant = IosCapsuleButtonVariant.Secondary,
                                fillWidth = false,
                                modifier = Modifier.weight(1f),
                            )
                            MuseCapsuleButton(
                                text = stringResource(R.string.app_update_action_retry),
                                onClick = { appUpdateManager.startDownload(context, release) },
                                variant = IosCapsuleButtonVariant.Primary,
                                fillWidth = false,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun UpdateSheetSurface(content: @Composable () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val dialogMaxHeight = (LocalConfiguration.current.screenHeightDp * 0.86f).dp
    Surface(
        shape = MuseShapes.huge,
        color = colors.surface,
        border = BorderStroke(MuseBorderWidth.hairline, colors.outlineVariant),
        shadowElevation = MuseElevation.high,
        modifier = Modifier
            .padding(horizontal = MusePaddings.screen)
            .widthIn(max = 420.dp)
            .heightIn(max = dialogMaxHeight)
            .fillMaxWidth(),
        content = content,
    )
}

@Composable
private fun AppUpdateBrandIcon(modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        shape = MuseShapes.medium,
        color = colorResource(R.color.ic_launcher_background),
    ) {
        Image(
            painter = painterResource(R.mipmap.ic_launcher_foreground),
            contentDescription = null,
        )
    }
}

@Composable
internal fun UpdateLeadingBadge(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    containerColor: Color,
    tint: Color,
) {
    Box(
        modifier = Modifier
            .size(36.dp)
            .clip(CircleShape)
            .background(containerColor),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(MuseIconSizes.iconSmall),
        )
    }
}

@Composable
private fun UpdateStatusChip(
    label: String,
    containerColor: Color,
    contentColor: Color,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        shape = MuseShapes.pill,
        color = containerColor,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            color = contentColor,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = MuseSpacing.xs, vertical = 2.dp),
        )
    }
}

internal fun formatSize(context: Context, bytes: Long): String =
    Formatter.formatShortFileSize(context, bytes.coerceAtLeast(0L))

private fun formatProgressSummary(context: Context, state: AppUpdateDownloadState.Downloading): String {
    val downloadedText = formatSize(context, state.downloadedBytes)
    val bytesPart = if (state.totalBytes > 0L) {
        context.getString(R.string.app_update_bytes_progress, downloadedText, formatSize(context, state.totalBytes))
    } else {
        context.getString(R.string.app_update_bytes_only, downloadedText)
    }
    return if (state.speedBytesPerSec > 0L) {
        "$bytesPart · ${context.getString(R.string.app_update_speed_format, formatSize(context, state.speedBytesPerSec))}"
    } else {
        bytesPart
    }
}
