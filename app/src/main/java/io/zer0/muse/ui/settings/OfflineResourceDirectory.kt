package io.zer0.muse.ui.settings

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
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
import io.zer0.muse.ui.common.form.MuseSelectionSheet
import io.zer0.muse.ui.common.state.MuseIndeterminateProgressBar
import io.zer0.muse.ui.runtime.installedRuntimeCapabilityLabel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

internal enum class LocalDownload(@StringRes val title: Int, @StringRes val purpose: Int?) {
    RUNTIME(R.string.onboarding_runtime_ubuntu, null),
    TEXT(R.string.onboarding_local_text, R.string.resource_model_purpose_text),
    SPEECH(R.string.resource_model_asr, R.string.resource_model_purpose_speech),
    SPEAKER(R.string.resource_model_speaker, R.string.resource_model_purpose_speaker),
}

internal data class DownloadStatus(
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
internal val paused = DownloadStatus(R.string.asr_local_download_paused, R.string.onboarding_local_resume)
private val missing = DownloadStatus(R.string.resource_state_missing, R.string.onboarding_local_download)
private val installed = DownloadStatus(R.string.onboarding_local_installed)
private val failed = DownloadStatus(R.string.resource_download_failed, R.string.common_retry)
internal val unsupported = DownloadStatus(R.string.onboarding_local_incompatible)

internal data class DownloadOption(
    val kind: LocalDownload,
    val bytes: Long?,
    val status: DownloadStatus,
    val start: () -> Unit,
    val pause: (() -> Unit)? = null,
    val currentlyInstalled: Boolean = false,
    val active: Boolean = false,
    val needsNetwork: Boolean = true,
    @StringRes val purpose: Int? = kind.purpose,
    val hasPartial: Boolean = false,
    val management: (@Composable (onDismiss: () -> Unit) -> Unit)? = null,
)

private data class RuntimeDownloadFacts(
    val archiveBytes: Long?,
    val canResume: Boolean,
    val localResume: Boolean,
    val previousFailure: Boolean,
    val modelsSupported: Boolean,
)

@Composable
internal fun OfflineResourceDirectory(
    modifier: Modifier = Modifier,
    initialTab: Int = 0,
    initialSpeechFilter: Boolean = false,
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
                localResume = operation?.isLocalArchive == true && operation.phase.canResume,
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
        } else {
            null
        },
        currentlyInstalled = runtimeState is RuntimeState.Ready,
        active = runtimeActive,
        needsNetwork = !facts.localResume,
        purpose = (runtimeState as? RuntimeState.Ready)?.let(::installedRuntimeCapabilityLabel),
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
            LocalDownload.SPEECH,
            speechFiles?.takeIf { it.status == LocalModelStore.ModelStatus.READY }?.bytes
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
    ).map { option ->
        if (facts.modelsSupported || option.active || option.currentlyInstalled) {
            option
        } else {
            option.copy(status = unsupported)
        }
    }
    OfflineResourceCatalog(
        options = listOf(runtime) + models,
        modifier = modifier,
        initialTab = initialTab,
        initialSpeechFilter = initialSpeechFilter,
        runtime = RuntimeDirectoryDetails(runtimeProgress, runtimeError, facts.previousFailure, onManageRuntime, onOpenRuntimeVersions),
    )
}

internal fun hasDownloadNetwork(context: Context): Boolean {
    val manager = context.getSystemService(ConnectivityManager::class.java) ?: return false
    val network = manager.activeNetwork ?: return false
    return manager.getNetworkCapabilities(network)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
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

internal fun LocalTextModelStatus.status(): DownloadStatus = when (this) {
    LocalTextModelStatus.Checking, LocalTextModelStatus.PreparingDownload,
    LocalTextModelStatus.Pausing, LocalTextModelStatus.Removing,
    -> preparing
    is LocalTextModelStatus.Ready -> installed
    is LocalTextModelStatus.Failed -> failed
    is LocalTextModelStatus.NeedsSpace -> needsSpace(bytes)
    is LocalTextModelStatus.Missing -> if (savedBytes > 0) paused else missing
    is LocalTextModelStatus.Downloading ->
        if (verifying) {
            verifyingStatus
        } else {
            downloading.at(bytes, LocalTextModelStore.TOTAL_BYTES)
                .copy(sourceIndex = sourceIndex, speedBytesPerSecond = speedBytesPerSecond)
        }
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
