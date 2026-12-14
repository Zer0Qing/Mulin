package io.zer0.muse.ui.settings

import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.localmodel.LocalTextBackend
import io.zer0.muse.localmodel.LocalTextInference
import io.zer0.muse.localmodel.LocalTextInferenceEvent
import io.zer0.muse.localmodel.LocalTextModelFiles
import io.zer0.muse.localmodel.LocalTextModelStatus
import io.zer0.muse.localmodel.LocalTextModelStore
import io.zer0.muse.localmodel.LocalTextPromptTooLong
import io.zer0.muse.localmodel.LocalTextTimings
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseSelectionSheet
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.settings.ConfirmDeleteDialog
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.theme.MuseButtonSize
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class LocalTextRequest(val prompt: String, val backend: LocalTextBackend, val benchmark: Boolean)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LocalTextModelDialog(
    onDismiss: () -> Unit,
    detectNnapi: () -> Boolean = LocalTextInference::supportsNnapi,
    infer: (LocalTextModelFiles, String, LocalTextBackend, Boolean) -> Flow<LocalTextInferenceEvent> = LocalTextInference::generate,
) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val store = LocalTextModelStore
    val state by store.status.collectAsStateWithLifecycle()
    var prompt by rememberSaveable { mutableStateOf("") }
    var backend by rememberSaveable { mutableStateOf(LocalTextBackend.CPU) }
    var nnapiSupported by remember { mutableStateOf<Boolean?>(null) }
    var generationJob by remember { mutableStateOf<Job?>(null) }
    var reply by remember { mutableStateOf("") }
    var timings by remember { mutableStateOf<LocalTextTimings?>(null) }
    var measuredBackend by remember { mutableStateOf<LocalTextBackend?>(null) }
    var showingBenchmark by remember { mutableStateOf(false) }
    var lastRequest by remember { mutableStateOf<LocalTextRequest?>(null) }
    var stopped by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<Int?>(null) }
    var showMetered by rememberSaveable { mutableStateOf(false) }
    var showRemove by rememberSaveable { mutableStateOf(false) }
    var removing by remember { mutableStateOf(false) }
    val working = generationJob != null

    LaunchedEffect(context) {
        store.refresh(context)
        nnapiSupported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && withContext(Dispatchers.Default) {
            resultOf { detectNnapi() }.getOrNull() == true
        }
        if (nnapiSupported == false) backend = LocalTextBackend.CPU
    }

    fun download(savedBytes: Long) {
        error = null
        val connectivity = context.getSystemService(ConnectivityManager::class.java)
        val capabilities = connectivity?.getNetworkCapabilities(connectivity.activeNetwork)
        when {
            capabilities == null && savedBytes < store.TOTAL_BYTES -> error = R.string.local_text_network_unavailable
            capabilities == null || capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) -> store.start(context)
            else -> showMetered = true
        }
    }

    fun generate(request: LocalTextRequest) {
        if (generationJob != null || removing) return
        reply = ""
        timings = null
        error = null
        stopped = false
        lastRequest = request
        measuredBackend = request.backend
        showingBenchmark = request.benchmark
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                resultOf {
                    store.withInstalledModel(context) { files ->
                        infer(files, request.prompt, request.backend, request.benchmark).collect { event ->
                            when (event) {
                                is LocalTextInferenceEvent.Delta -> reply = event.text
                                is LocalTextInferenceEvent.Finished -> {
                                    reply = event.text
                                    timings = event.timings
                                }
                            }
                        }
                    }
                }.onError { _, failure ->
                    Logger.w("LocalTextModel", "Local text inference failed (${failure?.javaClass?.simpleName})")
                    error = when {
                        failure is LocalTextPromptTooLong -> R.string.local_text_prompt_long
                        request.backend == LocalTextBackend.NNAPI -> R.string.local_text_nnapi_failed
                        else -> R.string.local_text_generation_failed
                    }
                }
            } finally {
                generationJob = null
            }
        }
        generationJob = job
        job.start()
    }

    fun generate(benchmark: Boolean) = generate(
        LocalTextRequest(
            prompt = if (benchmark) LocalTextInference.BENCHMARK_PROMPT else prompt.trim(),
            backend = if (nnapiSupported == true) backend else LocalTextBackend.CPU,
            benchmark = benchmark,
        ),
    )

    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    val dismissKeyboard = {
        keyboard?.hide()
        focus.clearFocus()
    }
    val close = {
        generationJob?.cancel()
        onDismiss()
    }

    MuseSelectionSheet(
        title = stringResource(R.string.local_text_title),
        onDismissRequest = close,
    ) {
        val snapshot = state
        CardGroup {
            content {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(MusePaddings.cardInner),
                    verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                ) {
                    Ui106ProviderSectionTitle(store.DISPLAY_NAME)
                    Text(
                        stringResource(R.string.local_text_capability),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    val verifying = snapshot is LocalTextModelStatus.Downloading && snapshot.verifying
                    val feedback = rememberSettingsFeedback(snapshot::class to verifying)
                    val activeFeedback = Modifier.settingsFeedback(feedback, MaterialTheme.colorScheme.primary)
                    val failureFeedback = Modifier.settingsFeedback(feedback, MaterialTheme.colorScheme.error)
                    when (snapshot) {
                        LocalTextModelStatus.Checking -> {
                            SettingsProgressStatus(stringResource(R.string.local_text_checking), activeFeedback)
                        }
                        is LocalTextModelStatus.Ready -> Ui106ProviderReadout(
                            stringResource(R.string.local_text_storage, Formatter.formatShortFileSize(context, snapshot.bytes)),
                            MuseIcons.check,
                            modifier = activeFeedback,
                        )
                        LocalTextModelStatus.PreparingDownload -> {
                            SettingsProgressStatus(stringResource(R.string.local_text_preparing_download), activeFeedback)
                            PauseModelDownload(store::pause)
                        }
                        is LocalTextModelStatus.Downloading -> {
                            if (verifying) {
                                SettingsProgressStatus(
                                    stringResource(
                                        R.string.local_text_verifying,
                                        Formatter.formatShortFileSize(context, snapshot.bytes),
                                        Formatter.formatShortFileSize(context, store.TOTAL_BYTES),
                                    ),
                                    activeFeedback,
                                )
                            } else {
                                Ui106ProviderReadout(
                                    stringResource(
                                        R.string.local_text_progress,
                                        Formatter.formatShortFileSize(context, snapshot.bytes),
                                        Formatter.formatShortFileSize(context, store.TOTAL_BYTES),
                                    ),
                                    MuseIcons.activity,
                                    modifier = activeFeedback,
                                    announceChanges = false,
                                )
                                SettingsDownloadProgress((snapshot.bytes.toDouble() / store.TOTAL_BYTES).toFloat())
                            }
                            PauseModelDownload(store::pause)
                        }
                        LocalTextModelStatus.Pausing -> {
                            SettingsProgressStatus(stringResource(R.string.local_text_pausing), activeFeedback)
                        }
                        LocalTextModelStatus.Removing -> {
                            SettingsProgressStatus(stringResource(R.string.local_text_removing), activeFeedback)
                        }
                        is LocalTextModelStatus.NeedsSpace -> {
                            Ui106ProviderReadout(
                                stringResource(R.string.local_text_space, Formatter.formatShortFileSize(context, snapshot.bytes)),
                                MuseIcons.activity,
                                modifier = failureFeedback,
                                color = MaterialTheme.colorScheme.error,
                            )
                            LocalTextDownloadActions(
                                savedBytes = snapshot.savedBytes,
                                removing = removing,
                                download = { download(snapshot.savedBytes) },
                                remove = { showRemove = true },
                            )
                        }
                        is LocalTextModelStatus.Failed -> {
                            Ui106ProviderReadout(
                                stringResource(R.string.local_text_download_failed),
                                MuseIcons.activity,
                                modifier = failureFeedback,
                                color = MaterialTheme.colorScheme.error,
                            )
                            LocalTextDownloadActions(
                                savedBytes = snapshot.savedBytes,
                                removing = removing,
                                download = { download(snapshot.savedBytes) },
                                remove = { showRemove = true },
                            )
                        }
                        is LocalTextModelStatus.Missing ->
                            LocalTextDownloadActions(
                                savedBytes = snapshot.savedBytes,
                                removing = removing,
                                download = { download(snapshot.savedBytes) },
                                remove = { showRemove = true },
                            )
                    }
                }
            }
        }

        error?.let {
            Text(
                stringResource(it),
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
        if (snapshot is LocalTextModelStatus.Ready) {
            if (nnapiSupported == true) {
                Column(Modifier.selectableGroup()) {
                    LocalTextBackend.entries.forEach { option ->
                        val label = if (option == LocalTextBackend.CPU) R.string.local_text_cpu else R.string.local_text_nnapi
                        AppearanceChoiceRow(stringResource(label), selected = backend == option, enabled = !working && !removing) {
                            backend = option
                        }
                    }
                }
            } else if (nnapiSupported == false) {
                Text(stringResource(R.string.local_text_cpu_available))
            }
            MuseTextField(
                value = prompt,
                onValueChange = { prompt = it.take(LocalTextInference.MAX_PROMPT_CHARS) },
                label = { Text(stringResource(R.string.local_text_prompt)) },
                modifier = Modifier.fillMaxWidth(),
                enabled = !working && !removing,
                minLines = 2,
                maxLines = 6,
            )
            if (working) {
                val label = when {
                    stopped -> R.string.local_text_stopping
                    reply.isEmpty() -> R.string.local_text_preparing
                    else -> R.string.local_text_generating
                }
                Ui106ProviderReadout(stringResource(label), MuseIcons.activity)
                MuseCapsuleButton(
                    text = stringResource(R.string.local_text_stop),
                    onClick = {
                        stopped = true
                        generationJob?.cancel()
                    },
                    enabled = !stopped,
                    variant = IosCapsuleButtonVariant.Secondary,
                    size = MuseButtonSize.Compact,
                    fillWidth = false,
                    labelMaxLines = 3,
                )
            } else {
                if (stopped) Ui106ProviderReadout(stringResource(R.string.local_text_stopped), MuseIcons.activity)
                if (error == R.string.local_text_nnapi_failed) {
                    lastRequest?.let { request ->
                        MuseCapsuleButton(
                            text = stringResource(R.string.local_text_retry_cpu),
                            onClick = {
                                dismissKeyboard()
                                backend = LocalTextBackend.CPU
                                generate(request.copy(backend = LocalTextBackend.CPU))
                            },
                            enabled = !removing,
                            variant = IosCapsuleButtonVariant.Secondary,
                            size = MuseButtonSize.Compact,
                            fillWidth = false,
                            labelMaxLines = 3,
                        )
                    }
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                    verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                ) {
                    MuseCapsuleButton(
                        text = stringResource(R.string.local_text_generate),
                        onClick = {
                            dismissKeyboard()
                            generate(benchmark = false)
                        },
                        enabled = prompt.isNotBlank() && !removing,
                        size = MuseButtonSize.Compact,
                        fillWidth = false,
                        labelMaxLines = 3,
                    )
                    MuseCapsuleButton(
                        text = stringResource(R.string.local_text_benchmark),
                        onClick = {
                            dismissKeyboard()
                            generate(benchmark = true)
                        },
                        enabled = !removing,
                        variant = IosCapsuleButtonVariant.Text,
                        size = MuseButtonSize.Compact,
                        fillWidth = false,
                        labelMaxLines = 3,
                    )
                }
            }
            if (showingBenchmark) {
                Text(LocalTextInference.BENCHMARK_PROMPT, style = MaterialTheme.typography.labelMedium)
            }
            if (reply.isNotBlank()) {
                SelectionContainer { Text(reply, style = MaterialTheme.typography.bodyLarge) }
            }
            timings?.let { result ->
                measuredBackend?.let { LocalTextTimingReadout(it, result) }
            }
            MuseCapsuleButton(
                text = stringResource(R.string.local_text_remove),
                onClick = { showRemove = true },
                enabled = !working && !removing,
                variant = IosCapsuleButtonVariant.Text,
                size = MuseButtonSize.Compact,
                fillWidth = false,
                labelMaxLines = 3,
                destructive = true,
            )
        }
    }

    if (showMetered) {
        MuseDialog(
            title = stringResource(R.string.local_text_download_confirm),
            onDismissRequest = { showMetered = false },
            content = {
                Text(
                    stringResource(
                        R.string.local_text_metered,
                        Formatter.formatShortFileSize(context, store.TOTAL_BYTES),
                    ),
                )
            },
            confirmText = stringResource(R.string.local_text_download_confirm),
            onConfirm = {
                showMetered = false
                store.start(context)
            },
        )
    }
    if (showRemove) {
        ConfirmDeleteDialog(
            title = stringResource(R.string.local_text_remove),
            itemName = store.DISPLAY_NAME,
            confirmText = stringResource(R.string.local_text_remove),
            onDismiss = { showRemove = false },
            onConfirm = {
                showRemove = false
                removing = true
                error = null
                scope.launch {
                    try {
                        resultOf { store.remove(context) }
                            .onSuccess {
                                timings = null
                                reply = ""
                                showingBenchmark = false
                                stopped = false
                                lastRequest = null
                            }
                            .onError { _, failure ->
                                Logger.w("LocalTextModel", "Could not remove model (${failure?.javaClass?.simpleName})")
                                error = R.string.local_text_remove_failed
                            }
                    } finally {
                        removing = false
                    }
                }
            },
        )
    }
}

@Composable
private fun PauseModelDownload(onPause: () -> Unit) {
    MuseCapsuleButton(
        text = stringResource(R.string.local_text_pause_download),
        onClick = onPause,
        variant = IosCapsuleButtonVariant.Secondary,
        size = MuseButtonSize.Compact,
        fillWidth = false,
        labelMaxLines = 3,
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LocalTextDownloadActions(savedBytes: Long, removing: Boolean, download: () -> Unit, remove: () -> Unit) {
    val context = LocalContext.current
    if (savedBytes > 0L) {
        Ui106ProviderReadout(
            stringResource(R.string.local_text_storage, Formatter.formatShortFileSize(context, savedBytes)),
            MuseIcons.atom,
        )
    }
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
        verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
    ) {
        MuseCapsuleButton(
            text = stringResource(
                if (savedBytes > 0L) R.string.local_text_resume else R.string.local_text_download,
                Formatter.formatShortFileSize(context, LocalTextModelStore.TOTAL_BYTES),
            ),
            onClick = download,
            enabled = !removing,
            size = MuseButtonSize.Compact,
            fillWidth = false,
            labelMaxLines = 3,
        )
        if (savedBytes > 0L) {
            MuseCapsuleButton(
                text = stringResource(R.string.local_text_remove),
                onClick = remove,
                enabled = !removing,
                variant = IosCapsuleButtonVariant.Text,
                destructive = true,
                size = MuseButtonSize.Compact,
                fillWidth = false,
                labelMaxLines = 3,
            )
        }
    }
}

@Composable
private fun LocalTextTimingReadout(backend: LocalTextBackend, timings: LocalTextTimings) {
    val name = stringResource(if (backend == LocalTextBackend.CPU) R.string.local_text_cpu else R.string.local_text_nnapi)
    Text(stringResource(R.string.local_text_model_load, name, timings.modelLoadMs))
    timings.firstTokenMs?.let { Text(stringResource(R.string.local_text_first_token, it)) }
    timings.tokensPerSecond?.let { Text(stringResource(R.string.local_text_speed, it)) }
    if (timings.outputTokens == 0) Text(stringResource(R.string.local_text_no_reply))
    if (timings.reachedLimit) Text(stringResource(R.string.local_text_reply_limit, timings.outputTokens))
}
