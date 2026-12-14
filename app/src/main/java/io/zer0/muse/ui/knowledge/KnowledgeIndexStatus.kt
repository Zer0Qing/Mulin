package io.zer0.muse.ui.knowledge

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import io.zer0.muse.R
import io.zer0.muse.rag.KnowledgeIndexIssue
import io.zer0.muse.rag.KnowledgeIndexOperation
import io.zer0.muse.rag.KnowledgeIndexTarget
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.common.surface.MuseListItem
import io.zer0.muse.ui.theme.MuseButtonSize
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings

private const val FAILURE_PAGE_SIZE = 12

@Composable
internal fun KnowledgeIndexNotice(operation: KnowledgeIndexOperation, onOpen: () -> Unit) {
    MuseListItem(
        modifier = Modifier.fillMaxWidth(),
        onClick = onOpen,
        headlineContent = {
            Text(
                stringResource(
                    if (operation is KnowledgeIndexOperation.Running) R.string.knowledge_index_progress else R.string.knowledge_index_result,
                ),
            )
        },
        supportingContent = { Text(operation.summary()) },
        leadingContent = {
            if (operation is KnowledgeIndexOperation.Running) {
                MuseSpinner()
            } else {
                Icon(MuseIcons.info, contentDescription = null)
            }
        },
    )
}

@Composable
internal fun KnowledgeIndexDialog(
    operation: KnowledgeIndexOperation,
    onDismiss: () -> Unit,
    onOpenDocument: ((String) -> Unit)?,
    onRetry: () -> Unit,
) {
    val running = operation is KnowledgeIndexOperation.Running
    val report = (operation as? KnowledgeIndexOperation.Completed)?.report
    val canRetry = operation is KnowledgeIndexOperation.Failed ||
        (report != null && (report.failures.isNotEmpty() || report.internalFailures > 0))
    var visibleFailures by rememberSaveable { mutableIntStateOf(FAILURE_PAGE_SIZE) }
    MuseDialog(
        title = operation.target.displayName(),
        onDismissRequest = onDismiss,
        onDismiss = onDismiss,
        dismissText = stringResource(if (running) R.string.settings_common_hide else R.string.common_close),
        confirmText = stringResource(
            when (operation.target) {
                is KnowledgeIndexTarget.Document -> R.string.knowledge_reindex
                is KnowledgeIndexTarget.Library -> R.string.ux89_knowledge_reindex_library
                KnowledgeIndexTarget.AllLibraries -> R.string.kb_reindex_all
                KnowledgeIndexTarget.KeywordRepair -> R.string.knowledge_keyword_repair
            },
        ),
        onConfirm = if (canRetry) onRetry else null,
        content = {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap)) {
                Text(operation.summary(), style = MaterialTheme.typography.bodyMedium)
                if (report != null && report.internalFailures > 0) {
                    Text(stringResource(R.string.knowledge_index_builtin_failed))
                }
                report?.failures?.take(visibleFailures)?.forEach { failure ->
                    MuseListItem(
                        onClick = onOpenDocument?.let { open -> { open(failure.documentId) } },
                        headlineContent = {
                            Text(failure.title, style = MaterialTheme.typography.bodyLarge, maxLines = 3, overflow = TextOverflow.Ellipsis)
                        },
                        supportingContent = { Text(stringResource(failure.issue.message())) },
                    )
                }
                if (report != null && visibleFailures < report.failures.size) {
                    MuseCapsuleButton(
                        text = stringResource(R.string.knowledge_index_more_failures),
                        onClick = { visibleFailures += FAILURE_PAGE_SIZE },
                        modifier = Modifier.heightIn(min = MuseIconSizes.touchTarget),
                        variant = IosCapsuleButtonVariant.Text,
                        size = MuseButtonSize.Compact,
                        fillWidth = false,
                        labelMaxLines = 2,
                    )
                }
            }
        },
    )
}

@Composable
private fun KnowledgeIndexTarget.displayName(): String = when (this) {
    is KnowledgeIndexTarget.Document -> title
    is KnowledgeIndexTarget.Library -> name
    KnowledgeIndexTarget.AllLibraries -> stringResource(R.string.kb_reindex_all)
    KnowledgeIndexTarget.KeywordRepair -> stringResource(R.string.knowledge_keyword_repair)
}

@Composable
private fun KnowledgeIndexOperation.summary(): String = when (this) {
    is KnowledgeIndexOperation.Running -> when {
        target == KnowledgeIndexTarget.KeywordRepair -> stringResource(R.string.knowledge_keyword_repairing)
        total > 0 -> stringResource(R.string.kb_reindex_in_progress, done, total)
        else -> stringResource(R.string.knowledge_reindexing_default)
    }
    is KnowledgeIndexOperation.Failed -> stringResource(issue.message())
    is KnowledgeIndexOperation.Completed -> when {
        target == KnowledgeIndexTarget.KeywordRepair -> stringResource(R.string.knowledge_keyword_repaired)
        report.failures.isNotEmpty() -> stringResource(R.string.knowledge_index_summary, report.succeeded, report.failures.size)
        report.total > 0 -> stringResource(R.string.kb_reindex_done, report.succeeded)
        else -> stringResource(R.string.kb_reindex_nothing)
    }
}

private fun KnowledgeIndexIssue.message(): Int = when (this) {
    KnowledgeIndexIssue.DocumentChanged -> R.string.knowledge_document_changed
    KnowledgeIndexIssue.LibraryUnavailable -> R.string.kb_manage_unavailable
    KnowledgeIndexIssue.Restoring -> R.string.knowledge_document_restore_busy
    KnowledgeIndexIssue.SourceChanged -> R.string.knowledge_reindex_source_changed
    KnowledgeIndexIssue.SourceMissing -> R.string.knowledge_reindex_source_missing
    KnowledgeIndexIssue.Embedding -> R.string.knowledge_reindex_unchanged
    KnowledgeIndexIssue.KeywordRepair -> R.string.knowledge_keyword_repair_failed
}
