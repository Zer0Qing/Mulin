package io.zer0.muse.ui.workspace

import android.text.format.DateUtils
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.quicktask.QuickTaskActivity
import io.zer0.muse.quicktask.QuickTaskAudioReference
import io.zer0.muse.quicktask.QuickTaskInboxFull
import io.zer0.muse.quicktask.QuickTaskInboxMaterial
import io.zer0.muse.quicktask.QuickTaskInput
import io.zer0.muse.quicktask.QuickTaskStore
import io.zer0.muse.ui.artifact.copyArtifactText
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.workspace.WorkspaceAudioReading
import io.zer0.muse.workspace.WorkspaceAudioSource
import io.zer0.muse.workspace.WorkspaceAudioStore
import io.zer0.muse.workspace.WorkspaceAudioStore.ChapterChange
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

@Composable
internal fun WorkspaceAudioActions(
    fileName: String,
    source: WorkspaceAudioSource,
    capturePosition: () -> Long,
    generation: Long,
    reading: WorkspaceAudioReading,
    onShowChapters: (Long) -> Unit,
    onOpeningInbox: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val inbox = remember(context.applicationContext) { QuickTaskStore(context.applicationContext) }
    var saving by remember(source.identity) { mutableStateOf(false) }
    var error by remember(source.identity) { mutableStateOf<Int?>(null) }
    Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MuseCapsuleButton(
                text = stringResource(R.string.workspace_audio_chapters),
                onClick = { onShowChapters(capturePosition()) },
                variant = IosCapsuleButtonVariant.Secondary,
                modifier = Modifier.weight(1f),
            )
            MuseTactileButton(
                icon = MuseIcons.copy,
                contentDescription = stringResource(R.string.workspace_audio_copy_time),
                onClick = {
                    val positionMs = capturePosition()
                    val time = DateUtils.formatElapsedTime(positionMs / 1000)
                    val chapter = reading.chapters.lastOrNull { it.timeMs <= positionMs }
                    copyArtifactText(context, "$fileName · $time" + chapter?.title?.let { "\n$it" }.orEmpty())
                },
            )
        }
        MuseCapsuleButton(
            text = stringResource(R.string.quick_task_inbox_save),
            variant = IosCapsuleButtonVariant.Text,
            loading = saving,
            enabled = !saving,
            onClick = {
                if (saving) return@MuseCapsuleButton
                val positionMs = capturePosition()
                val chapter = reading.chapters.lastOrNull { it.timeMs <= positionMs }
                val title = listOfNotNull(fileName, chapter?.title).joinToString("\n")
                val reference = QuickTaskAudioReference(
                    source.path,
                    source.identity,
                    (positionMs / 1000) * 1000,
                    fromChat = source.sessionId != null,
                )
                saving = true
                error = null
                scope.launch(Dispatchers.Main.immediate) {
                    try {
                        resultOf {
                            val record = checkNotNull(
                                QuickTaskInboxMaterial.capture(
                                    QuickTaskInput.Content(title, 0, fromFile = true),
                                    System.currentTimeMillis(),
                                    chatSessionId = source.sessionId,
                                    audio = reference,
                                ),
                            )
                            inbox.saveMaterial(record, generation)
                            record.id
                        }.onSuccess { materialId ->
                            resultOf {
                                onOpeningInbox()
                                QuickTaskActivity.openInbox(context, materialId)
                            }.onError { _, failure ->
                                Logger.w("WorkspaceAudio", "Could not open the inbox for the saved audio reference", failure)
                                error = R.string.workspace_audio_inbox_open_failed
                            }
                        }.onError { _, failure ->
                            Logger.w("WorkspaceAudio", "Could not save audio reference", failure)
                            error = if (failure is QuickTaskInboxFull) {
                                R.string.quick_task_inbox_full
                            } else {
                                R.string.workspace_audio_inbox_save_failed
                            }
                        }
                    } finally {
                        saving = false
                    }
                }
            },
        )
        error?.let {
            val message = if (it == R.string.workspace_audio_inbox_open_failed) {
                stringResource(it, stringResource(R.string.quick_task_title))
            } else {
                stringResource(it)
            }
            Text(message, color = MaterialTheme.colorScheme.error)
        }
    }
}

@Composable
internal fun WorkspaceAudioChapterDialog(
    store: WorkspaceAudioStore,
    source: WorkspaceAudioSource,
    reading: WorkspaceAudioReading,
    positionMs: Long,
    durationMs: Long,
    generation: Long,
    onPlayFrom: (Long) -> Unit,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val currentTime = (positionMs.coerceIn(0L, (durationMs - 1L).coerceAtLeast(0L)) / 1000) * 1000
    val chapters = reading.chapters.filter { it.timeMs in 0 until durationMs }
    val currentChapter = chapters.firstOrNull { it.timeMs == currentTime }
    val atLimit = reading.chapters.size >= WorkspaceAudioReading.CHAPTER_LIMIT && currentChapter == null
    var editTime by rememberSaveable(source.identity) { mutableStateOf<Long?>(null) }
    var expectedTitle by rememberSaveable(source.identity) { mutableStateOf<String?>(null) }
    var name by rememberSaveable(source.identity) { mutableStateOf("") }
    var confirmingDeletion by rememberSaveable(source.identity) { mutableStateOf(false) }
    var busy by remember(source.identity) { mutableStateOf(false) }
    var error by remember(source.identity) { mutableStateOf<Int?>(null) }
    var notice by remember(source.identity) { mutableStateOf<ChapterChange?>(null) }
    val hide = { if (!busy) onDismiss() }
    val editing = editTime

    fun beginEdit(time: Long, title: String?) {
        editTime = time
        expectedTitle = title
        name = title.orEmpty()
        confirmingDeletion = false
        error = null
        notice = null
    }

    fun persist(time: Long, title: String?) {
        if (busy) return
        val previous = expectedTitle
        busy = true
        error = null
        scope.launch {
            try {
                resultOf { store.changeChapter(source.identity, time, previous, title, generation) }
                    .onSuccess { result ->
                        notice = result
                        editTime = null
                        confirmingDeletion = false
                    }
                    .onError { _, failure ->
                        Logger.w("WorkspaceAudio", "Could not change audio chapter", failure)
                        error = R.string.workspace_audio_chapter_write_failed
                    }
            } finally {
                busy = false
            }
        }
    }

    MuseDialog(
        title = stringResource(R.string.workspace_audio_chapters),
        onDismissRequest = hide,
        onDismiss = hide,
        dismissText = stringResource(R.string.common_close),
        content = {
            Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                if (notice == ChapterChange.CHANGED) {
                    Text(stringResource(R.string.workspace_audio_chapter_changed), color = MaterialTheme.colorScheme.error)
                }
                if (atLimit || notice == ChapterChange.LIMIT_REACHED) {
                    Text(
                        stringResource(R.string.workspace_audio_chapter_limit, WorkspaceAudioReading.CHAPTER_LIMIT),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                if (chapters.isEmpty()) Text(stringResource(R.string.workspace_audio_no_chapters))
                for (chapter in chapters) {
                    Row(horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
                        MuseCapsuleButton(
                            text = stringResource(
                                R.string.workspace_audio_chapter_row,
                                DateUtils.formatElapsedTime(chapter.timeMs / 1000),
                                chapter.title,
                            ),
                            modifier = Modifier.weight(1f),
                            variant = IosCapsuleButtonVariant.Secondary,
                            enabled = !busy,
                            onClick = { onPlayFrom(chapter.timeMs) },
                        )
                        MuseTactileButton(
                            icon = MuseIcons.edit,
                            contentDescription = stringResource(R.string.workspace_audio_edit_chapter, chapter.title),
                            enabled = !busy,
                            onClick = { beginEdit(chapter.timeMs, chapter.title) },
                        )
                    }
                }
            }
        },
        confirmText = stringResource(
            if (currentChapter == null) R.string.workspace_audio_add_chapter else R.string.workspace_audio_edit_current_chapter,
            DateUtils.formatElapsedTime(currentTime / 1000),
        ),
        confirmEnabled = !busy && durationMs > 0L && !atLimit,
        onConfirm = { beginEdit(currentTime, currentChapter?.title) },
    )
    val chapterTitle = expectedTitle
    if (editing != null && confirmingDeletion && chapterTitle != null) {
        MuseDialog(
            title = stringResource(R.string.workspace_audio_remove_chapter),
            onDismissRequest = {
                if (!busy) {
                    confirmingDeletion = false
                    error = null
                }
            },
            content = {
                Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
                    Text(stringResource(R.string.common_confirm_delete_message, chapterTitle))
                    error?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmText = stringResource(R.string.common_delete),
            confirmEnabled = !busy,
            onConfirm = { persist(editing, null) },
            destructive = true,
        )
    } else if (editing != null) {
        MuseDialog(
            title = stringResource(
                R.string.workspace_audio_chapter_at,
                DateUtils.formatElapsedTime(editing / 1000),
            ),
            onDismissRequest = { if (!busy) editTime = null },
            content = {
                Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
                    MuseTextField(
                        value = name,
                        onValueChange = { name = it.take(WorkspaceAudioReading.CHAPTER_TITLE_LIMIT) },
                        label = { Text(stringResource(R.string.workspace_audio_chapter_name)) },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        enabled = !busy,
                    )
                    if (chapterTitle != null) {
                        MuseCapsuleButton(
                            text = stringResource(R.string.workspace_audio_remove_chapter),
                            variant = IosCapsuleButtonVariant.Text,
                            enabled = !busy,
                            onClick = {
                                error = null
                                confirmingDeletion = true
                            },
                        )
                    }
                    error?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmText = stringResource(R.string.common_save),
            confirmEnabled = !busy && name.isNotBlank(),
            onConfirm = { persist(editing, name) },
        )
    }
}
