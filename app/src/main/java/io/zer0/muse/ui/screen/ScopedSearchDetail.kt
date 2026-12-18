package io.zer0.muse.ui.screen

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.res.stringResource
import io.zer0.ai.core.AttachmentRef
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.R
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.ui.agentbot.BotPlanBarGoalSteps
import io.zer0.muse.ui.agentbot.BotPlanBarTask
import io.zer0.muse.ui.agentbot.statusLabel
import io.zer0.muse.ui.artifact.ArtifactRenderMode
import io.zer0.muse.ui.artifact.FullScreenDocumentReader
import io.zer0.muse.ui.artifact.ReaderExtraAction
import io.zer0.muse.ui.chat.WorkspaceAttachmentPreview
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.workspace.WorkspaceFileSniffer
import io.zer0.muse.workspace.WorkspaceManager
import io.zer0.muse.workspace.WorkspaceReadContract
import kotlinx.coroutines.CancellationException
import org.koin.compose.koinInject

internal data class ScopedSearchSelection(val hit: LibraryHit, val file: WorkspaceSearchHit? = null)

@Composable
internal fun ScopedSearchDetail(
    selection: ScopedSearchSelection,
    sources: ScopedLibrarySources,
    context: ScopedSearchContext?,
    onOpenMessage: (String, String, String) -> Unit,
    onDismiss: () -> Unit,
    onFileChanged: () -> Unit,
) {
    if (ProcessWriteGate.restoring || sources.generation != ProcessWriteGate.generation) return
    val hit = selection.hit
    when (hit.kind) {
        LibraryHitKind.MEMORY -> {
            val memory = sources.memory.firstOrNull { it.id.toString() == hit.id }
            if (memory == null) {
                UnavailableSearchDetail(hit, onDismiss)
                return
            }
            val sessionId = memory.sessionId?.takeIf { it == context?.sessionId }
            val sourceId = memory.evidenceMessageId?.takeIf(String::isNotBlank)
            FullScreenDocumentReader(
                title = stringResource(R.string.ui107_search_memory),
                subtitle = memory.tags.joinToString(" · ").takeIf(String::isNotBlank),
                content = memory.fact,
                mode = ArtifactRenderMode.PlainText,
                onDismiss = onDismiss,
                extraActions = if (sessionId != null && sourceId != null) {
                    listOf(ReaderExtraAction(
                        label = stringResource(R.string.quote_open_source),
                        icon = MuseIcons.messages,
                        enabled = true,
                        onClick = {
                            onDismiss()
                            onOpenMessage(sessionId, sourceId, "")
                        },
                    ))
                } else {
                    emptyList()
                },
            )
        }
        LibraryHitKind.PLAN -> {
            val run = sources.plans.firstOrNull { it.searchVersionKey() == hit.id }
            if (run == null) {
                UnavailableSearchDetail(hit, onDismiss)
                return
            }
            val sessionId = context?.sessionId?.takeIf { it == run.task.originSessionId }
            val sourceId = run.plan.sourceMessageId.takeIf(String::isNotBlank)
            MuseDialog(
                title = hit.title.ifBlank { stringResource(R.string.ui107_search_plans) },
                onDismissRequest = onDismiss,
                dismissText = stringResource(R.string.common_close),
                onDismiss = onDismiss,
                confirmText = stringResource(R.string.quote_open_source),
                onConfirm = if (sessionId != null && sourceId != null) {
                    {
                        onDismiss()
                        onOpenMessage(sessionId, sourceId, "")
                    }
                } else {
                    null
                },
                content = {
                    Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                        Text(BotPlanBarTask.Goal(run).statusLabel())
                        BotPlanBarGoalSteps(run)
                    }
                },
            )
        }
        LibraryHitKind.FILE -> {
            val file = selection.file
            if (file == null || context == null) UnavailableSearchDetail(hit, onDismiss)
            else WorkspaceSearchDetail(file, context, sources.generation, onDismiss, onFileChanged)
        }
        LibraryHitKind.MATERIAL, LibraryHitKind.RECEIPT, LibraryHitKind.CHECKLIST, LibraryHitKind.KNOWLEDGE,
        LibraryHitKind.SCHEDULED_TASK, LibraryHitKind.EXTERNAL_PLUGIN, LibraryHitKind.PROVIDER_PLUGIN,
        LibraryHitKind.TOOL, LibraryHitKind.FAVORITE, LibraryHitKind.FEATURE -> UnavailableSearchDetail(hit, onDismiss)
    }
}

@Composable
private fun WorkspaceSearchDetail(
    hit: WorkspaceSearchHit,
    context: ScopedSearchContext,
    generation: Long,
    onDismiss: () -> Unit,
    onChanged: () -> Unit,
) {
    val workspace = koinInject<WorkspaceManager>()
    val database = koinInject<MuseDb>()
    val available by produceState<Boolean?>(null, hit, generation, workspace) {
        value = if (WorkspaceReadContract.isAbsoluteDocumentReference(hit.entry.relativePath)) {
            // 文档里的绝对路径属于原设备，不自动跨设备打开。
            false
        } else {
            try {
                database.isWorkspaceSearchSessionVisible(context) && workspace.canOpenSearchFile(hit) &&
                    !ProcessWriteGate.restoring && ProcessWriteGate.generation == generation
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Logger.w("GlobalSearch", "Could not verify workspace file", error)
                false
            }
        }
    }
    val entry = hit.entry
    if (available == true) {
        WorkspaceAttachmentPreview(
            attachment = AttachmentRef(
                id = entry.listKey,
                name = entry.name,
                mimeType = WorkspaceFileSniffer.guessMime(entry.name),
                size = entry.size,
                workspacePath = entry.relativePath,
            ),
            sessionId = hit.sessionId,
            onDismiss = onDismiss,
        )
    } else {
        LaunchedEffect(available) { if (available == false) onChanged() }
        MuseDialog(
            title = entry.name,
            onDismissRequest = onDismiss,
            dismissText = stringResource(R.string.common_close),
            onDismiss = onDismiss,
            content = {
                if (available == null) MuseSpinner()
                else if (WorkspaceReadContract.isAbsoluteDocumentReference(entry.relativePath)) {
                    Text(stringResource(R.string.audit10_absolute_path_blocked))
                } else Text(stringResource(R.string.ui107_search_source_unavailable))
            },
        )
    }
}

@Composable
private fun UnavailableSearchDetail(hit: LibraryHit, onDismiss: () -> Unit) {
    MuseDialog(
        title = hit.title.ifBlank { stringResource(hit.kind.label) },
        onDismissRequest = onDismiss,
        dismissText = stringResource(R.string.common_close),
        onDismiss = onDismiss,
        content = { Text(stringResource(R.string.ui107_search_source_unavailable)) },
    )
}
