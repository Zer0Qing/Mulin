package io.zer0.muse.ui.settings

import android.net.ConnectivityManager
import android.net.NetworkCapabilities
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.common.Logger
import io.zer0.muse.R
import io.zer0.muse.asr.AsrProviderType
import io.zer0.muse.asr.local.LocalModelDownloader
import io.zer0.muse.asr.local.LocalModelDownloader.DownloadState
import io.zer0.muse.asr.local.LocalModelStore
import io.zer0.muse.asr.local.LocalModelStoreBridge
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.settings.ConfirmDeleteDialog
import io.zer0.muse.ui.common.state.MuseIndeterminateProgressBar
import io.zer0.muse.ui.common.state.MuseProgressBar
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.navigationItem
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.compose.koinInject

private val DownloadState.stage: Int?
    get() = when (this) {
        DownloadState.Preparing -> R.string.local_text_preparing_download
        is DownloadState.Downloading -> R.string.asr_local_download_downloading
        is DownloadState.Verifying -> R.string.asr_local_download_verifying
        DownloadState.Pausing -> R.string.local_text_pausing
        DownloadState.Deleting -> R.string.local_text_removing
        DownloadState.Idle, DownloadState.Paused, DownloadState.Done, DownloadState.Failed, is DownloadState.NeedsSpace -> null
    }

private val DownloadState.busy: Boolean get() = stage != null

private fun fraction(bytes: Long): Float = (bytes.toDouble() / LocalModelDownloader.TOTAL_BYTES).toFloat().coerceIn(0f, 1f)

@Composable
internal fun LocalModelEntryRow(onClick: () -> Unit) {
    val context = LocalContext.current
    val downloadState by LocalModelDownloader.state.collectAsStateWithLifecycle()
    val files by LocalModelStoreBridge.files.collectAsStateWithLifecycle()
    LaunchedEffect(context) { withContext(Dispatchers.IO) { LocalModelStoreBridge.refresh() } }
    val subtitle = when (val state = downloadState) {
        DownloadState.Preparing -> stringResource(R.string.local_text_preparing_download)
        is DownloadState.Downloading -> stringResource(R.string.settings_asr_local_model_entry_downloading, (fraction(state.bytesDone) * 100).toInt())
        is DownloadState.Verifying -> stringResource(R.string.asr_local_download_verifying)
        DownloadState.Pausing -> stringResource(R.string.local_text_pausing)
        DownloadState.Deleting -> stringResource(R.string.local_text_removing)
        else -> when (val snapshot = files) {
            null -> stringResource(R.string.local_text_checking)
            else -> when (snapshot.status) {
                LocalModelStore.ModelStatus.READY -> stringResource(
                    R.string.settings_asr_local_model_entry_ready,
                    Formatter.formatShortFileSize(context, snapshot.bytes),
                )
                LocalModelStore.ModelStatus.INCOMPLETE -> stringResource(R.string.settings_asr_local_model_entry_incomplete)
                LocalModelStore.ModelStatus.NOT_DOWNLOADED ->
                    if (state is DownloadState.Failed) stringResource(R.string.settings_asr_local_model_entry_failed)
                    else stringResource(
                        R.string.settings_asr_local_model_entry_not_downloaded,
                        Formatter.formatShortFileSize(context, LocalModelDownloader.TOTAL_BYTES),
                    )
            }
        }
    }
    CardGroup(modifier = Modifier.padding(top = MusePaddings.itemGap)) {
        navigationItem(
            key = "local_asr_model_entry",
            title = stringResource(R.string.settings_asr_local_model_entry_title),
            subtitle = subtitle,
            leadingContent = {
                Icon(
                    MuseIcons.download,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(MuseIconSizes.iconMedium),
                )
            },
            onClick = onClick,
        )
    }
}

@Composable
internal fun LocalModelDownloadCard(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val localizedResources = LocalResources.current
    val scope = rememberCoroutineScope()
    val settings: SettingsRepository = koinInject()
    val downloadState by LocalModelDownloader.state.collectAsStateWithLifecycle()
    val files by LocalModelStoreBridge.files.collectAsStateWithLifecycle()
    val config by settings.asrConfigFlow.collectAsStateWithLifecycle(initialValue = null)
    var showMetered by remember { mutableStateOf(false) }
    var showDelete by remember { mutableStateOf(false) }
    var switching by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<Int?>(null) }

    LaunchedEffect(context) { withContext(Dispatchers.IO) { LocalModelStoreBridge.refresh() } }
    LaunchedEffect(downloadState.busy) {
        if (downloadState.busy) error = null
    }

    fun requestDownload() {
        error = null
        val connectivity = context.getSystemService(ConnectivityManager::class.java)
        val capabilities = connectivity?.getNetworkCapabilities(connectivity.activeNetwork)
        when {
            capabilities == null && files?.remaining != 0L -> error = R.string.local_text_network_unavailable
            capabilities == null || capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) ->
                LocalModelDownloader.start(context)
            else -> showMetered = true
        }
    }

    LocalAsrDownloadContent(
        files = files,
        state = downloadState,
        usingLocal = config?.provider == AsrProviderType.LOCAL_SENSEVOICE,
        maySelect = config != null && !switching,
        switching = switching,
        error = error,
        onDownload = ::requestDownload,
        onPause = LocalModelDownloader::pause,
        onDelete = { showDelete = true },
        onUse = {
            if (!switching && !LocalModelDownloader.state.value.busy) {
                switching = true
                error = null
                scope.launch(start = CoroutineStart.UNDISPATCHED) {
                    try {
                        withContext(NonCancellable) { settings.selectLocalAsrEngine() }
                        MuseToast.show(localizedResources.getString(R.string.asr_local_download_use_done))
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        Logger.w("LocalAsrModelPage", "Could not enable the local speech engine", failure)
                        error = R.string.asr_local_download_use_failed
                    } finally {
                        switching = false
                    }
                }
            }
        },
        modifier = modifier,
    )

    if (showMetered && !downloadState.busy) {
        MuseDialog(
            onDismissRequest = { showMetered = false },
            title = stringResource(R.string.asr_local_download_title),
            content = {
                Text(stringResource(
                    R.string.asr_local_download_metered_confirm,
                    Formatter.formatShortFileSize(context, LocalModelDownloader.TOTAL_BYTES),
                ))
            },
            confirmText = stringResource(R.string.asr_local_download_action),
            onConfirm = {
                showMetered = false
                LocalModelDownloader.start(context)
            },
            dismissText = stringResource(R.string.common_cancel),
            onDismiss = { showMetered = false },
        )
    }

    if (showDelete && !downloadState.busy && !switching) {
        ConfirmDeleteDialog(
            title = stringResource(R.string.asr_local_download_delete),
            itemName = stringResource(R.string.asr_local_download_title),
            consequence = stringResource(R.string.asr_local_remove_consequence),
            confirmText = stringResource(R.string.asr_local_download_delete),
            onDismiss = { showDelete = false },
            onConfirm = {
                showDelete = false
                error = null
                scope.launch(start = CoroutineStart.UNDISPATCHED) {
                    try {
                        if (!LocalModelDownloader.delete(context)) error = R.string.asr_local_download_delete_failed
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        Logger.w("LocalAsrModelPage", "Could not remove speech model files", failure)
                        error = R.string.asr_local_download_delete_failed
                    }
                }
            },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LocalAsrDownloadContent(
    files: LocalModelStore.Snapshot?,
    state: DownloadState,
    usingLocal: Boolean,
    maySelect: Boolean,
    switching: Boolean,
    error: Int?,
    onDownload: () -> Unit,
    onPause: () -> Unit,
    onDelete: () -> Unit,
    onUse: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val stage = state.stage
    CardGroup(modifier = modifier.fillMaxWidth()) {
        content(key = "local_model_download_body") {
            Column(
                modifier = Modifier.fillMaxWidth().padding(MusePaddings.cardInner),
                verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
            ) {
                Text(stringResource(R.string.asr_local_download_title), style = MaterialTheme.typography.titleMedium)
                val description = if (files?.status == LocalModelStore.ModelStatus.READY) {
                    stringResource(R.string.asr_local_download_ready_desc)
                } else {
                    stringResource(R.string.asr_local_download_desc, Formatter.formatShortFileSize(context, LocalModelDownloader.TOTAL_BYTES))
                }
                Text(description, style = MaterialTheme.typography.bodySmall)
                if (switching) {
                    MuseIndeterminateProgressBar()
                } else if (stage != null) {
                    Text(stringResource(stage))
                    if (state is DownloadState.Downloading) {
                        MuseProgressBar(fraction(state.bytesDone))
                        Text(stringResource(
                            R.string.local_text_progress,
                            Formatter.formatShortFileSize(context, state.bytesDone),
                            Formatter.formatShortFileSize(context, LocalModelDownloader.TOTAL_BYTES),
                        ))
                    } else {
                        MuseIndeterminateProgressBar()
                    }
                    if (state is DownloadState.Downloading || state is DownloadState.Verifying || state is DownloadState.Preparing) {
                        MuseCapsuleButton(
                            text = stringResource(R.string.local_text_pause_download),
                            onClick = onPause,
                            variant = IosCapsuleButtonVariant.Secondary,
                            fillWidth = false,
                        )
                    }
                } else if (files == null) {
                    Text(stringResource(R.string.local_text_checking))
                    MuseIndeterminateProgressBar()
                } else {
                    val errorMessage = when {
                        error != null -> stringResource(error)
                        state is DownloadState.NeedsSpace -> stringResource(
                            R.string.asr_local_download_insufficient_space,
                            Formatter.formatShortFileSize(context, state.bytes),
                        )
                        state is DownloadState.Failed -> stringResource(R.string.local_text_download_failed)
                        else -> null
                    }
                    errorMessage?.let {
                        Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                    }
                    if (files.status == LocalModelStore.ModelStatus.READY) {
                        Text(stringResource(R.string.asr_local_download_ready, Formatter.formatShortFileSize(context, files.bytes)))
                        if (usingLocal) Text(stringResource(R.string.asr_local_download_using))
                    } else {
                        if (state is DownloadState.Paused) Text(stringResource(R.string.asr_local_download_paused))
                        if (files.bytes > 0) Text(stringResource(R.string.local_text_storage, Formatter.formatShortFileSize(context, files.bytes)))
                        if (usingLocal) Text(stringResource(R.string.asr_local_download_unavailable))
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                        verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                    ) {
                        if (files.status != LocalModelStore.ModelStatus.READY) {
                            val label = when {
                                files.bytes > 0 -> R.string.asr_local_download_resume
                                state is DownloadState.Failed -> R.string.common_retry
                                else -> R.string.asr_local_download_action
                            }
                            MuseCapsuleButton(text = stringResource(label), onClick = onDownload, fillWidth = false)
                        } else if (!usingLocal) {
                            MuseCapsuleButton(
                                text = stringResource(R.string.asr_local_download_use),
                                onClick = onUse,
                                enabled = maySelect,
                                fillWidth = false,
                            )
                        }
                        if (files.status != LocalModelStore.ModelStatus.NOT_DOWNLOADED) {
                            MuseCapsuleButton(
                                text = stringResource(R.string.asr_local_download_delete),
                                onClick = onDelete,
                                variant = IosCapsuleButtonVariant.Text,
                                fillWidth = false,
                            )
                        }
                    }
                }
            }
        }
    }
}
