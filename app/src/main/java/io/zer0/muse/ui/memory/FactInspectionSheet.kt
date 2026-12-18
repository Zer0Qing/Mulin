package io.zer0.muse.ui.memory

import android.app.DatePickerDialog
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import io.zer0.memory.fact.FactRelationship
import io.zer0.muse.R
import io.zer0.muse.data.memory.FactOriginKind
import io.zer0.muse.data.memory.RevisionRestoreSnapshot
import io.zer0.muse.data.memory.factOriginKind
import io.zer0.muse.data.memory.selectLatestUndoableRevision
import io.zer0.muse.ui.common.form.MuseBottomSheet
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.state.MuseLoadingState
import io.zer0.muse.ui.common.surface.MuseDivider
import io.zer0.muse.ui.theme.MuseQuoteTokens
import io.zer0.muse.ui.theme.MuseSpacing
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

internal fun MemoryItem.revisionTarget(): MemoryViewModel.RevisionTarget? {
    val factId = id.toLongOrNull() ?: return null
    val factScope = scope?.takeIf(String::isNotBlank) ?: return null
    val factSpace = spaceId?.takeIf(String::isNotBlank) ?: return null
    return MemoryViewModel.RevisionTarget(factId, factScope, factSpace)
}

@Composable
internal fun FactInspectionSheet(
    target: MemoryViewModel.RevisionTarget,
    history: MemoryViewModel.RevisionHistory?,
    assistantName: String?,
    onOpenSource: (MemoryViewModel.RevisionSource) -> Unit,
    onRelated: (Long) -> Unit,
    onRevert: (Long) -> Unit,
    onDismiss: () -> Unit,
    onCorrect: ((String) -> Unit)? = null,
) {
    val context = LocalContext.current
    val zone = remember { ZoneId.systemDefault() }
    var day by remember(target) { mutableStateOf<LocalDate?>(null) }
    MuseBottomSheet(
        onDismissRequest = onDismiss,
        headerContent = { Ui106MemoryHeading(R.string.memory_audit_title) },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.md)) {
            val inspection = history?.inspection
            if (inspection == null) {
                if (history == null) {
                    MuseLoadingState()
                } else {
                    Text(stringResource(R.string.memory_audit_unavailable))
                }
                return@Column
            }
            val fact = inspection.fact
            assistantName?.takeIf(String::isNotBlank)?.let {
                Text(it, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            SelectionContainer {
                Text(fact.fact, style = MaterialTheme.typography.bodyLarge)
            }
            if (isMemoryRecallSuppressed(fact.suppressedAt != null, fact.pinnedAt, fact.importance)) {
                Text(
                    text = stringResource(R.string.memory_status_suppressed_detail),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                stringResource(
                    when (fact.source) {
                        "user_corrected" -> if (fact.entityKey?.startsWith(io.zer0.memory.fact.FactStore.IMPRESSION_KEY_PREFIX) == true) {
                            R.string.ui107_memory_confirmed
                        } else {
                            R.string.memory_audit_corrected
                        }
                        "user_explicit" -> R.string.memory_audit_explicit
                        "imported" -> R.string.memory_audit_imported
                        else -> R.string.memory_audit_extracted
                    },
                ),
                style = MaterialTheme.typography.labelMedium,
            )
            val origin = factOriginKind(fact.source, hasDirectQuote = fact.evidenceQuote?.isNotBlank() == true)
            Text(
                stringResource(
                    when (origin) {
                        FactOriginKind.USER_QUOTE -> R.string.audit07_memory_origin_user_quote
                        FactOriginKind.ASSISTANT_SUMMARY -> R.string.audit07_memory_origin_assistant_summary
                        FactOriginKind.IMPORTED -> R.string.audit07_memory_origin_imported
                    },
                ),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            val source = history.source
            val quote = fact.evidenceQuote?.takeIf {
                it.isNotBlank() && (fact.sessionId == null || source != null) &&
                    (fact.evidenceMessageId == null || source?.message != null)
            }
            if (quote != null || source != null || fact.sessionId != null) {
                Ui106MemoryHeading(R.string.ui106_memory_evidence)
                Ui106MemoryPanel {
                    Column {
                        if (quote != null) {
                            Row(
                                modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min).padding(MuseSpacing.md),
                                horizontalArrangement = Arrangement.spacedBy(MuseQuoteTokens.barGap),
                            ) {
                                Box(
                                    Modifier.width(MuseQuoteTokens.barWidth).fillMaxHeight()
                                        .background(MaterialTheme.colorScheme.outline),
                                )
                                SelectionContainer {
                                    Text(
                                        text = quote,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = MuseQuoteTokens.contentAlpha),
                                    )
                                }
                            }
                        }
                        if (source != null) {
                            if (quote != null) MuseDivider(startIndent = MuseSpacing.md)
                            Ui106MemoryRow(
                                title = stringResource(
                                    if (source.message != null) R.string.memory_audit_open_message else R.string.memory_open_conversation,
                                ),
                                icon = MuseIcons.messages,
                                onClick = { onOpenSource(source) },
                            )
                        } else if (fact.sessionId != null) {
                            Text(
                                text = stringResource(R.string.audit07_memory_source_invalid),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(MuseSpacing.md),
                            )
                        }
                    }
                }
            }
            if (onCorrect != null) {
                Ui106MemoryPanel {
                    Ui106MemoryRow(
                        title = stringResource(R.string.ui106_memory_correct),
                        icon = MuseIcons.edit,
                        onClick = { onCorrect(fact.fact) },
                    )
                }
            }
            for (link in inspection.relationships) {
                val title = when (link.kind) {
                    FactRelationship.Kind.REPLACES -> R.string.memory_audit_replaces
                    FactRelationship.Kind.REPLACED_BY -> R.string.memory_audit_replaced_by
                    FactRelationship.Kind.MERGED_INTO -> R.string.memory_audit_merged_into
                    FactRelationship.Kind.INCLUDES -> R.string.memory_audit_includes
                }
                Ui106MemoryRow(
                    title = stringResource(title, memoryItemNameHint(link.content)),
                    icon = MuseIcons.link,
                    onClick = { onRelated(link.factId) },
                )
            }
            MuseDivider()
            Ui106MemoryHeading(R.string.memory_revision_title)
            if (inspection.revisions.isEmpty()) {
                Text(stringResource(R.string.memory_revision_empty), style = MaterialTheme.typography.bodySmall)
            } else {
                val selectedDay = day
                Ui106MemoryRow(
                    title = selectedDay?.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM))
                        ?: stringResource(R.string.memory_audit_select_date),
                    onClick = {
                        val initial = selectedDay ?: LocalDate.now(zone)
                        DatePickerDialog(
                            context,
                            { _, year, month, date -> day = LocalDate.of(year, month + 1, date) },
                            initial.year,
                            initial.monthValue - 1,
                            initial.dayOfMonth,
                        ).apply { datePicker.maxDate = System.currentTimeMillis() }.show()
                    },
                    icon = MuseIcons.calendar,
                )
                if (selectedDay != null) {
                    val endOfDay = selectedDay.plusDays(1).atStartOfDay(zone).toInstant().minusNanos(1)
                    val version = inspection.recordedVersionAt(minOf(endOfDay, Instant.now()))
                    Text(
                        version?.content ?: stringResource(R.string.memory_audit_date_unknown),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                val undoableRevisionId = selectLatestUndoableRevision(
                    currentValue = fact.fact,
                    revisionsNewestFirst = inspection.revisions.map {
                        RevisionRestoreSnapshot(it.id, it.oldContent, it.newContent)
                    },
                )
                for (revision in inspection.revisions) {
                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
                        val time = runCatching {
                            DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
                                .withZone(zone).format(Instant.parse(revision.changedAt))
                        }.getOrDefault(revision.changedAt)
                        Text(time, style = MaterialTheme.typography.labelSmall)
                        if (revision.changesContent()) {
                            if (revision.oldContent.isNotBlank()) {
                                Text(
                                    "− ${revision.oldContent}",
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                            Text("+ ${revision.newContent}", style = MaterialTheme.typography.bodyMedium)
                            if (revision.id == undoableRevisionId) {
                                Ui106MemoryRow(
                                    title = stringResource(R.string.memory_audit_restore_before),
                                    onClick = { onRevert(revision.id) },
                                    icon = MuseIcons.history,
                                )
                            } else if (revision.oldContent.isNotBlank() && revision.oldContent != fact.fact) {
                                Text(
                                    stringResource(R.string.audit07_memory_restore_latest_only),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        } else if (revision.reason == "conflict_resolved") {
                            Text(
                                stringResource(R.string.memory_audit_conflict_choice, revision.newContent),
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                    MuseDivider()
                }
            }
        }
    }
}
