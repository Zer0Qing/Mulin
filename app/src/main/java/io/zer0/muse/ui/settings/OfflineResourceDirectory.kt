package io.zer0.muse.ui.settings

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.text.format.Formatter
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.muse.R
import io.zer0.muse.asr.local.LocalModelDownloader
import io.zer0.muse.asr.local.LocalModelDownloader.DownloadState
import io.zer0.muse.asr.local.LocalModelStore
import io.zer0.muse.asr.local.LocalModelStoreBridge
import io.zer0.muse.asr.local.RecordingSpeakerResource
import io.zer0.muse.asr.local.RecordingSpeakerResource.Operation
import io.zer0.muse.localmodel.LocalTextModelStatus
import io.zer0.muse.localmodel.LocalTextModelStore
import io.zer0.muse.runtime.RuntimeInstallOperationStore
import io.zer0.muse.runtime.RuntimeInstallPhase
import io.zer0.muse.runtime.RuntimeInstallService
import io.zer0.muse.runtime.RuntimeInstallStatus
import io.zer0.muse.runtime.RuntimeInstaller
import io.zer0.muse.runtime.RuntimeManifestSource
import io.zer0.muse.runtime.RuntimeState
import io.zer0.muse.runtime.RuntimeStore
import io.zer0.muse.ui.common.form.MuseDropdown
import io.zer0.muse.ui.common.form.MuseSelectionSheet
import io.zer0.muse.ui.common.form.MuseTwoPageTabs
import io.zer0.muse.ui.common.settings.SectionLabel
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.state.MuseIndeterminateProgressBar
import io.zer0.muse.ui.theme.MuseAnimation
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.LocalMuseSheetDismiss
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.state.MuseProgressBar
import io.zer0.muse.ui.runtime.RuntimeInstallProgress
import io.zer0.muse.ui.runtime.ResourceActivityStage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

private enum class LocalDownload(@StringRes val title: Int, @StringRes val purpose: Int) {
    RUNTIME(R.string.onboarding_runtime_ubuntu, R.string.onboarding_runtime_purpose),
    TEXT(R.string.onboarding_local_text, R.string.resource_model_purpose_text),
    SPEECH(R.string.resource_model_asr, R.string.resource_model_purpose_speech),
    SPEAKER(R.string.resource_model_speaker, R.string.resource_model_purpose_speaker),
}

private data class DownloadStatus(
    @StringRes val label: Int,
    @StringRes val action: Int? = null,
    val fraction: Float? = null,
    val spaceNeeded: Long? = null,
    val sourceIndex: Int = 0,
    val speedBytesPerSecond: Long = 0,
)

private val downloading = DownloadStatus(R.string.runtime_stage_downloading)
private val verifyingStatus = DownloadStatus(R.string.runtime_stage_verifying)
private val preparing = DownloadStatus(R.string.runtime_stage_preparing)
private val paused = DownloadStatus(R.string.asr_local_download_paused, R.string.onboarding_local_resume)
private val missing = DownloadStatus(R.string.resource_state_missing, R.string.onboarding_local_download)
private val installed = DownloadStatus(R.string.onboarding_local_installed)
private val failed = DownloadStatus(R.string.resource_download_failed, R.string.common_retry)
private val unsupported = DownloadStatus(R.string.onboarding_local_incompatible)

private data class DownloadOption(
    val kind: LocalDownload,
    val bytes: Long?,
    val status: DownloadStatus,
    val start: () -> Unit,
    val pause: (() -> Unit)? = null,
    val currentlyInstalled: Boolean = false,
    val active: Boolean = false,
    val hasPartial: Boolean = false,
    val management: (@Composable (onDismiss: () -> Unit) -> Unit)? = null,
)

private data class RuntimeDownloadFacts(
    val archiveBytes: Long?,
    val canResume: Boolean,
    val previousFailure: Boolean,
    val modelsSupported: Boolean,
)

@Composable
internal fun OfflineResourceDirectory(
    modifier: Modifier = Modifier,
    initialTab: Int = 0,
    onManageRuntime: (() -> Unit)? = null,
    onOpenRuntimeVersions: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val runtimeState by RuntimeInstallStatus.state.collectAsStateWithLifecycle()
    val runtimeProgress by RuntimeInstallStatus.progress.collectAsStateWithLifecycle()
    val runtimeActive by RuntimeInstallStatus.serviceActive.collectAsStateWithLifecycle()
    val runtimeError by RuntimeInstallStatus.lastError.collectAsStateWithLifecycle()
    val text by LocalTextModelStore.status.collectAsStateWithLifecycle()
    val speech by LocalModelDownloader.state.collectAsStateWithLifecycle()
    val speechFiles by LocalModelStoreBridge.files.collectAsStateWithLifecycle()
    val speakers by RecordingSpeakerResource.status.collectAsStateWithLifecycle()
    val catalog by produceState<RuntimeDownloadFacts?>(null, context, runtimeActive, runtimeState, runtimeError) {
        value = withContext(Dispatchers.IO) {
            val nativeDir = File(context.applicationInfo.nativeLibraryDir.orEmpty())
            val nativeRuntime = RuntimeStore.missingNativeFiles(nativeDir).isEmpty()
            val operation = RuntimeInstallOperationStore(RuntimeStore(context).operationFile()).load()
            RuntimeInstallStatus.refresh(context)
            RuntimeDownloadFacts(
                archiveBytes = RuntimeManifestSource(context).bundledManifest()?.archive?.sizeBytes?.takeIf { nativeRuntime },
                canResume = operation?.phase?.canResume == true,
                previousFailure = operation?.phase == RuntimeInstallPhase.FAILED_RETRYABLE ||
                    operation?.phase == RuntimeInstallPhase.FAILED_PERMANENT,
                modelsSupported = File(nativeDir, "libonnxruntime.so").isFile,
            )
        }
    }
    LaunchedEffect(context) {
        LocalTextModelStore.refresh(context)
        withContext(Dispatchers.IO) { LocalModelStoreBridge.refresh() }
        RecordingSpeakerResource.refresh(context)
    }

    val facts = catalog ?: run {
        MuseIndeterminateProgressBar()
        return
    }
    val runtimeStatus = when {
        runtimeActive -> runtimeProgress.status()
        runtimeState is RuntimeState.Ready -> installed
        facts.archiveBytes == null -> unsupported
        runtimeError != null || facts.previousFailure -> failed
        runtimeState is RuntimeState.Broken -> DownloadStatus(R.string.onboarding_runtime_needs_repair, R.string.runtime_action_repair)
        facts.canResume -> paused
        else -> missing
    }
    val runtime = DownloadOption(
        LocalDownload.RUNTIME, (runtimeState as? RuntimeState.Ready)?.installedBytes ?: facts.archiveBytes, runtimeStatus,
        start = {
            when {
                facts.canResume -> RuntimeInstallService.startResume(context)
                runtimeState is RuntimeState.Broken -> RuntimeInstallService.startRepair(context)
                else -> RuntimeInstallService.start(context)
            }
        },
        pause = if (runtimeActive && runtimeProgress != RuntimeInstaller.Progress.Done) {
            { RuntimeInstallService.cancel(context) }
        } else null,
        currentlyInstalled = runtimeState is RuntimeState.Ready,
        active = runtimeActive,
    )
    val models = listOf(
        DownloadOption(
            LocalDownload.TEXT, (text as? LocalTextModelStatus.Ready)?.bytes ?: LocalTextModelStore.TOTAL_BYTES,
            text.status(), { LocalTextModelStore.start(context) },
            pause = (LocalTextModelStore::pause).takeIf {
                text is LocalTextModelStatus.Downloading || text is LocalTextModelStatus.PreparingDownload
            },
            currentlyInstalled = text is LocalTextModelStatus.Ready,
            active = text is LocalTextModelStatus.Downloading || text is LocalTextModelStatus.PreparingDownload ||
                text is LocalTextModelStatus.Pausing || text is LocalTextModelStatus.Removing,
            hasPartial = when (val snapshot = text) {
                is LocalTextModelStatus.Missing -> snapshot.savedBytes > 0L
                is LocalTextModelStatus.Failed -> snapshot.savedBytes > 0L
                is LocalTextModelStatus.NeedsSpace -> snapshot.savedBytes > 0L
                else -> false
            },
            management = { close -> LocalTextModelDialog(onDismiss = close) },
        ),
        DownloadOption(
            LocalDownload.SPEECH, speechFiles?.takeIf { it.status == LocalModelStore.ModelStatus.READY }?.bytes
                ?: LocalModelDownloader.TOTAL_BYTES,
            speech.status(speechFiles), { LocalModelDownloader.start(context) },
            pause = (LocalModelDownloader::pause).takeIf {
                speech is DownloadState.Downloading || speech == DownloadState.Preparing || speech is DownloadState.Verifying
            },
            currentlyInstalled = speechFiles?.status == LocalModelStore.ModelStatus.READY,
            active = speech is DownloadState.Downloading || speech is DownloadState.Verifying || speech == DownloadState.Preparing ||
                speech == DownloadState.Pausing || speech == DownloadState.Deleting,
            hasPartial = speechFiles?.status == LocalModelStore.ModelStatus.INCOMPLETE,
            management = { close ->
                MuseSelectionSheet(title = stringResource(R.string.resource_model_asr), onDismissRequest = close) {
                    SenseVoiceAttribution()
                    LocalModelDownloadCard()
                }
            },
        ),
        DownloadOption(
            LocalDownload.SPEAKER, RecordingSpeakerResource.BYTES, speakers.status(), { RecordingSpeakerResource.install(context) },
            pause = (RecordingSpeakerResource::pause).takeIf { speakers.operation is Operation.Downloading },
            currentlyInstalled = speakers.ready,
            active = speakers.operation is Operation.Downloading || speakers.operation == Operation.Verifying ||
                speakers.operation == Operation.Pausing || speakers.operation == Operation.Removing,
            hasPartial = speakers.partialBytes > 0L,
            management = { close ->
                MuseSelectionSheet(title = stringResource(R.string.resource_model_speaker), onDismissRequest = close) {
                    RecordingSpeakerResourceCard(allowRemoval = true)
                }
            },
        ),
    ).map { if (facts.modelsSupported) it else it.copy(status = unsupported, pause = null) }
    val options = listOf(runtime) + models

    var detail by rememberSaveable { mutableStateOf<LocalDownload?>(null) }
    var modelManagement by rememberSaveable { mutableStateOf<LocalDownload?>(null) }
    var offline by rememberSaveable { mutableStateOf<LocalDownload?>(null) }
    var selectedTab by rememberSaveable { mutableStateOf(initialTab) }
    var purposeFilter by rememberSaveable { mutableStateOf("") }
    val openOption: (DownloadOption) -> Unit = { option ->
        offline = null
        if (option.kind == LocalDownload.RUNTIME && onManageRuntime != null &&
            !option.active && option.currentlyInstalled
        ) {
            onManageRuntime()
        } else {
            detail = option.kind
        }
    }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(MusePaddings.sectionGap)) {
        val installedOptions = options.filter { it.currentlyInstalled && !it.active }
        val activeOptions = options.filter(DownloadOption::active)
        if (installedOptions.isNotEmpty()) {
            ResourceGroup(R.string.resource_installed_title, installedOptions, openOption)
        }
        if (activeOptions.isNotEmpty()) {
            ResourceGroup(R.string.resource_tasks_title, activeOptions, openOption)
        }
        MuseTwoPageTabs(
            first = stringResource(R.string.resource_environment_tab),
            second = stringResource(R.string.resource_models_tab),
            selectedIndex = selectedTab,
            onSelect = { selectedTab = it },
        )
        val reduced = MuseMotion.isReducedMotion()
        AnimatedVisibility(
            visible = selectedTab == 1,
            enter = if (reduced) EnterTransition.None else MuseMotion.expandFadeEnter(MuseAnimation.FAST_MS),
            exit = if (reduced) ExitTransition.None else MuseMotion.expandFadeExit(MuseAnimation.FAST_MS),
        ) {
            if (models.map { it.kind.purpose }.distinct().size > 1) {
                MuseDropdown(
                    value = purposeFilter,
                    onValueChange = { purposeFilter = it },
                    label = stringResource(R.string.resource_model_filter),
                    options = listOf("" to stringResource(R.string.common_all)) + models.map {
                        it.kind.name to stringResource(it.kind.purpose)
                    },
                    compact = true,
                )
            }
        }
        val catalogRows = if (selectedTab == 0) listOf(runtime) else models.filter {
            purposeFilter.isEmpty() || it.kind.name == purposeFilter
        }
        ResourceGroup(null, catalogRows, openOption)
    }

    val option = options.firstOrNull { it.kind == detail }
    if (option != null) {
        val close = { detail = null }
        when {
            option.currentlyInstalled && !option.active && option.management != null -> option.management.invoke(close)
            else -> MuseSelectionSheet(
                title = option.name(),
                subtitle = stringResource(option.kind.purpose),
                onDismissRequest = close,
            ) {
                val dismiss = LocalMuseSheetDismiss.current ?: close
                if (!option.active) Text(option.summary())
                if (!option.active && !option.currentlyInstalled && option.bytes != null && isMetered(context)) {
                    Text(
                        stringResource(R.string.onboarding_local_confirm_size, Formatter.formatShortFileSize(context, option.bytes)),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (offline == option.kind) {
                    Text(stringResource(R.string.local_text_network_unavailable), color = MaterialTheme.colorScheme.error)
                }
                if (option.active) {
                    if (option.kind == LocalDownload.RUNTIME) {
                        RuntimeInstallProgress(runtimeProgress, showRoute = true)
                    } else {
                        ResourceActivityStage(option.status.label)
                        option.status.fraction?.let { MuseProgressBar(it) } ?: MuseIndeterminateProgressBar()
                        if (option.status.speedBytesPerSecond > 0L) {
                            Text(stringResource(
                                R.string.resource_source_speed,
                                option.status.sourceIndex + 1,
                                Formatter.formatShortFileSize(context, option.status.speedBytesPerSecond),
                            ))
                        }
                    }
                }
                if (option.kind == LocalDownload.SPEECH) SenseVoiceAttribution()
                if (option.kind == LocalDownload.RUNTIME && (runtimeError != null || facts.previousFailure) && !option.active) {
                    Text(
                        stringResource(runtimeFailureReason(runtimeError)),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                option.pause?.let { pause ->
                    MuseCapsuleButton(
                        text = stringResource(if (option.kind == LocalDownload.RUNTIME) R.string.runtime_action_cancel else R.string.onboarding_local_pause),
                        onClick = pause,
                        variant = IosCapsuleButtonVariant.Secondary,
                    )
                }
                if (!option.active) {
                    option.status.action?.let { action ->
                        MuseCapsuleButton(
                            text = stringResource(action),
                            onClick = {
                                if (hasDownloadNetwork(context)) {
                                    offline = null
                                    option.start()
                                } else {
                                    offline = option.kind
                                }
                            },
                        )
                    }
                    MuseCapsuleButton(
                        text = stringResource(R.string.common_cancel),
                        onClick = dismiss,
                        variant = IosCapsuleButtonVariant.Text,
                    )
                }
                if (option.management != null && option.hasPartial && !option.active) {
                    MuseCapsuleButton(
                        text = stringResource(R.string.resource_action_manage),
                        variant = IosCapsuleButtonVariant.Text,
                        onClick = {
                            close()
                            modelManagement = option.kind
                        },
                    )
                }
                if (option.kind == LocalDownload.RUNTIME && !option.active && onOpenRuntimeVersions != null) {
                    MuseCapsuleButton(
                        text = stringResource(R.string.runtime_version_picker_title),
                        variant = IosCapsuleButtonVariant.Secondary,
                        onClick = {
                            close()
                            onOpenRuntimeVersions()
                        },
                    )
                }
                if (!option.active && option.kind == LocalDownload.RUNTIME && onManageRuntime != null) {
                    MuseCapsuleButton(
                        text = stringResource(R.string.resource_action_manage),
                        variant = IosCapsuleButtonVariant.Text,
                        onClick = { close(); onManageRuntime() },
                    )
                }
            }
        }
    }

    options.firstOrNull { it.kind == modelManagement }?.management?.invoke { modelManagement = null }
}

@Composable
private fun SenseVoiceAttribution() {
    Text(
        stringResource(R.string.resource_sensevoice_attribution),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

private fun isMetered(context: Context): Boolean =
    context.getSystemService(ConnectivityManager::class.java)?.isActiveNetworkMetered == true

private fun runtimeFailureReason(reason: String?): Int = when (
    io.zer0.muse.runtime.RuntimeInstallCardStore.errorKindOf(reason)
) {
    "self_check_failed" -> R.string.resource_failure_initialization
    "checksum_failed" -> R.string.resource_failure_integrity
    "no_space" -> R.string.resource_failure_space
    "download_failed" -> R.string.resource_failure_network
    else -> R.string.resource_download_failed
}

@Composable
private fun ResourceGroup(title: Int?, entries: List<DownloadOption>, onOpen: (DownloadOption) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap)) {
        title?.let { SectionLabel(stringResource(it)) }
        CardGroup {
            entries.forEach { option ->
                item(
                    key = option.kind.name,
                    headlineContent = { Text(option.name()) },
                    supportingContent = {
                        Column {
                            Text(stringResource(option.kind.purpose))
                            Text(
                                option.summary(),
                                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                            )
                            option.status.fraction?.let { MuseProgressBar(it) }
                        }
                    },
                    trailingContent = {
                        if (option.status != unsupported) {
                            val actionLabel = if (option.currentlyInstalled || option.active) R.string.resource_action_manage
                                else option.status.action ?: R.string.resource_action_manage
                            MuseCapsuleButton(
                                text = stringResource(actionLabel),
                                onClick = { onOpen(option) },
                                variant = IosCapsuleButtonVariant.Secondary,
                                fillWidth = false,
                            )
                        }
                    },
                )
            }
        }
    }
}

@Composable
private fun DownloadOption.summary(): String {
    val context = LocalContext.current
    val statusText = status.spaceNeeded?.let {
        stringResource(status.label, Formatter.formatShortFileSize(context, it))
    } ?: stringResource(status.label)
    val formattedSize = bytes?.let { Formatter.formatShortFileSize(context, it) }
    return listOfNotNull(formattedSize, statusText).joinToString(" · ")
}

private fun hasDownloadNetwork(context: Context): Boolean {
    val manager = context.getSystemService(ConnectivityManager::class.java) ?: return false
    val network = manager.activeNetwork ?: return false
    return manager.getNetworkCapabilities(network)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
}

@Composable
private fun DownloadOption.name(): String = if (kind == LocalDownload.TEXT) {
    stringResource(kind.title, LocalTextModelStore.DISPLAY_NAME)
} else {
    stringResource(kind.title)
}

private fun DownloadStatus.at(bytes: Long, total: Long): DownloadStatus =
    copy(fraction = if (total > 0L) (bytes.toDouble() / total).toFloat().coerceIn(0f, 1f) else null)

private fun RuntimeInstaller.Progress?.status(): DownloadStatus = when (this) {
    null -> preparing
    is RuntimeInstaller.Progress.Downloading -> downloading.at(downloaded, total)
    RuntimeInstaller.Progress.Verifying -> verifyingStatus
    is RuntimeInstaller.Progress.Extracting -> DownloadStatus(R.string.runtime_stage_extracting)
    RuntimeInstaller.Progress.SelfCheck -> DownloadStatus(R.string.runtime_stage_self_check)
    RuntimeInstaller.Progress.Done -> installed
}

private fun needsSpace(bytes: Long) = DownloadStatus(R.string.local_text_space, R.string.common_retry, spaceNeeded = bytes)

private fun LocalTextModelStatus.status(): DownloadStatus = when (this) {
    LocalTextModelStatus.Checking, LocalTextModelStatus.PreparingDownload,
    LocalTextModelStatus.Pausing, LocalTextModelStatus.Removing -> preparing
    is LocalTextModelStatus.Ready -> installed
    is LocalTextModelStatus.Failed -> failed
    is LocalTextModelStatus.NeedsSpace -> needsSpace(bytes)
    is LocalTextModelStatus.Missing -> if (savedBytes > 0) paused else missing
    is LocalTextModelStatus.Downloading ->
        if (verifying) verifyingStatus else downloading.at(bytes, LocalTextModelStore.TOTAL_BYTES)
            .copy(sourceIndex = sourceIndex, speedBytesPerSecond = speedBytesPerSecond)
}

private fun DownloadState.status(files: LocalModelStore.Snapshot?): DownloadStatus = when (this) {
    DownloadState.Idle, DownloadState.Done -> when (files?.status) {
        LocalModelStore.ModelStatus.READY -> installed
        LocalModelStore.ModelStatus.INCOMPLETE -> paused
        LocalModelStore.ModelStatus.NOT_DOWNLOADED -> missing
        null -> preparing
    }
    DownloadState.Preparing, DownloadState.Pausing, DownloadState.Deleting -> preparing
    DownloadState.Paused -> paused
    DownloadState.Failed -> failed
    is DownloadState.NeedsSpace -> needsSpace(bytes)
    is DownloadState.Downloading -> downloading.at(bytesDone, LocalModelDownloader.TOTAL_BYTES)
        .copy(sourceIndex = sourceIndex, speedBytesPerSecond = speedBytesPerSecond)
    is DownloadState.Verifying -> verifyingStatus
}

private fun RecordingSpeakerResource.Status.status(): DownloadStatus = when (val current = operation) {
    is Operation.Downloading -> downloading.at(current.bytes, RecordingSpeakerResource.BYTES)
        .copy(sourceIndex = current.sourceIndex, speedBytesPerSecond = current.speedBytesPerSecond)
    Operation.Verifying -> verifyingStatus
    Operation.Pausing, Operation.Removing -> preparing
    Operation.DownloadFailed -> failed
    Operation.Idle, Operation.RemoveFailed -> when {
        ready -> installed
        partialBytes > 0 -> paused
        else -> missing
    }
}
