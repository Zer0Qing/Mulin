package io.zer0.muse.ui.memory

import android.app.DatePickerDialog
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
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
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseBottomSheet
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.state.MuseLoadingState
import io.zer0.muse.ui.common.surface.MuseDivider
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
) {
    val context = LocalContext.current
    val zone = remember { ZoneId.systemDefault() }
    var day by remember(target) { mutableStateOf<LocalDate?>(null) }
    MuseBottomSheet(onDismissRequest = onDismiss) {
        Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
            Text(stringResource(R.string.memory_audit_title), style = MaterialTheme.typography.titleMedium)
            val inspection = history?.inspection
            if (inspection == null) {
                if (history == null) MuseLoadingState()
                else Text(stringResource(R.string.memory_audit_unavailable))
                return@Column
            }
            val fact = inspection.fact
            assistantName?.takeIf(String::isNotBlank)?.let { Text(it, style = MaterialTheme.typography.labelMedium) }
            Text(fact.fact, style = MaterialTheme.typography.bodyLarge)
            Text(
                stringResource(when (fact.source) {
                    "user_corrected" -> R.string.memory_audit_corrected
                    "user_explicit" -> R.string.memory_audit_explicit
                    "imported" -> R.string.memory_audit_imported
                    else -> R.string.memory_audit_extracted
                }),
                style = MaterialTheme.typography.labelMedium,
            )
            fact.evidenceQuote?.takeIf(String::isNotBlank)?.let { quote ->
                Text(stringResource(R.string.memory_audit_quote, quote), style = MaterialTheme.typography.bodySmall)
            }
            val source = history.source
            if (source != null) {
                MuseCapsuleButton(
                    text = stringResource(if (source.message != null) R.string.memory_audit_open_message else R.string.memory_open_conversation),
                    onClick = { onOpenSource(source) },
                    fillWidth = false,
                    variant = IosCapsuleButtonVariant.Secondary,
                )
            } else if (fact.sessionId != null) {
                Text(stringResource(R.string.memory_audit_source_unavailable), style = MaterialTheme.typography.bodySmall)
            }
            for (link in inspection.relationships) {
                val title = when (link.kind) {
                    FactRelationship.Kind.REPLACES -> R.string.memory_audit_replaces
                    FactRelationship.Kind.REPLACED_BY -> R.string.memory_audit_replaced_by
                    FactRelationship.Kind.MERGED_INTO -> R.string.memory_audit_merged_into
                    FactRelationship.Kind.INCLUDES -> R.string.memory_audit_includes
                }
                MuseCapsuleButton(
                    text = stringResource(title, memoryItemNameHint(link.content)),
                    onClick = { onRelated(link.factId) },
                    variant = IosCapsuleButtonVariant.Secondary,
                )
            }
            MuseDivider()
            Text(stringResource(R.string.memory_revision_title), style = MaterialTheme.typography.titleSmall)
            if (inspection.revisions.isEmpty()) {
                Text(stringResource(R.string.memory_revision_empty), style = MaterialTheme.typography.bodySmall)
            } else {
                val selectedDay = day
                MuseCapsuleButton(
                    text = selectedDay?.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM))
                        ?: stringResource(R.string.memory_audit_select_date),
                    onClick = {
                        val initial = selectedDay ?: LocalDate.now(zone)
                        DatePickerDialog(context, { _, year, month, date -> day = LocalDate.of(year, month + 1, date) },
                            initial.year, initial.monthValue - 1, initial.dayOfMonth,
                        ).apply { datePicker.maxDate = System.currentTimeMillis() }.show()
                    },
                    fillWidth = false,
                    variant = IosCapsuleButtonVariant.Secondary,
                )
                if (selectedDay != null) {
                    val endOfDay = selectedDay.plusDays(1).atStartOfDay(zone).toInstant().minusNanos(1)
                    val version = inspection.recordedVersionAt(minOf(endOfDay, Instant.now()))
                    Text(
                        version?.content ?: stringResource(R.string.memory_audit_date_unknown),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                for (revision in inspection.revisions) {
                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
                        val time = runCatching {
                            DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
                                .withZone(zone).format(Instant.parse(revision.changedAt))
                        }.getOrDefault(revision.changedAt)
                        Text(time, style = MaterialTheme.typography.labelSmall)
                        if (revision.changesContent()) {
                            if (revision.oldContent.isNotBlank()) Text("− ${revision.oldContent}", style = MaterialTheme.typography.bodySmall)
                            Text("+ ${revision.newContent}", style = MaterialTheme.typography.bodyMedium)
                            if (revision.oldContent.isNotBlank() && revision.oldContent != fact.fact) {
                                MuseCapsuleButton(
                                    text = stringResource(R.string.memory_audit_restore_before),
                                    onClick = { onRevert(revision.id) },
                                    fillWidth = false,
                                    variant = IosCapsuleButtonVariant.Secondary,
                                )
                            }
                        } else if (revision.reason == "conflict_resolved") {
                            Text(stringResource(R.string.memory_audit_conflict_choice, revision.newContent), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    MuseDivider()
                }
            }
        }
    }
}
