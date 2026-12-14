package io.zer0.muse.ui.workspace

import android.text.format.DateUtils
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.common.AppJson
import io.zer0.common.Hashing
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.asr.local.LocalModelStoreBridge
import io.zer0.muse.asr.local.OfflineRecordingTranscriber
import io.zer0.muse.asr.local.RecordingSpeakerResource
import io.zer0.muse.asr.local.RecordingTranscript
import io.zer0.muse.asr.local.RecordingTranscriptLine
import io.zer0.muse.asr.local.RecordingTranscriptStore
import io.zer0.muse.asr.local.RecordingTranscriptStore.Entry
import io.zer0.muse.asr.local.RecordingTranscriptionEvent
import io.zer0.muse.ui.artifact.copyArtifactText
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseSwitch
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.navigation.MuseTopBar
import io.zer0.muse.ui.common.surface.MuseDialogWindowEffect
import io.zer0.muse.ui.settings.LocalModelDownloadCard
import io.zer0.muse.ui.settings.RecordingSpeakerResourceCard
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.workspace.WorkspaceAudioSource
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

@Composable
internal fun WorkspaceAudioTranscriptDialog(
    source: WorkspaceAudioSource,
    generation: Long,
    onPlayFrom: ((Long) -> Unit)?,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val store = remember(context) { RecordingTranscriptStore(context) }
    val ready by LocalModelStoreBridge.readyFlow.collectAsStateWithLifecycle()
    val speakerStatus by RecordingSpeakerResource.status.collectAsStateWithLifecycle()
    val speakersAvailable = speakerStatus.ready && speakerStatus.operation != RecordingSpeakerResource.Operation.Removing
    var entry by remember(source.identity) { mutableStateOf<Entry?>(null) }
    var readAttempt by remember(source.identity) { mutableStateOf(0) }
    var progress by remember(source.identity) { mutableStateOf<RecordingTranscriptionEvent.Progress?>(null) }
    var job by remember(source.identity) { mutableStateOf<Job?>(null) }
    var reading by remember(source.identity) { mutableStateOf(true) }
    var saving by remember(source.identity) { mutableStateOf(false) }
    var error by remember(source.identity) { mutableStateOf<Int?>(null) }
    var distinguishSpeakers by rememberSaveable(source.identity) { mutableStateOf(true) }
    var editIndex by rememberSaveable(source.identity) { mutableStateOf<Int?>(null) }
    var editLineKey by rememberSaveable(source.identity) { mutableStateOf<String?>(null) }
    var speaker by rememberSaveable(source.identity) { mutableStateOf("") }
    var confirmRemove by remember(source.identity) { mutableStateOf(false) }

    LaunchedEffect(store, source.identity, readAttempt) {
        reading = true
        error = null
        resultOf { store.read(source.identity) }
            .onSuccess { entry = it }
            .onError { _, failure ->
                Logger.w("RecordingTranscript", "Could not read saved transcript", failure)
                error = R.string.recording_transcript_read_failed
            }
        reading = false
    }
    LaunchedEffect(context) { LocalModelStoreBridge.refresh() }
    LaunchedEffect(context) { RecordingSpeakerResource.refresh(context) }

    suspend fun persist(expected: Entry, replacement: RecordingTranscript?) {
        if (store.replace(source.identity, expected, replacement, generation)) {
            entry = if (replacement == null) Entry.Missing else Entry.Saved(replacement)
        } else {
            entry = store.read(source.identity)
            error = R.string.recording_transcript_changed
        }
    }

    fun edit(expected: Entry, replacement: RecordingTranscript?) {
        if (saving) return
        saving = true
        error = null
        scope.launch {
            try {
                resultOf { persist(expected, replacement) }
                    .onSuccess {
                        editIndex = null
                        confirmRemove = false
                    }
                    .onError { _, failure ->
                        Logger.w("RecordingTranscript", "Could not change saved transcript", failure)
                        error = if (replacement == null) {
                            R.string.recording_transcript_remove_failed
                        } else {
                            R.string.recording_transcript_save_failed
                        }
                    }
            } finally {
                saving = false
            }
        }
    }

    fun start() {
        if (job != null || entry != Entry.Missing) return
        error = null
        progress = null
        job = scope.launch {
            try {
                resultOf {
                    OfflineRecordingTranscriber.transcribe(context, source.uri, speakersAvailable && distinguishSpeakers).collect { event ->
                        when (event) {
                            is RecordingTranscriptionEvent.Progress -> progress = event
                            is RecordingTranscriptionEvent.Finished -> {
                                saving = true
                                try {
                                    resultOf { persist(Entry.Missing, event.transcript) }
                                        .onSuccess {
                                            if (error == null && event.speakerAnalysisFailed) {
                                                error = R.string.recording_speaker_analysis_failed
                                            }
                                        }
                                        .onError { _, failure ->
                                            Logger.w("RecordingTranscript", "Could not save transcript (${failure?.javaClass?.simpleName})")
                                            error = R.string.recording_transcript_save_failed
                                        }
                                } finally {
                                    saving = false
                                }
                            }
                        }
                    }
                }.onError { _, failure ->
                    Logger.w("RecordingTranscript", "Offline transcription failed (${failure?.javaClass?.simpleName})")
                    error = R.string.recording_transcript_failed
                    LocalModelStoreBridge.refresh()
                }
            } finally {
                progress = null
                job = null
            }
        }
    }

    val close = {
        if (!saving) {
            job?.cancel()
            onDismiss()
        }
    }
    val stored = entry
    val current = (stored as? Entry.Saved)?.transcript
    val removable = stored?.takeUnless { it == Entry.Missing }
    val pending = job != null

    Dialog(
        onDismissRequest = close,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        MuseDialogWindowEffect(forceFullScreen = true)
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.navigationBarsPadding()) {
                MuseTopBar(title = stringResource(R.string.recording_transcript_title), onBack = close)
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(MuseSpacing.lg),
                    verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                ) {
                    error?.let { message ->
                        item { Text(stringResource(message), color = MaterialTheme.colorScheme.error) }
                    }
                    when {
                        reading -> item { Text(stringResource(R.string.recording_transcript_reading)) }
                        pending -> item {
                            val count = progress
                            val position = count?.processedMs?.let { DateUtils.formatElapsedTime(it / 1000L) }
                            val duration = count?.durationMs?.let { DateUtils.formatElapsedTime(it / 1000L) }
                            Text(
                                when {
                                    saving -> stringResource(R.string.groupchat_saving)
                                    position == null -> stringResource(R.string.recording_transcript_preparing)
                                    duration != null -> stringResource(R.string.recording_transcript_progress, position, duration)
                                    else -> stringResource(R.string.recording_transcript_elapsed, position)
                                },
                            )
                            MuseCapsuleButton(
                                text = stringResource(R.string.recording_transcript_stop),
                                onClick = { if (!saving) job?.cancel() },
                                enabled = !saving,
                                variant = IosCapsuleButtonVariant.Secondary,
                            )
                        }
                        stored == null -> item {
                            MuseCapsuleButton(
                                text = stringResource(R.string.common_retry),
                                onClick = {
                                    reading = true
                                    readAttempt++
                                },
                                variant = IosCapsuleButtonVariant.Secondary,
                            )
                        }
                        stored == Entry.Damaged -> item {
                            Text(stringResource(R.string.recording_transcript_damaged), style = MaterialTheme.typography.bodyMedium)
                        }
                        current != null -> {
                            if (current.lines.isEmpty()) item { Text(stringResource(R.string.recording_transcript_no_speech)) }
                            itemsIndexed(current.lines, key = { index, _ -> index }) { index, line ->
                                TranscriptLine(
                                    line = line,
                                    onPlayFrom = onPlayFrom?.let { play -> { play(line.startMs) } },
                                    onCopy = { copyArtifactText(context, line.text) },
                                    onEditSpeaker = {
                                        if (!saving) {
                                            error = null
                                            speaker = line.speaker.orEmpty()
                                            editLineKey = line.editKey()
                                            editIndex = index
                                        }
                                    },
                                )
                            }
                        }
                        !ready -> item { LocalModelDownloadCard() }
                        else -> item {
                            if (speakersAvailable) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        stringResource(R.string.recording_speaker_toggle),
                                        Modifier.weight(1f),
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    MuseSwitch(
                                        contentDescription = stringResource(
                                            R.string.recording_speaker_toggle,
                                        ),
                                        checked = distinguishSpeakers,
                                        onCheckedChange = {
                                            distinguishSpeakers = it
                                        },
                                    )
                                }
                            }
                            MuseCapsuleButton(
                                text = stringResource(R.string.recording_transcript_start),
                                onClick = ::start,
                            )
                            if (!speakersAvailable) RecordingSpeakerResourceCard()
                        }
                    }
                    if (removable != null && !pending && !reading) {
                        item {
                            MuseCapsuleButton(
                                text = stringResource(R.string.recording_transcript_remove),
                                onClick = {
                                    error = null
                                    confirmRemove = true
                                },
                                enabled = !saving,
                                variant = IosCapsuleButtonVariant.Text,
                            )
                        }
                    }
                }
            }
        }
    }

    val index = editIndex?.takeIf {
        val line = current?.lines?.getOrNull(it)
        line != null && line.editKey() == editLineKey
    }
    LaunchedEffect(reading, editIndex, index) {
        if (!reading && editIndex != null && index == null) {
            editIndex = null
            if (current != null) error = R.string.recording_transcript_changed
        }
    }
    if (index != null && stored is Entry.Saved) {
        MuseDialog(
            title = stringResource(R.string.recording_transcript_speaker),
            content = {
                Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
                    MuseTextField(
                        value = speaker,
                        label = { Text(stringResource(R.string.recording_transcript_speaker_name)) },
                        onValueChange = { speaker = it.take(RecordingTranscript.SPEAKER_LABEL_LIMIT) },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        enabled = !saving,
                    )
                    error?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmText = stringResource(R.string.common_save),
            confirmEnabled = !saving,
            onConfirm = { edit(stored, stored.transcript.withSpeaker(index, speaker)) },
            onDismissRequest = { if (!saving) editIndex = null },
        )
    }
    if (confirmRemove && removable != null) {
        MuseDialog(
            title = stringResource(R.string.recording_transcript_remove_title),
            content = {
                Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
                    Text(stringResource(R.string.recording_transcript_remove_detail))
                    error?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmText = stringResource(R.string.common_delete),
            confirmEnabled = !saving,
            onConfirm = { edit(removable, null) },
            onDismissRequest = { if (!saving) confirmRemove = false },
            destructive = true,
        )
    }
}

private fun RecordingTranscriptLine.editKey(): String =
    Hashing.sha256Hex(AppJson.encodeToString(RecordingTranscriptLine.serializer(), this))

@Composable
private fun TranscriptLine(line: RecordingTranscriptLine, onPlayFrom: (() -> Unit)?, onCopy: () -> Unit, onEditSpeaker: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = MuseShapes.medium) {
        Column(
            Modifier.fillMaxWidth().padding(MusePaddings.cardInner),
            verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
        ) {
            val time = DateUtils.formatElapsedTime(line.startMs / 1000L)
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (onPlayFrom != null) {
                    MuseCapsuleButton(
                        text = stringResource(R.string.recording_transcript_play_from, time),
                        onClick = onPlayFrom,
                        modifier = Modifier.weight(1f),
                        variant = IosCapsuleButtonVariant.Text,
                    )
                } else {
                    Text(time, style = MaterialTheme.typography.labelMedium, modifier = Modifier.weight(1f))
                }
                MuseTactileButton(
                    icon = MuseIcons.edit,
                    contentDescription = stringResource(R.string.recording_transcript_speaker),
                    onClick = onEditSpeaker,
                )
                MuseTactileButton(
                    icon = MuseIcons.copy,
                    contentDescription = stringResource(R.string.common_copy),
                    onClick = onCopy,
                )
            }
            val speaker = line.speaker ?: line.speakerGroup?.let { stringResource(R.string.recording_speaker_group, it) }
            speaker?.let { Text(it, style = MaterialTheme.typography.labelMedium) }
            Text(line.text, style = MaterialTheme.typography.bodyMedium)
        }
    }
}
