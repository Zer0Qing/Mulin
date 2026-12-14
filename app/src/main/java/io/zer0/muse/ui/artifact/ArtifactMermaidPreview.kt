package io.zer0.muse.ui.artifact

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import io.zer0.common.ProcessWriteGate
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.artifact.ArtifactEntity
import io.zer0.muse.data.artifact.ArtifactRepository
import io.zer0.muse.data.artifact.FlowchartLayout
import io.zer0.muse.data.artifact.MERMAID_SOURCE_LIMIT
import io.zer0.muse.data.artifact.mermaidCopyId
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.screen.HtmlPreviewScreen
import io.zer0.muse.ui.screen.downloadHtml
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

@Composable
internal fun ArtifactMermaidPreview(artifact: ArtifactEntity, onDismiss: () -> Unit, onOpenSource: (() -> Unit)?) {
    val repository = koinInject<ArtifactRepository>()
    val copyId = mermaidCopyId(artifact.id)
    val copyFlow = remember(repository, copyId) { repository.observeById(copyId) }
    val copy by copyFlow.collectAsStateWithLifecycle(initialValue = artifact.takeIf { it.id == copyId })
    val shown = copy ?: artifact
    val proposedTitle = stringResource(R.string.mermaid_copy_name, artifact.title)
    val generation = remember(artifact.id) { ProcessWriteGate.generation }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val publicWrite = io.zer0.muse.ui.media.rememberPublicMediaWrite()
    var expected by rememberSaveable(artifact.id) { mutableStateOf<String?>(null) }
    var draft by rememberSaveable(artifact.id) { mutableStateOf<String?>(null) }
    var layoutBase by rememberSaveable(artifact.id) { mutableStateOf<String?>(null) }
    var error by remember(artifact.id) { mutableStateOf<Int?>(null) }
    var busy by remember(artifact.id) { mutableStateOf(false) }
    var confirmDiscard by rememberSaveable(artifact.id) { mutableStateOf(false) }
    val save = { content: String, onSaved: () -> Unit ->
        val previous = expected
        busy = true
        error = null
        scope.launch {
            try {
                resultOf { repository.saveMermaidCopy(artifact, previous, proposedTitle, content, generation) }
                    .onSuccess { saved -> if (saved) onSaved() else error = R.string.mermaid_copy_conflict }
                    .onError { _, _ -> error = R.string.artifact_save_failed }
            } finally {
                busy = false
            }
        }
    }

    val editingGraph = remember(layoutBase) { layoutBase?.let(FlowchartLayout::parse) }
    if (editingGraph != null) {
        ArtifactFlowchartEditor(
            graph = editingGraph,
            busy = busy,
            conflicted = expected != copy?.content,
            error = error,
            saveCopy = expected == null,
            onClose = { layoutBase = null },
            onSave = { content -> save(content) { layoutBase = null } },
        )
        return
    }

    val graph = remember(shown.content) { FlowchartLayout.parse(shown.content) }
    val positionedGraph = graph?.takeIf { it.hasSavedPositions }

    HtmlPreviewScreen(
        html = shown.content,
        language = "mermaid",
        title = shown.title,
        onBack = onDismiss,
        onOpenOrigin = onOpenSource,
        onEditSource = {
            expected = copy?.content
            draft = shown.content
            error = null
        },
        renderedContent = if (positionedGraph == null) {
            null
        } else {
            { ArtifactFlowchartCanvas(positionedGraph, Modifier.fillMaxSize()) }
        },
        renderedActions = if (graph == null) {
            null
        } else {
            {
                Row(
                    Modifier.fillMaxWidth().padding(MusePaddings.screen),
                    horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                ) {
                    MuseCapsuleButton(
                        text = stringResource(R.string.mermaid_edit_layout),
                        modifier = Modifier.weight(1f),
                        onClick = {
                            expected = copy?.content
                            layoutBase = shown.content
                            error = null
                        },
                    )
                    if (positionedGraph != null) {
                        MuseCapsuleButton(
                            text = stringResource(R.string.mermaid_export_svg),
                            modifier = Modifier.weight(1f),
                            variant = IosCapsuleButtonVariant.Secondary,
                            onClick = { publicWrite { scope.launch { downloadHtml(context, positionedGraph.svg(), "svg", shown.title) } } },
                        )
                    }
                }
            }
        },
    )

    val edited = draft
    if (edited != null) {
        val close = {
            if (!busy) {
                if (edited != (expected ?: artifact.content)) confirmDiscard = true else draft = null
            }
        }
        val conflicted = expected != copy?.content
        MuseDialog(
            title = stringResource(R.string.mermaid_edit_source),
            onDismissRequest = close,
            onDismiss = close,
            content = {
                Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                    MuseTextField(
                        value = edited,
                        onValueChange = {
                            if (it.length <= MERMAID_SOURCE_LIMIT || it.length < edited.length) draft = it
                            error = null
                        },
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !busy,
                        minLines = 6,
                        maxLines = 12,
                    )
                    val status = when {
                        conflicted -> R.string.mermaid_copy_conflict
                        edited.length > MERMAID_SOURCE_LIMIT -> R.string.mermaid_source_too_long
                        else -> error
                    }
                    if (status != null) Text(stringResource(status), color = MaterialTheme.colorScheme.error)
                }
            },
            confirmText = stringResource(if (expected == null) R.string.mermaid_save_copy else R.string.common_save),
            confirmEnabled = !busy && !conflicted && edited.isNotBlank() && edited.length <= MERMAID_SOURCE_LIMIT &&
                edited != (expected ?: artifact.content),
            onConfirm = { save(edited) { draft = null } },
        )
    }
    if (confirmDiscard) {
        MuseDialog(
            title = stringResource(R.string.deck_discard_title),
            onDismissRequest = { confirmDiscard = false },
            content = { Text(stringResource(R.string.deck_discard_detail)) },
            confirmText = stringResource(R.string.deck_discard),
            destructive = true,
            onConfirm = {
                confirmDiscard = false
                draft = null
            },
        )
    }
}
