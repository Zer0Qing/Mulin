package io.zer0.muse.ui.artifact

import android.util.AtomicFile
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.artifact.ArtifactEntity
import io.zer0.muse.data.artifact.ArtifactRepository
import io.zer0.muse.data.artifact.PresentationDeck
import io.zer0.muse.data.artifact.PresentationFile
import io.zer0.muse.data.artifact.PresentationSlide
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.navigation.MuseTopBar
import io.zer0.muse.ui.common.surface.MuseDialogWindowEffect
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.compose.koinInject
import java.io.File
import java.io.IOException
import java.util.UUID

private class PresentationRecovery(private val directory: File, private val token: String) {
    private fun file(field: String): AtomicFile = AtomicFile(File(directory, "$token-$field"))

    fun <T> saver(field: String, encode: (T) -> String?, decode: (String) -> T?): Saver<T, String> = Saver(
        save = { value -> encode(value)?.let { save(field, it) } },
        restore = { value -> restore(field, value)?.let(decode) },
    )

    fun clear() {
        listOf("baseline", "draft", "export").forEach { file(it).delete() }
    }

    private fun save(field: String, content: String): String {
        if (content.length <= INLINE_CHAR_LIMIT) return "inline:$content"
        val target = file(field)
        try {
            val stream = target.startWrite()
            try {
                stream.write(content.toByteArray(Charsets.UTF_8))
                target.finishWrite(stream)
            } catch (failure: IOException) {
                target.failWrite(stream)
                throw failure
            }
        } catch (failure: IOException) {
            Logger.w("Presentation", "Could not save recovery state to disk", failure)
            return "inline:$content"
        }
        return "file"
    }

    private fun restore(field: String, value: String): String? {
        if (value != "file") return value.removePrefix("inline:")
        return try {
            file(field).readFully().toString(Charsets.UTF_8)
        } catch (failure: IOException) {
            Logger.w("Presentation", "Could not restore temporary presentation state", failure)
            null
        }
    }

    private companion object {
        // The draft, revision baseline and file picker snapshot share the Activity state budget.
        const val INLINE_CHAR_LIMIT = 16_384
    }
}

@Composable
internal fun ArtifactPresentationDialog(
    artifact: ArtifactEntity,
    onDismiss: () -> Unit,
    onOpenSource: (() -> Unit)?,
    onCreate: (suspend (PresentationDeck) -> ArtifactEntity?)? = null,
) {
    val original = remember(artifact.id, artifact.content, artifact.title) { artifact.readDeck() }
    if (original == null) {
        MuseDialog(
            title = stringResource(R.string.deck_title),
            onDismissRequest = onDismiss,
            content = { Text(stringResource(R.string.deck_unavailable)) },
            confirmText = stringResource(R.string.common_close),
            onConfirm = onDismiss,
        )
        return
    }

    val repository = koinInject<ArtifactRepository>()
    val flow = remember(repository, artifact.id) { repository.observeById(artifact.id) }
    val current by flow.collectAsStateWithLifecycle(initialValue = artifact.takeIf { onCreate == null })
    val context = LocalContext.current
    val coroutine = rememberCoroutineScope()
    val generation = remember(artifact.id) { ProcessWriteGate.generation }
    val recoveryToken = rememberSaveable(artifact.id) { UUID.randomUUID().toString() }
    val recovery = remember(recoveryToken) { PresentationRecovery(File(context.noBackupFilesDir, "presentation-recovery"), recoveryToken) }
    val baselineSaver = remember(recovery) { recovery.saver<String>("baseline", { it }, { it }) }
    val draftSaver = remember(recovery) { recovery.saver("draft", PresentationDeck::encode, PresentationDeck::decodeDraft) }
    val exportSaver = remember(recovery) { recovery.saver<String?>("export", { it }, { it }) }
    var expectedTitle by rememberSaveable(artifact.id) { mutableStateOf(artifact.title) }
    var expectedContent by rememberSaveable(artifact.id, stateSaver = baselineSaver) { mutableStateOf(artifact.content) }
    var draft by rememberSaveable(artifact.id, stateSaver = draftSaver) { mutableStateOf(original) }
    var index by rememberSaveable(artifact.id) { mutableIntStateOf(0) }
    var preview by rememberSaveable(artifact.id) { mutableStateOf(false) }
    var showOutline by rememberSaveable(artifact.id) { mutableStateOf(false) }
    var confirmReload by remember(artifact.id) { mutableStateOf(false) }
    var confirmClose by rememberSaveable(artifact.id) { mutableStateOf(false) }
    var pendingExport by rememberSaveable(artifact.id, stateSaver = exportSaver) { mutableStateOf<String?>(null) }
    var created by rememberSaveable(artifact.id) { mutableStateOf(false) }
    var busy by remember(artifact.id) { mutableStateOf(false) }
    var exportInterrupted by rememberSaveable(artifact.id) { mutableStateOf(false) }
    var message by remember(artifact.id) { mutableStateOf<Int?>(if (exportInterrupted) R.string.media_deck_incomplete else null) }
    androidx.compose.runtime.LaunchedEffect(artifact.id) { if (!busy) exportInterrupted = false }
    val openSource by rememberUpdatedState(onOpenSource)
    var checkingSource by remember { mutableStateOf(false) }
    var sourceUnavailable by remember { mutableStateOf(false) }
    val baseline = remember(expectedTitle, expectedContent) {
        artifact.copy(title = expectedTitle, content = expectedContent).readDeck()
    }
    val dirty = draft != baseline
    val fresh = onCreate != null && !created
    val remote = current
    val changed = !fresh && (remote == null || remote.title != expectedTitle || remote.content != expectedContent)
    val slideIndex = index.coerceIn(0, draft.slides.lastIndex)
    val slide = draft.slides[slideIndex]

    fun reload() {
        confirmReload = false
        val latest = remote ?: return
        draft = latest.readDeck() ?: return
        expectedTitle = latest.title
        expectedContent = latest.content
        index = 0
        message = null
    }

    fun dismissEditor() {
        recovery.clear()
        onDismiss()
    }

    fun close() {
        if (!busy && pendingExport == null) {
            if (dirty) confirmClose = true else dismissEditor()
        }
    }

    fun editSlide(next: PresentationSlide) {
        draft = draft.copy(slides = draft.slides.mapIndexed { position, item -> if (position == slideIndex) next else item })
        message = null
    }

    fun moveSlide(to: Int) {
        if (to !in draft.slides.indices) return
        val next = draft.slides.toMutableList()
        next.removeAt(slideIndex)
        next.add(to, slide)
        draft = draft.copy(slides = next)
        index = to
    }

    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(PresentationFile.MIME_TYPE)) { uri ->
        val file = pendingExport?.let { PresentationDeck.decode(it) }
        pendingExport = null
        if (uri != null && file == null) message = R.string.media_deck_incomplete
        if (uri != null && file != null) {
            busy = true
            message = null
            exportInterrupted = true
            coroutine.launch {
                try {
                    withContext(Dispatchers.IO) {
                        val bytes = PresentationFile.encode(file)
                        checkNotNull(context.contentResolver.openAssetFileDescriptor(uri, "wt")).use { target ->
                            target.createOutputStream().use { stream ->
                                stream.write(bytes)
                                stream.flush()
                                verifyPresentationSize(bytes.size, target.parcelFileDescriptor.statSize)
                            }
                        }
                    }
                    exportInterrupted = false
                    message = R.string.deck_exported
                } catch (cancelled: CancellationException) {
                    message = R.string.media_deck_incomplete
                    throw cancelled
                } catch (error: Exception) {
                    exportInterrupted = false
                    Logger.w("Presentation", "Could not export presentation (${error.javaClass.simpleName})")
                    message = R.string.media_deck_incomplete
                } finally {
                    busy = false
                }
            }
        }
    }

    Dialog(
        onDismissRequest = ::close,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        MuseDialogWindowEffect(forceFullScreen = true)
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.navigationBarsPadding().imePadding()) {
                MuseTopBar(
                    title = stringResource(if (fresh) R.string.deck_draft_title else R.string.deck_title),
                    onBack = ::close,
                    actions = {
                        if (onOpenSource != null && !fresh) {
                            DeckButton(R.string.deck_open_source, {
                                if (!checkingSource) {
                                    checkingSource = true
                                    coroutine.launch {
                                        try {
                                            resultOf { repository.hasLiveSource(artifact.sessionId, artifact.messageId) }
                                                .onSuccess { available ->
                                                    sourceUnavailable = !available
                                                    if (available) openSource?.invoke()
                                                }.onError { _, cause ->
                                                    Logger.w("Presentation", "Could not check source: " + cause?.javaClass?.simpleName)
                                                    sourceUnavailable = true
                                                }
                                        } finally {
                                            checkingSource = false
                                        }
                                    }
                                }
                            }, enabled = !dirty && !busy && !checkingSource)
                        }
                    },
                )
                if (sourceUnavailable) {
                    Text(
                        stringResource(R.string.deck_source_unavailable),
                        modifier = Modifier.padding(horizontal = MusePaddings.screen, vertical = MuseSpacing.xs),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                Column(
                    Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(MusePaddings.screen),
                    verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                ) {
                    MuseTextField(
                        value = draft.title,
                        onValueChange = {
                            draft = draft.copy(title = it.take(PresentationDeck.TITLE_LIMIT))
                            message = null
                        },
                        label = { Text(stringResource(R.string.deck_name)) },
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                    )
                    Text(
                        stringResource(R.string.deck_page, slideIndex + 1, draft.slides.size),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
                        DeckButton(R.string.deck_previous, { index = slideIndex - 1 }, slideIndex > 0 && !busy)
                        DeckButton(R.string.deck_next, { index = slideIndex + 1 }, slideIndex < draft.slides.lastIndex && !busy)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
                        DeckButton(R.string.deck_outline, { showOutline = true }, !busy)
                        DeckButton(if (preview) R.string.deck_edit else R.string.deck_preview, { preview = !preview }, !busy)
                    }
                    if (preview) {
                        Surface(shape = MuseShapes.medium, color = MaterialTheme.colorScheme.surfaceVariant) {
                            Column(
                                Modifier.fillMaxWidth().padding(MusePaddings.cardInner),
                                verticalArrangement = Arrangement.spacedBy(MuseSpacing.md),
                            ) {
                                Text(slide.title, style = MaterialTheme.typography.headlineSmall)
                                if (slide.body.isNotBlank()) Text(slide.body, style = MaterialTheme.typography.bodyLarge)
                            }
                        }
                    } else {
                        MuseTextField(
                            value = slide.title,
                            onValueChange = { editSlide(slide.copy(title = it.take(PresentationDeck.TITLE_LIMIT))) },
                            label = { Text(stringResource(R.string.deck_slide_title)) },
                            enabled = !busy,
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                        )
                        MuseTextField(
                            value = slide.body,
                            onValueChange = { editSlide(slide.copy(body = it.take(PresentationDeck.BODY_LIMIT))) },
                            label = { Text(stringResource(R.string.deck_slide_body)) },
                            enabled = !busy,
                            modifier = Modifier.fillMaxWidth(),
                            minLines = 4,
                            maxLines = 10,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
                            DeckButton(R.string.deck_move_earlier, { moveSlide(slideIndex - 1) }, slideIndex > 0 && !busy)
                            DeckButton(
                                R.string.deck_move_later,
                                { moveSlide(slideIndex + 1) },
                                slideIndex < draft.slides.lastIndex && !busy,
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
                            DeckButton(
                                R.string.deck_add_slide,
                                {
                                    val next = draft.slides.toMutableList()
                                    next.add(slideIndex + 1, PresentationSlide(""))
                                    draft = draft.copy(slides = next)
                                    index = slideIndex + 1
                                },
                                draft.slides.size < PresentationDeck.SLIDE_LIMIT && !busy,
                            )
                            DeckButton(
                                R.string.deck_remove_slide,
                                {
                                    val next = draft.slides.toMutableList()
                                    next.removeAt(slideIndex)
                                    draft = draft.copy(slides = next)
                                    index = slideIndex.coerceAtMost(next.lastIndex)
                                },
                                draft.slides.size > 1 && !busy,
                            )
                        }
                    }
                    if (changed) {
                        Text(
                            stringResource(if (remote == null) R.string.deck_unavailable else R.string.deck_conflict),
                            color = MaterialTheme.colorScheme.error,
                        )
                        val refreshed = remote?.readDeck()
                        if (remote != null && refreshed != null) {
                            DeckButton(R.string.deck_reload, {
                                if (dirty) confirmReload = true else reload()
                            }, !busy)
                        }
                    }
                    if (!draft.isValid()) {
                        val invalid = draft.slides.indexOfFirst { !it.isValid() }
                        Text(
                            if (invalid >= 0) {
                                stringResource(R.string.deck_invalid_slide, invalid + 1)
                            } else {
                                stringResource(R.string.deck_need_name)
                            },
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    message?.let { Text(stringResource(it), style = MaterialTheme.typography.bodyMedium) }
                    MuseCapsuleButton(
                        text = stringResource(R.string.common_save),
                        enabled = (fresh || dirty) && !changed && draft.isValid() && !busy,
                        onClick = {
                            if (!busy) {
                                val snapshot = artifact.copy(title = expectedTitle, content = expectedContent)
                                val update = draft
                                busy = true
                                message = null
                                coroutine.launch {
                                    try {
                                        val saved = if (fresh) {
                                            onCreate(update)
                                        } else {
                                            repository.savePresentation(snapshot, update, generation)
                                        }
                                        if (saved == null) {
                                            message = if (fresh) R.string.deck_create_conflict else R.string.deck_conflict
                                        } else {
                                            expectedTitle = saved.title
                                            expectedContent = saved.content
                                            created = true
                                            message = R.string.deck_saved
                                        }
                                    } catch (cancelled: CancellationException) {
                                        throw cancelled
                                    } catch (error: Exception) {
                                        Logger.w("Presentation", "Could not save presentation (${error.javaClass.simpleName})")
                                        message = R.string.deck_save_failed
                                    } finally {
                                        busy = false
                                    }
                                }
                            }
                        },
                    )
                    MuseCapsuleButton(
                        text = stringResource(R.string.deck_export),
                        enabled = draft.isValid() && !busy && pendingExport == null,
                        variant = IosCapsuleButtonVariant.Secondary,
                        onClick = {
                            if (!busy && pendingExport == null) {
                                pendingExport = draft.encode()
                                try {
                                    export.launch(artifactExportFileName(draft.title, ".pptx"))
                                } catch (error: Exception) {
                                    Logger.w("Presentation", "Could not open document picker (${error.javaClass.simpleName})")
                                    pendingExport = null
                                    message = R.string.deck_export_failed
                                }
                            }
                        },
                    )
                }
            }
        }
    }

    if (showOutline) {
        MuseDialog(
            title = stringResource(R.string.deck_outline),
            content = {
                Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
                    draft.slides.forEachIndexed { position, item ->
                        MuseCapsuleButton(
                            text = stringResource(R.string.deck_outline_item, position + 1, item.title),
                            variant = if (position == slideIndex) IosCapsuleButtonVariant.Secondary else IosCapsuleButtonVariant.Text,
                            onClick = {
                                index = position
                                showOutline = false
                            },
                        )
                    }
                }
            },
            dismissText = null,
            confirmText = stringResource(R.string.common_close),
            onDismissRequest = { showOutline = false },
            onConfirm = { showOutline = false },
        )
    }

    if (confirmReload && changed && remote != null) {
        MuseDialog(
            title = stringResource(R.string.deck_discard_title),
            content = { Text(stringResource(R.string.media_reload_warning)) },
            onDismissRequest = { confirmReload = false },
            confirmText = stringResource(R.string.deck_reload),
            destructive = true,
            onConfirm = ::reload,
        )
    }

    if (confirmClose) {
        MuseDialog(
            title = stringResource(R.string.deck_discard_title),
            content = { Text(stringResource(R.string.deck_discard_detail)) },
            onDismissRequest = { confirmClose = false },
            confirmText = stringResource(R.string.deck_discard),
            destructive = true,
            onConfirm = ::dismissEditor,
        )
    }
}

internal fun verifyPresentationSize(expected: Int, actual: Long) {
    check(actual < 0 || actual == expected.toLong())
}

private fun ArtifactEntity.readDeck(): PresentationDeck? =
    PresentationDeck.decode(content)?.let { it.copy(title = title.take(PresentationDeck.TITLE_LIMIT).ifBlank { it.title }) }

@Composable
private fun DeckButton(label: Int, action: () -> Unit, enabled: Boolean) {
    MuseCapsuleButton(
        text = stringResource(label),
        onClick = action,
        enabled = enabled,
        variant = IosCapsuleButtonVariant.Text,
        fillWidth = false,
    )
}
