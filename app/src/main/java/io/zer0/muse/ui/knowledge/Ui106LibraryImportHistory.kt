package io.zer0.muse.ui.knowledge

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.knowledge.domain.KnowledgeJobState
import io.zer0.muse.knowledge.ingest.KnowledgeImportResult
import io.zer0.muse.knowledge.ingest.KnowledgeImportService
import io.zer0.muse.knowledge.ingest.KnowledgeImportTask
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.surface.MuseDivider
import io.zer0.muse.ui.theme.MuseAlpha
import io.zer0.muse.ui.theme.MuseAnimation
import io.zer0.muse.ui.theme.MuseButtonSize
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

internal fun KnowledgeImportTask.needsUi106Attention(): Boolean =
    state == KnowledgeJobState.FAILED || state == KnowledgeJobState.SUCCEEDED_WITH_WARNINGS ||
        result == KnowledgeImportResult.NEEDS_OCR || (details?.let { it.failed + it.needsOcr > 0 } == true)

@Composable
internal fun Ui106LibraryImportHistory(
    tasks: List<KnowledgeImportTask>,
    enqueueFailures: Int,
    imports: KnowledgeImportService,
    scope: CoroutineScope,
    libraryNames: Map<String, String> = emptyMap(),
    availableDocuments: Set<String> = emptySet(),
    onOpenDocument: ((String) -> Unit)? = null,
    onChooseAgain: ((String?, String) -> Unit)? = null,
    onReplaceSource: ((String) -> Unit)? = null,
    onDismiss: () -> Unit,
) {
    val ordered = remember(tasks) {
        tasks.sortedBy { task ->
            when {
                !task.state.isTerminal -> 0
                task.needsUi106Attention() -> 1
                else -> 2
            }
        }
    }
    MuseDialog(
        title = stringResource(R.string.knowledge_import_tasks),
        onDismissRequest = onDismiss,
        dismissText = stringResource(R.string.common_close),
        scrollContent = false,
        content = {
            LazyColumn(
                modifier = Modifier.fillMaxWidth().testTag("ui106_library_import_history"),
                verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
            ) {
                if (enqueueFailures > 0) {
                    item(key = "enqueue-failures") {
                        Text(
                            stringResource(R.string.ui106_library_import_enqueue_failed, enqueueFailures),
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.padding(vertical = MuseSpacing.sm),
                        )
                    }
                } else if (ordered.isEmpty()) {
                    item {
                        Text(
                            stringResource(R.string.ui106_library_import_empty),
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.padding(vertical = MuseSpacing.sm),
                        )
                    }
                }
                itemsIndexed(ordered, key = { _, task -> "import:${task.id}" }) { index, task ->
                    val libraryName = libraryNames[task.libraryId]
                    Ui106LibraryImportEntry(
                        task, imports, scope, libraryName,
                        onOpenDocument = onOpenDocument.takeIf { libraryName != null && task.documentId?.let(availableDocuments::contains) == true },
                        onChooseAgain = onChooseAgain?.let { choose ->
                            { choose(task.libraryId.takeIf { libraryName != null }, task.folder) }
                        },
                        onReplaceSource = onReplaceSource,
                    )
                    if (index < ordered.lastIndex) MuseDivider(startIndent = MuseSpacing.sm)
                }
            }
        },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Ui106LibraryImportEntry(
    task: KnowledgeImportTask,
    imports: KnowledgeImportService,
    scope: CoroutineScope,
    libraryName: String?,
    onOpenDocument: ((String) -> Unit)?,
    onChooseAgain: (() -> Unit)?,
    onReplaceSource: ((String) -> Unit)?,
) {
    var submitting by remember(task.state) { mutableStateOf(false) }
    var error by remember(task.state) { mutableStateOf<Int?>(null) }
    val action = when (task.state) {
        KnowledgeJobState.QUEUED, KnowledgeJobState.RUNNING, KnowledgeJobState.WAITING_FOR_INPUT -> R.string.common_cancel
        KnowledgeJobState.FAILED, KnowledgeJobState.CANCELLED, KnowledgeJobState.SUCCEEDED_WITH_WARNINGS ->
            if (task.result == KnowledgeImportResult.NEEDS_OCR) R.string.ui107_library_identify_text else R.string.common_retry
        KnowledgeJobState.CANCEL_REQUESTED, KnowledgeJobState.SUCCEEDED -> null
    }
    Column(
        Modifier.fillMaxWidth().padding(vertical = MuseSpacing.sm),
        verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
    ) {
        Text(task.title, style = MaterialTheme.typography.bodyLarge, maxLines = 3, overflow = TextOverflow.Ellipsis)
        libraryName?.let {
            LibraryLocationText(listOfNotNull(it, task.folder.takeIf(String::isNotBlank)).joinToString(" / "))
        }
        LibraryImportStage(task)
        task.details?.let { details ->
            Text(
                stringResource(
                    R.string.knowledge_import_archive_counts,
                    details.available,
                    details.partial,
                    details.needsOcr,
                    details.failed,
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            details.problems.take(3).forEach { problem ->
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                    verticalArrangement = Arrangement.spacedBy(MuseSpacing.xxs),
                ) {
                    LibraryLocationText(problem.name)
                    val label = if (problem.result == KnowledgeImportResult.NEEDS_OCR) {
                        R.string.knowledge_status_needs_recognition
                    } else {
                        problem.result.ui106ImportStatus()
                    }
                    LibraryStatusLabel(stringResource(label), problem = true)
                }
            }
        }
        error?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
            verticalArrangement = Arrangement.spacedBy(MuseSpacing.xxs),
        ) {
            if (action != null) {
                MuseCapsuleButton(
                    text = stringResource(action),
                    enabled = !submitting,
                    fillWidth = false,
                    modifier = Modifier.heightIn(min = MuseIconSizes.touchTarget),
                    variant = IosCapsuleButtonVariant.Secondary,
                    size = MuseButtonSize.Compact,
                    labelMaxLines = 2,
                    onClick = {
                        if (!submitting) {
                            submitting = true
                            error = null
                            scope.launch {
                                try {
                                    resultOf {
                                        if (action == R.string.common_cancel) {
                                            imports.cancel(task.id)
                                        } else if (!imports.retry(task.id)) {
                                            error = R.string.knowledge_reindex_source_missing
                                        }
                                    }.onError { _, cause ->
                                        Logger.w("KnowledgeImportHistory", "Could not change the import task", cause)
                                        error = if (action == R.string.common_cancel) {
                                            R.string.knowledge_cancel_failed
                                        } else {
                                            R.string.knowledge_import_status_failed
                                        }
                                    }
                                } finally {
                                    submitting = false
                                }
                            }
                        }
                    },
                )
            }
            val documentId = task.documentId
            if (documentId != null && onOpenDocument != null &&
                (task.result == KnowledgeImportResult.AVAILABLE || task.result == KnowledgeImportResult.PARTIAL)
            ) {
                MuseCapsuleButton(
                    text = stringResource(R.string.ui107_library_document_status),
                    enabled = !submitting,
                    fillWidth = false,
                    modifier = Modifier.heightIn(min = MuseIconSizes.touchTarget),
                    variant = IosCapsuleButtonVariant.Text,
                    size = MuseButtonSize.Compact,
                    labelMaxLines = 2,
                    onClick = { onOpenDocument(documentId) },
                )
            }
            val choose = if (task.isReplacement && documentId != null && onReplaceSource != null) {
                { onReplaceSource(documentId) }
            } else {
                onChooseAgain.takeUnless { task.isReplacement }
            }
            if (choose != null && task.state.isTerminal && task.needsUi106Attention()) {
                MuseCapsuleButton(
                    text = stringResource(R.string.ui107_library_choose_source),
                    enabled = !submitting,
                    fillWidth = false,
                    modifier = Modifier.heightIn(min = MuseIconSizes.touchTarget),
                    variant = IosCapsuleButtonVariant.Text,
                    size = MuseButtonSize.Compact,
                    labelMaxLines = 2,
                    onClick = choose,
                )
            }
        }
    }
}

@Composable
private fun LibraryImportStage(task: KnowledgeImportTask) {
    val label = task.ui106ImportStatus()
    val color = if (task.needsUi106Attention()) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
    val reducedMotion = MuseMotion.isReducedMotion()
    val spec = MuseMotion.tween<Float>(MuseAnimation.FAST_MS)
    val pulse = remember(task.id) { Animatable(0f) }
    var previousLabel by remember(task.id) { mutableStateOf(label) }
    LaunchedEffect(label, reducedMotion) {
        val changed = previousLabel != label
        previousLabel = label
        if (reducedMotion) {
            pulse.snapTo(0f)
        } else if (changed) {
            pulse.snapTo(MuseAlpha.statusTint)
            pulse.animateTo(0f, spec)
        }
    }
    Text(
        stringResource(label),
        style = MaterialTheme.typography.bodySmall,
        color = color,
        modifier = Modifier
            .semantics { liveRegion = LiveRegionMode.Polite }
            .drawWithContent {
                if (!reducedMotion && pulse.value > 0f) drawRect(color, alpha = pulse.value)
                drawContent()
            },
    )
}

internal fun KnowledgeImportTask.ui106ImportStatus(): Int = when (state) {
    KnowledgeJobState.QUEUED -> R.string.ui106_library_import_queued
    KnowledgeJobState.RUNNING -> R.string.knowledge_importing
    KnowledgeJobState.WAITING_FOR_INPUT -> R.string.ui106_library_import_waiting
    KnowledgeJobState.CANCEL_REQUESTED -> R.string.knowledge_import_cancelling
    KnowledgeJobState.CANCELLED -> if (details?.let { it.available + it.partial > 0 } == true) {
        R.string.knowledge_import_stopped_retained
    } else {
        R.string.knowledge_import_cancelled
    }
    KnowledgeJobState.FAILED -> if (result == KnowledgeImportResult.NEEDS_OCR) {
        R.string.knowledge_import_status_needs_ocr
    } else {
        R.string.knowledge_import_status_failed
    }
    KnowledgeJobState.SUCCEEDED -> result?.ui106ImportStatus() ?: R.string.ui106_library_import_complete
    KnowledgeJobState.SUCCEEDED_WITH_WARNINGS -> result?.ui106ImportStatus() ?: R.string.knowledge_import_status_partial
}

private fun KnowledgeImportResult.ui106ImportStatus(): Int = when (this) {
    KnowledgeImportResult.AVAILABLE -> R.string.knowledge_import_status_available
    KnowledgeImportResult.PARTIAL -> R.string.knowledge_import_status_partial
    KnowledgeImportResult.NEEDS_OCR -> R.string.knowledge_import_status_needs_ocr
    KnowledgeImportResult.FAILED -> R.string.knowledge_import_status_failed
}
