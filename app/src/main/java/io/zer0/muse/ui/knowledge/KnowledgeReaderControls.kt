package io.zer0.muse.ui.knowledge

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import io.zer0.muse.R
import io.zer0.muse.ui.common.MuseFloatingActionItem
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.MuseChip
import io.zer0.muse.ui.common.form.MuseChipRole
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.form.MuseTwoPageTabs
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSpacing

@Composable
internal fun KnowledgeReaderContents(
    text: KnowledgeReaderText,
    marks: List<KnowledgeReaderMark>,
    onJump: (Int) -> Unit,
    onEdit: (KnowledgeReaderMark) -> Unit,
    onDelete: (KnowledgeReaderMark) -> Unit,
    onDismiss: () -> Unit,
) {
    var selectedTab by remember { mutableIntStateOf(0) }
    MuseDialog(
        title = stringResource(R.string.ui107_reader_contents),
        onDismissRequest = onDismiss,
        dismissText = stringResource(R.string.common_close),
        scrollContent = false,
        content = {
            MuseTwoPageTabs(
                first = stringResource(R.string.ui107_reader_sections),
                second = stringResource(R.string.ui107_reader_marks),
                selectedIndex = selectedTab,
                onSelect = { selectedTab = it },
            )
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = MusePaddings.dialogContentMaxHeight)) {
                if (selectedTab == 0) {
                    itemsIndexed(text.anchors, key = { _, anchor -> anchor.offset }) { index, anchor ->
                        val label = anchor.label ?: citationPositionLabel(anchor.locator)
                            ?: stringResource(R.string.ui107_reader_section_number, index + 1)
                        val excerpt = text.body.substring(anchor.offset, minOf(anchor.end, anchor.offset + 100))
                            .lineSequence().firstOrNull { it.isNotBlank() }.orEmpty()
                        Ui106ReaderEntry(
                            onOpen = { onJump(anchor.offset) },
                            leading = { },
                            content = {
                                Text(label, style = MaterialTheme.typography.bodyMedium)
                                if (anchor.label == null && excerpt.isNotBlank()) {
                                    Text(excerpt, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                }
                            },
                            actions = emptyList(),
                        )
                    }
                } else if (marks.isEmpty()) {
                    item { Ui106ReaderNotice(stringResource(R.string.ui107_reader_marks_empty)) }
                } else {
                    items(marks, key = { "${it.start}:${it.end}:${it.kind.name}" }) { mark ->
                        KnowledgeReaderMarkRow(text, mark, onJump, onEdit, onDelete)
                    }
                }
            }
        },
    )
}

@Composable
private fun KnowledgeReaderMarkRow(
    text: KnowledgeReaderText,
    mark: KnowledgeReaderMark,
    onJump: (Int) -> Unit,
    onEdit: (KnowledgeReaderMark) -> Unit,
    onDelete: (KnowledgeReaderMark) -> Unit,
) {
    Ui106ReaderEntry(
        onOpen = { onJump(mark.start) },
        leading = { },
        content = {
            Text(stringResource(mark.kind.label), style = MaterialTheme.typography.labelMedium)
            Text(text.body.substring(mark.start, mark.end), maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (mark.note.isNotEmpty()) {
                Text(mark.note, style = MaterialTheme.typography.bodySmall, maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
        },
        actions = buildList {
            if (mark.kind == KnowledgeReaderMarkKind.NOTE) {
                add(MuseFloatingActionItem(
                    "editReaderNote", MuseIcons.edit, stringResource(R.string.ui107_reader_edit_note), onClick = { onEdit(mark) },
                ))
            }
            add(MuseFloatingActionItem(
                "deleteReaderMark", MuseIcons.trash, stringResource(R.string.common_delete),
                destructive = true, onClick = { onDelete(mark) },
            ))
        },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun KnowledgeReaderMarkDialog(
    pageText: String,
    pageStart: Int,
    editing: KnowledgeReaderMark?,
    saving: Boolean,
    failed: Boolean,
    onSave: (KnowledgeReaderMark) -> Unit,
    onDismiss: () -> Unit,
) {
    var kind by remember(editing) { mutableStateOf(editing?.kind ?: KnowledgeReaderMarkKind.HIGHLIGHT) }
    var note by remember(editing) { mutableStateOf(editing?.note.orEmpty()) }
    var selection by remember(pageText) { mutableStateOf(TextFieldValue(pageText)) }
    val mark = editing ?: readerSelectedMark(pageText, pageStart, selection.selection.min, selection.selection.max, kind)
    MuseDialog(
        title = stringResource(if (editing == null) R.string.ui107_reader_select else R.string.ui107_reader_edit_note),
        onDismissRequest = onDismiss,
        confirmText = stringResource(R.string.common_save),
        confirmEnabled = !saving && mark != null && (kind != KnowledgeReaderMarkKind.NOTE || note.isNotBlank()),
        onConfirm = { mark?.let { onSave(it.copy(note = note.trim().takeIf { kind == KnowledgeReaderMarkKind.NOTE }.orEmpty())) } },
        content = {
            Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                if (editing == null) {
                    BasicTextField(
                        value = selection,
                        onValueChange = { selection = selection.copy(selection = it.selection) },
                        readOnly = true,
                        textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                        modifier = Modifier.fillMaxWidth().heightIn(max = MusePaddings.dialogContentMaxHeight / 2)
                            .testTag("ui107_reader_mark_selection"),
                    )
                    if (!selection.selection.collapsed && mark == null) {
                        Ui106ReaderNotice(stringResource(R.string.ui107_reader_selection_limit, KNOWLEDGE_READER_MAX_SELECTION))
                    }
                    FlowRow(
                        modifier = Modifier.selectableGroup(),
                        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                        verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                    ) {
                        KnowledgeReaderMarkKind.entries.forEach { item ->
                            MuseChip(
                                chipRole = MuseChipRole.RadioButton,
                                selected = kind == item,
                                onClick = { kind = item },
                                label = stringResource(item.label),
                            )
                        }
                    }
                }
                if (kind == KnowledgeReaderMarkKind.NOTE) {
                    MuseTextField(
                        value = note,
                        onValueChange = { if (it.length <= KNOWLEDGE_READER_MAX_NOTE) note = it },
                        label = { Text(stringResource(R.string.ui107_reader_note)) },
                        minLines = 2,
                        maxLines = 4,
                        enabled = !saving,
                    )
                }
                if (failed) Ui106ReaderNotice(stringResource(R.string.common_save_failed), isError = true)
            }
        },
    )
}

@Composable
internal fun KnowledgeReaderPreferences(
    typeSize: KnowledgeReaderTypeSize,
    saving: Boolean,
    failed: Boolean,
    onSave: (KnowledgeReaderTypeSize) -> Unit,
    onDismiss: () -> Unit,
) {
    var desiredSize by remember(typeSize) { mutableStateOf(typeSize) }
    MuseDialog(
        title = stringResource(R.string.ui107_reader_preferences),
        onDismissRequest = onDismiss,
        confirmText = stringResource(R.string.common_save),
        confirmEnabled = !saving && desiredSize != typeSize,
        onConfirm = { onSave(desiredSize) },
        content = {
            Column(Modifier.selectableGroup().fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                KnowledgeReaderTypeSize.entries.forEach { item ->
                    val title = when (item) {
                        KnowledgeReaderTypeSize.SMALL -> R.string.ui107_reader_type_small
                        KnowledgeReaderTypeSize.STANDARD -> R.string.ui107_reader_type_standard
                        KnowledgeReaderTypeSize.LARGE -> R.string.ui107_reader_type_large
                    }
                    MuseChip(
                        chipRole = MuseChipRole.RadioButton,
                        selected = item == desiredSize,
                        onClick = { desiredSize = item },
                        label = stringResource(title),
                    )
                }
                if (failed) Ui106ReaderNotice(stringResource(R.string.common_save_failed), isError = true)
            }
        },
    )
}

internal val KnowledgeReaderMarkKind.label: Int
    get() = when (this) {
        KnowledgeReaderMarkKind.HIGHLIGHT -> R.string.ui107_reader_highlight
        KnowledgeReaderMarkKind.NOTE -> R.string.ui107_reader_note
        KnowledgeReaderMarkKind.FAVORITE -> R.string.ui107_reader_favorite
    }
