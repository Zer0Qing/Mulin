package io.zer0.muse.ui.settings

import android.net.ConnectivityManager
import android.net.NetworkCapabilities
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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.common.Logger
import io.zer0.muse.R
import io.zer0.muse.asr.AsrConfig
import io.zer0.muse.asr.AsrProviderType
import io.zer0.muse.asr.local.LocalModelDownloader
import io.zer0.muse.asr.local.LocalModelDownloader.DownloadState
import io.zer0.muse.asr.local.LocalModelStore
import io.zer0.muse.asr.local.LocalModelStoreBridge
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.settings.ConfirmDeleteDialog
import io.zer0.muse.ui.common.state.MuseProgressBar
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.actionItem
import io.zer0.muse.ui.common.surface.destructiveItem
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
        is DownloadState.Downloading -> stringResource(
            R.string.settings_asr_local_model_entry_downloading,
            (fraction(state.bytesDone) * 100).toInt(),
        )
        is DownloadState.Verifying -> stringResource(R.string.asr_local_download_verifying)
        DownloadState.Pausing -> stringResource(R.string.local_text_pausing)
        DownloadState.Paused -> stringResource(R.string.asr_local_download_paused)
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
                    if (state is DownloadState.Failed) {
                        stringResource(R.string.settings_asr_local_model_entry_failed)
                    } else {
                        stringResource(
                            R.string.settings_asr_local_model_entry_not_downloaded,
                            Formatter.formatShortFileSize(context, LocalModelDownloader.TOTAL_BYTES),
                        )
                    }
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
                        withContext(Dispatchers.IO) { LocalModelStoreBridge.refresh() }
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

    if (files?.status == LocalModelStore.ModelStatus.READY && !downloadState.busy && !showDelete) {
        val localConfig = remember { AsrConfig(provider = AsrProviderType.LOCAL_SENSEVOICE) }
        SettingsAsrSampleCard(
            config = localConfig,
            localReady = true,
            providerName = stringResource(R.string.settings_asr_provider_local_sensevoice),
            currentConfig = { localConfig },
        )
    }

    if (showMetered && !downloadState.busy) {
        MuseDialog(
            onDismissRequest = { showMetered = false },
            title = stringResource(R.string.asr_local_download_title),
            content = {
                Text(
                    stringResource(
                        R.string.asr_local_download_metered_confirm,
                        Formatter.formatShortFileSize(context, LocalModelDownloader.TOTAL_BYTES),
                    ),
                )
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
    val ready = files?.status == LocalModelStore.ModelStatus.READY
    val total = Formatter.formatShortFileSize(context, LocalModelDownloader.TOTAL_BYTES)
    val partial = files?.bytes ?: 0L
    val status = when {
        switching -> stringResource(R.string.ui106_searchmodel_switching_speech)
        stage != null -> stringResource(stage)
        files == null -> stringResource(R.string.local_text_checking)
        ready -> stringResource(R.string.asr_local_download_ready, Formatter.formatShortFileSize(context, files.bytes))
        state is DownloadState.Paused -> stringResource(R.string.asr_local_download_paused)
        state is DownloadState.Failed || state is DownloadState.NeedsSpace -> null
        files.status == LocalModelStore.ModelStatus.INCOMPLETE ->
            stringResource(R.string.settings_asr_local_model_entry_incomplete)
        else -> stringResource(R.string.settings_asr_local_model_entry_not_downloaded, total)
    }
    val errorMessage = when {
        error != null -> stringResource(error)
        state.busy || switching -> null
        state is DownloadState.NeedsSpace ->
            stringResource(R.string.asr_local_download_insufficient_space, Formatter.formatShortFileSize(context, state.bytes))
        state is DownloadState.Failed -> stringResource(R.string.local_text_download_failed)
        else -> null
    }

    CardGroup(modifier = modifier.fillMaxWidth()) {
        content(key = "local_model_download_body") {
            Column(
                modifier = Modifier.fillMaxWidth().padding(MusePaddings.cardInner),
                verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
            ) {
                Text(stringResource(R.string.asr_local_download_title), style = MaterialTheme.typography.titleMedium)
                val feedback = rememberSettingsFeedback(status to errorMessage)
                status?.let {
                    Ui106SearchModelNote(it, Modifier.settingsFeedback(feedback, MaterialTheme.colorScheme.primary), announce = true)
                }
                when {
                    state is DownloadState.Downloading -> {
                        SettingsDownloadProgress(fraction(state.bytesDone))
                        Text(
                            stringResource(
                                R.string.local_text_progress,
                                Formatter.formatShortFileSize(context, state.bytesDone),
                                total,
                            ),
                            style = MaterialTheme.typography.labelMedium,
                        )
                    }
                    switching || stage != null || files == null -> SettingsDownloadProgress(progress = null)
                    !ready && partial > 0 -> {
                        MuseProgressBar(fraction(partial))
                        Text(
                            stringResource(
                                R.string.local_text_progress,
                                Formatter.formatShortFileSize(context, partial),
                                total,
                            ),
                            style = MaterialTheme.typography.labelMedium,
                        )
                    }
                    ready -> Ui106SearchModelNote(stringResource(R.string.asr_local_download_ready_desc))
                    else -> Unit
                }
                if (usingLocal && stage == null && files != null && !switching) {
                    Ui106SearchModelNote(
                        stringResource(
                            if (ready) R.string.asr_local_download_using else R.string.asr_local_download_unavailable,
                        ),
                    )
                }
                errorMessage?.let {
                    Ui106SearchModelNote(
                        it,
                        modifier = Modifier.settingsFeedback(feedback, MaterialTheme.colorScheme.error),
                        isError = true,
                        announce = true,
                    )
                }
            }
        }
        when {
            state is DownloadState.Downloading || state is DownloadState.Verifying || state is DownloadState.Preparing -> {
                actionItem(
                    key = "local_asr_pause",
                    title = stringResource(R.string.local_text_pause_download),
                    onClick = onPause,
                )
            }
            !state.busy && !switching && files != null -> {
                if (!ready) {
                    val label = when {
                        partial > 0 -> R.string.asr_local_download_resume
                        state is DownloadState.Failed -> R.string.common_retry
                        else -> R.string.asr_local_download_action
                    }
                    actionItem(key = "local_asr_download", title = stringResource(label), onClick = onDownload)
                } else if (!usingLocal) {
                    actionItem(
                        key = "local_asr_use",
                        title = stringResource(R.string.asr_local_download_use),
                        enabled = maySelect,
                        onClick = onUse,
                    )
                }
                if (files.status != LocalModelStore.ModelStatus.NOT_DOWNLOADED) {
                    destructiveItem(
                        key = "local_asr_delete",
                        title = stringResource(R.string.asr_local_download_delete),
                        onClick = onDelete,
                    )
                }
            }
            else -> Unit
        }
    }
}
