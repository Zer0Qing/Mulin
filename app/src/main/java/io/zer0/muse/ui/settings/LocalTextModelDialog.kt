package io.zer0.muse.ui.settings

import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.ui.res.stringResource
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
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.form.MuseSelectionSheet
import io.zer0.muse.ui.common.settings.ConfirmDeleteDialog
import io.zer0.muse.ui.common.state.MuseIndeterminateProgressBar
import io.zer0.muse.ui.common.state.MuseProgressBar
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class LocalTextRequest(val prompt: String, val backend: LocalTextBackend, val benchmark: Boolean)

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

    val close = {
        generationJob?.cancel()
        onDismiss()
    }

    MuseSelectionSheet(
        title = stringResource(R.string.local_text_title),
        onDismissRequest = close,
    ) {
        Text(store.DISPLAY_NAME, style = MaterialTheme.typography.titleLarge)
        Text(stringResource(R.string.local_text_capability), style = MaterialTheme.typography.bodyMedium)
        error?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }

        when (val snapshot = state) {
            LocalTextModelStatus.Checking -> Text(stringResource(R.string.local_text_checking))
            is LocalTextModelStatus.Ready -> {
                Text(
                    stringResource(R.string.local_text_storage, Formatter.formatShortFileSize(context, snapshot.bytes)),
                )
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
                    Text(stringResource(label))
                    MuseCapsuleButton(
                        text = stringResource(R.string.local_text_stop),
                        onClick = {
                            stopped = true
                            generationJob?.cancel()
                        },
                        enabled = !stopped,
                        variant = IosCapsuleButtonVariant.Secondary,
                    )
                } else {
                    if (stopped) Text(stringResource(R.string.local_text_stopped))
                    if (error == R.string.local_text_nnapi_failed) {
                        lastRequest?.let { request ->
                            MuseCapsuleButton(
                                text = stringResource(R.string.local_text_retry_cpu),
                                onClick = {
                                    backend = LocalTextBackend.CPU
                                    generate(request.copy(backend = LocalTextBackend.CPU))
                                },
                                enabled = !removing,
                                variant = IosCapsuleButtonVariant.Secondary,
                            )
                        }
                    }
                    MuseCapsuleButton(
                        text = stringResource(R.string.local_text_generate),
                        onClick = { generate(benchmark = false) },
                        enabled = prompt.isNotBlank() && !removing,
                    )
                    MuseCapsuleButton(
                        text = stringResource(R.string.local_text_benchmark),
                        onClick = { generate(benchmark = true) },
                        enabled = !removing,
                        variant = IosCapsuleButtonVariant.Secondary,
                    )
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
                )
            }
            LocalTextModelStatus.PreparingDownload -> {
                Text(stringResource(R.string.local_text_preparing_download))
                MuseIndeterminateProgressBar()
                PauseModelDownload(store::pause)
            }
            is LocalTextModelStatus.Downloading -> {
                Text(
                    stringResource(
                        if (snapshot.verifying) R.string.local_text_verifying else R.string.local_text_progress,
                        Formatter.formatShortFileSize(context, snapshot.bytes),
                        Formatter.formatShortFileSize(context, store.TOTAL_BYTES),
                    ),
                )
                if (snapshot.verifying) MuseIndeterminateProgressBar()
                else MuseProgressBar((snapshot.bytes.toDouble() / store.TOTAL_BYTES).toFloat())
                PauseModelDownload(store::pause)
            }
            LocalTextModelStatus.Pausing -> {
                Text(stringResource(R.string.local_text_pausing))
                MuseIndeterminateProgressBar()
            }
            LocalTextModelStatus.Removing -> {
                Text(stringResource(R.string.local_text_removing))
                MuseIndeterminateProgressBar()
            }
            is LocalTextModelStatus.NeedsSpace -> {
                Text(
                    stringResource(R.string.local_text_space, Formatter.formatShortFileSize(context, snapshot.bytes)),
                    color = MaterialTheme.colorScheme.error,
                )
                LocalTextDownloadActions(snapshot.savedBytes, removing, { download(snapshot.savedBytes) }) { showRemove = true }
            }
            is LocalTextModelStatus.Failed -> {
                Text(stringResource(R.string.local_text_download_failed), color = MaterialTheme.colorScheme.error)
                LocalTextDownloadActions(snapshot.savedBytes, removing, { download(snapshot.savedBytes) }) { showRemove = true }
            }
            is LocalTextModelStatus.Missing ->
                LocalTextDownloadActions(snapshot.savedBytes, removing, { download(snapshot.savedBytes) }) { showRemove = true }
        }
    }

    if (showMetered) {
        MuseDialog(
            title = stringResource(R.string.local_text_download_confirm),
            onDismissRequest = { showMetered = false },
            content = {
                Text(stringResource(
                    R.string.local_text_metered,
                    Formatter.formatShortFileSize(context, store.TOTAL_BYTES),
                ))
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
    )
}

@Composable
private fun LocalTextDownloadActions(savedBytes: Long, removing: Boolean, download: () -> Unit, remove: () -> Unit) {
    val context = LocalContext.current
    if (savedBytes > 0L) Text(stringResource(R.string.local_text_storage, Formatter.formatShortFileSize(context, savedBytes)))
    MuseCapsuleButton(
        text = stringResource(
            if (savedBytes > 0L) R.string.local_text_resume else R.string.local_text_download,
            Formatter.formatShortFileSize(context, LocalTextModelStore.TOTAL_BYTES),
        ),
        onClick = download,
        enabled = !removing,
    )
    if (savedBytes > 0L) {
        MuseCapsuleButton(
            text = stringResource(R.string.local_text_remove),
            onClick = remove,
            enabled = !removing,
            variant = IosCapsuleButtonVariant.Text,
        )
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
