package io.zer0.muse.ui.artifact

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.artifact.ArtifactEntity
import io.zer0.muse.data.artifact.ArtifactReplyVersion
import io.zer0.muse.data.artifact.ArtifactRepository
import io.zer0.muse.data.artifact.CHECKLIST_ARTIFACT_TYPE
import io.zer0.muse.data.artifact.PRESENTATION_ARTIFACT_TYPE
import io.zer0.muse.data.artifact.WORKSPACE_FILE_ARTIFACT_TYPE
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.MuseChoiceRow
import io.zer0.muse.ui.common.form.MuseSelectionGroup
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.theme.MuseDateFormats
import io.zer0.muse.ui.theme.MuseSpacing
import java.util.Date
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch

internal fun supportsVersionedArtifactPreview(artifact: ArtifactEntity): Boolean =
    artifact.type !in setOf(CHECKLIST_ARTIFACT_TYPE, PRESENTATION_ARTIFACT_TYPE, WORKSPACE_FILE_ARTIFACT_TYPE) &&
        richPreviewLanguage(artifact.type, artifact.language) != "mermaid" &&
        artifactRenderMode(artifact.type, artifact.language) != ArtifactRenderMode.Image

@Composable
internal fun Ui107ArtifactVersionedPreview(
    artifact: ArtifactEntity,
    repository: ArtifactRepository,
    onDismiss: () -> Unit,
    onOpenOrigin: ((String, String) -> Unit)?,
    onOpenSession: (String) -> Unit,
    onUseArtifactDraft: (suspend (String, suspend () -> Boolean) -> Boolean)?,
    onDelete: (ArtifactEntity) -> Unit,
    onRename: (ArtifactEntity) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var selectedId by rememberSaveable(artifact.id) { mutableStateOf(artifact.id) }
    var selection by remember(artifact.id) { mutableIntStateOf(0) }
    var showVersions by rememberSaveable(artifact.id) { mutableStateOf(false) }
    var reusing by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf(false) }
    val versionsFlow = remember(repository, artifact.id) {
        repository.observeReplyVersions(artifact.id).catch { error ->
            Logger.w("ArtifactVersions", "Could not load versions", error)
            failure = true
            emit(emptyList())
        }
    }
    val versions by versionsFlow.collectAsStateWithLifecycle(initialValue = null)
    val anchorFlow = remember(repository, artifact.id) {
        repository.observeById(artifact.id).catch { error ->
            Logger.w("ArtifactVersions", "Could not observe artifact", error)
            emit(null)
        }
    }
    val anchor by anchorFlow.collectAsStateWithLifecycle(initialValue = artifact)
    if (anchor == null) {
        MuseDialog(
            title = stringResource(R.string.ui107_notes_artifact_unavailable),
            onDismissRequest = onDismiss,
            content = {
                Text(
                    stringResource(R.string.ui107_notes_artifact_changed),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            },
            confirmText = stringResource(R.string.common_close),
            onConfirm = onDismiss,
            dismissText = null,
        )
        return
    }
    if (versions == null && selectedId != artifact.id) {
        MuseDialog(
            title = stringResource(R.string.ui107_notes_artifact_versions),
            onDismissRequest = onDismiss,
            onDismiss = onDismiss,
            content = { MuseSpinner() },
        )
        return
    }
    val selected = versions?.firstOrNull { it.artifact.id == selectedId }
    if (selected == null && selectedId != artifact.id) {
        MuseDialog(
            title = stringResource(R.string.ui107_notes_artifact_unavailable),
            onDismissRequest = onDismiss,
            content = {
                Text(
                    stringResource(R.string.ui107_notes_artifact_changed),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            },
            confirmText = stringResource(R.string.common_close),
            onConfirm = { selectedId = artifact.id },
            dismissText = null,
        )
        return
    }
    val displayed = selected?.artifact ?: anchor ?: return
    val language = richPreviewLanguage(displayed.type, displayed.language)
    val generation = remember { ProcessWriteGate.generation }
    val versionLabel = selected?.let { stringResource(R.string.ui107_notes_artifact_version, it.versionIndex + 1) }

    suspend fun authorize(): Boolean =
        !ProcessWriteGate.restoring && ProcessWriteGate.generation == generation &&
            (selected != null && repository.hasReplyVersion(artifact.id, selected))

    val sourceAction: (() -> Unit)? = when {
        selected != null && onOpenOrigin != null -> {
            {
                scope.launch {
                    val outcome = resultOf {
                        if (!authorize()) return@resultOf false
                        onOpenOrigin(displayed.sessionId, displayed.messageId)
                        true
                    }.onError { _, error -> Logger.w("ArtifactVersions", "Could not open source", error) }
                    if (outcome.getOrNull() != true) {
                        MuseToast.show(context.getString(R.string.ui107_notes_artifact_changed))
                    }
                }
            }
        }
        displayed.messageId.isBlank() && displayed.sessionId.isNotBlank() -> {
            { onOpenSession(displayed.sessionId) }
        }
        else -> null
    }
    val openVersions: (() -> Unit)? = if (versions?.isNotEmpty() == true || failure) {
        { showVersions = true }
    } else {
        null
    }
    val mode = artifactRenderMode(displayed.type, displayed.language)
    val hasText = displayed.content.isNotBlank() &&
        (mode in setOf(ArtifactRenderMode.RichWeb, ArtifactRenderMode.Markdown, ArtifactRenderMode.Code) ||
            displayed.type.equals("text", ignoreCase = true))
    val reuse: (() -> Unit)? = onUseArtifactDraft?.takeIf {
        !reusing && selected != null && hasText
    }?.let { open ->
        {
            if (!reusing) {
                reusing = true
                scope.launch {
                    try {
                        val outcome = resultOf {
                            authorize() && open(displayed.content, ::authorize)
                        }.onError { _, error -> Logger.w("ArtifactVersions", "Could not create draft", error) }
                        if (outcome.getOrNull() == true) {
                            onDismiss()
                        } else {
                            MuseToast.show(context.getString(R.string.ui107_notes_artifact_draft_failed))
                        }
                    } finally {
                        reusing = false
                    }
                }
            }
        }
    }
    CompositionLocalProvider(LocalArtifactPreviewArrival provides ArtifactPreviewArrival.Version(selection)) {
        if (language != null) {
            Ui106LibraryWebPreview(
                artifact = displayed,
                language = language,
                onDismiss = onDismiss,
                onOpenOrigin = sourceAction,
                versionLabel = versionLabel,
                onOpenVersions = openVersions,
                onUseDraft = reuse,
                creatingDraft = reusing,
            )
        } else {
            ArtifactViewerDialog(
                artifact = displayed,
                onDismiss = onDismiss,
                onCopy = { text -> copyArtifactText(context, text) },
                onDelete = { onDelete(displayed) },
                onRename = { onRename(displayed) },
                versionLabel = versionLabel,
                onOpenVersions = openVersions,
                onOpenSource = sourceAction,
                onUseDraft = reuse,
            )
        }
    }
    if (showVersions) {
        ArtifactVersionPicker(
            versions = versions.orEmpty(),
            displayed = displayed,
            failure = failure,
            onSelect = { id ->
                if (selectedId != id) {
                    selectedId = id
                    selection++
                }
                showVersions = false
            },
            onDismiss = { showVersions = false },
        )
    }
}

@Composable
private fun ArtifactVersionPicker(
    versions: List<ArtifactReplyVersion>,
    displayed: ArtifactEntity,
    failure: Boolean,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val date = remember { MuseDateFormats.dateTimeShort() }
    MuseDialog(
        title = stringResource(R.string.ui107_notes_artifact_versions),
        onDismissRequest = onDismiss,
        dismissText = null,
        confirmText = stringResource(R.string.common_close),
        onConfirm = onDismiss,
        content = {
            Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                Text(
                    displayed.title,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (failure) {
                    Text(
                        stringResource(R.string.common_load_failed),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                MuseSelectionGroup {
                    versions.forEach { version ->
                        MuseChoiceRow(
                            title = stringResource(R.string.ui107_notes_artifact_version, version.versionIndex + 1),
                            supportingText = date.format(Date(version.artifact.updatedAt)),
                            selected = displayed.id == version.artifact.id,
                            onClick = { onSelect(version.artifact.id) },
                        )
                    }
                }
            }
        },
    )
}
