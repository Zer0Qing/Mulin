package io.zer0.muse.ui.quicknotes

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import io.zer0.muse.R
import io.zer0.muse.data.quicknote.QuickNoteEntity
import io.zer0.muse.ui.common.form.MuseChip
import io.zer0.muse.ui.common.form.MuseChipRole
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.navigation.MuseTopBar
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.common.surface.MusePageScaffold
import io.zer0.muse.ui.markdown.MarkdownText
import io.zer0.muse.ui.settings.SettingsFormScaffold
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing

@Composable
internal fun Ui106QuickNoteCapture(value: String, onValueChange: (String) -> Unit, onSave: () -> Unit, saving: Boolean) {
    Surface(color = MaterialTheme.colorScheme.surface, modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.padding(horizontal = MusePaddings.screen, vertical = MuseSpacing.sm),
            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MuseTextField(
                value = value,
                onValueChange = onValueChange,
                placeholder = { Text(stringResource(R.string.quick_notes_input_hint)) },
                maxLines = 3,
                enabled = !saving,
                modifier = Modifier.weight(1f),
            )
            if (saving) {
                MuseSpinner()
            } else {
                MuseTactileButton(
                    icon = MuseIcons.send,
                    contentDescription = stringResource(R.string.common_save),
                    enabled = value.isNotBlank(),
                    onClick = onSave,
                    size = MuseIconSizes.touchTarget,
                )
            }
        }
    }
}

@Composable
internal fun Ui106QuickNoteCard(
    note: QuickNoteEntity,
    now: Long,
    reminderFailed: Boolean,
    onOpen: () -> Unit,
    onMore: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        onClick = onOpen,
        color = if (note.pinned) colors.surfaceContainer else colors.surface,
        shape = MuseShapes.small,
        border = BorderStroke(MuseBorderWidth.hairline, colors.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            Modifier.padding(MusePaddings.cardInner),
            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
            verticalAlignment = Alignment.Top,
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
                Text(
                    text = note.title,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (note.encrypted || note.content.isNotBlank()) {
                    Text(
                        text = if (note.encrypted) stringResource(R.string.quick_notes_encrypt_placeholder) else note.content,
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Ui106QuickNoteMetadata(note, now, reminderFailed, compact = true)
            }
            MuseTactileButton(
                icon = MuseIcons.moreVertical,
                onClick = onMore,
                contentDescription = stringResource(R.string.quick_notes_more),
                size = MuseIconSizes.touchTarget,
            )
        }
    }
}

@Composable
internal fun Ui106QuickNoteDetail(
    note: QuickNoteEntity,
    now: Long,
    reminderFailed: Boolean,
    onBack: () -> Unit,
    onEdit: () -> Unit,
    onMore: () -> Unit,
    updatingChecklist: Boolean,
    onChecklistChange: (String) -> Unit,
    noteActions: @Composable () -> Unit,
) {
    BackHandler(onBack = onBack)
    MusePageScaffold(
        topBar = {
            MuseTopBar(
                title = stringResource(R.string.ui106_files_note_detail),
                onBack = onBack,
                actions = {
                    MuseTactileButton(
                        icon = MuseIcons.edit,
                        contentDescription = stringResource(R.string.common_edit),
                        onClick = onEdit,
                        enabled = !updatingChecklist,
                    )
                    MuseTactileButton(
                        icon = MuseIcons.moreVertical,
                        contentDescription = stringResource(R.string.quick_notes_more),
                        onClick = onMore,
                        enabled = !updatingChecklist,
                    )
                },
            )
        },
        containerColor = MaterialTheme.colorScheme.background,
    ) { insets ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(insets)
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(MusePaddings.screen),
            verticalArrangement = Arrangement.spacedBy(MuseSpacing.lg),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                Ui106QuickNoteMetadata(note, now, reminderFailed, compact = false)
                Text(note.title, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.semantics { heading() })
            }
            if (note.encrypted) {
                Text(stringResource(R.string.quick_notes_edit_encrypted))
            } else if (note.content.isNotBlank()) {
                SelectionContainer {
                    if (note.contentType == "markdown") {
                        Ui106QuickNoteMarkdown(
                            note = note,
                            enabled = !updatingChecklist,
                            onChange = onChecklistChange,
                        )
                    } else {
                        Text(note.content, style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
            noteActions()
        }
    }
}

@Composable
private fun Ui106QuickNoteMetadata(note: QuickNoteEntity, now: Long, reminderFailed: Boolean, compact: Boolean) {
    val attachments = remember(note.attachmentsJson) { QuickNotesViewModel.parseAttachments(note.attachmentsJson) }
    val timestamp = formatNoteTime(note.updatedAt, now)
    val status = listOfNotNull(
        stringResource(R.string.memory_card_pinned_badge).takeIf { note.pinned },
        note.folder.takeIf(String::isNotBlank),
        timestamp.takeIf(String::isNotBlank),
        if (attachments.isEmpty()) null else stringResource(R.string.quick_notes_attachment_count, attachments.size),
    )
    Text(
        text = status.joinToString(" · "),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = if (compact) 2 else Int.MAX_VALUE,
        overflow = TextOverflow.Ellipsis,
    )
    if (note.reminderAt > 0) {
        Text(
            text = if (reminderFailed) stringResource(R.string.notes_reminder_failed) else formatReminderAt(note.reminderAt),
            style = MaterialTheme.typography.bodySmall,
            color = if (reminderFailed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    if (note.tags.isNotEmpty()) {
        Text(
            text = note.tags.joinToString("  #", prefix = "#"),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = if (compact) 2 else Int.MAX_VALUE,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun QuickNoteDialog(
    existing: QuickNoteEntity?,
    saving: Boolean,
    onDismiss: () -> Unit,
    onSave: (String, String, List<String>, String) -> Unit,
    knownTags: List<String> = emptyList(),
) {
    val originalTitle = existing?.title.orEmpty()
    val originalBody = existing?.takeUnless { it.encrypted }?.content.orEmpty()
    val originalTags = existing?.tags?.joinToString(",").orEmpty()
    val originalMarkdown = existing?.contentType == "markdown"
    var title by rememberSaveable(existing?.id) { mutableStateOf(originalTitle) }
    var body by rememberSaveable(existing?.id) { mutableStateOf(originalBody) }
    var tags by rememberSaveable(existing?.id) { mutableStateOf(originalTags) }
    var markdown by rememberSaveable(existing?.id) { mutableStateOf(originalMarkdown) }
    var preview by rememberSaveable(existing?.id) { mutableStateOf(false) }
    var showKnownTags by rememberSaveable(existing?.id) { mutableStateOf(false) }
    var invalidTitle by rememberSaveable(existing?.id) { mutableStateOf(false) }
    val encrypted = existing?.encrypted == true
    val dirty = title != originalTitle || body != originalBody || tags != originalTags || markdown != originalMarkdown
    val pickedTags = tags.split(',').map(String::trim).filter(String::isNotEmpty)
    SettingsFormScaffold(
        title = stringResource(if (existing == null) R.string.quick_notes_new else R.string.quick_notes_edit_title),
        dirty = dirty,
        saving = saving,
        onDismiss = onDismiss,
        onRequestBack = if (saving) ({}) else null,
        onSave = {
            if (title.isBlank()) {
                invalidTitle = true
            } else {
                onSave(title.trim(), body.trim(), pickedTags, if (markdown) "markdown" else "plain")
            }
        },
        body = {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .testTag("ui106-files-note-editor")
                    .verticalScroll(rememberScrollState())
                    .padding(MusePaddings.screen),
                verticalArrangement = Arrangement.spacedBy(MuseSpacing.md),
            ) {
                MuseTextField(
                    value = title,
                    onValueChange = {
                        title = it
                        invalidTitle = false
                    },
                    label = { Text(stringResource(R.string.quick_notes_title_label)) },
                    enabled = !saving,
                    maxLines = 3,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (invalidTitle) {
                    Text(
                        text = stringResource(R.string.quick_notes_error_required),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                if (existing != null) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                        MuseChip(
                            selected = markdown,
                            onClick = { markdown = !markdown },
                            label = stringResource(R.string.quick_notes_toggle_markdown),
                            enabled = !saving,
                            modifier = Modifier.heightIn(min = MuseIconSizes.touchTarget),
                        )
                        if (markdown && !encrypted) {
                            MuseChip(
                                chipRole = MuseChipRole.Button,
                                selected = preview,
                                onClick = { preview = !preview },
                                label = stringResource(if (preview) R.string.common_edit else R.string.quick_notes_markdown_preview),
                                enabled = !saving,
                                modifier = Modifier.heightIn(min = MuseIconSizes.touchTarget),
                            )
                        }
                    }
                }
                when {
                    encrypted -> Text(stringResource(R.string.quick_notes_edit_encrypted))
                    markdown && preview -> MarkdownText(
                        text = body,
                        modifier = Modifier.fillMaxWidth(),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    else -> MuseTextField(
                        value = body,
                        onValueChange = { body = it },
                        label = { Text(stringResource(R.string.quick_notes_content_label)) },
                        minLines = 3,
                        maxLines = 10,
                        enabled = !saving,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                MuseTextField(
                    value = tags,
                    onValueChange = { tags = it },
                    label = { Text(stringResource(R.string.quick_notes_tags_label)) },
                    enabled = !saving,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (knownTags.isNotEmpty()) {
                    MuseChip(
                        chipRole = MuseChipRole.Button,
                        selected = showKnownTags,
                        onClick = { showKnownTags = !showKnownTags },
                        label = stringResource(R.string.ui106_files_choose_tags),
                        enabled = !saving,
                        modifier = Modifier.heightIn(min = MuseIconSizes.touchTarget),
                    )
                }
                if (showKnownTags) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                        verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                    ) {
                        knownTags.forEach { tag ->
                            MuseChip(
                                selected = tag in pickedTags,
                                onClick = {
                                    tags = if (tag in pickedTags) (pickedTags - tag).joinToString(",")
                                    else (pickedTags + tag).joinToString(",")
                                },
                                label = tag,
                                enabled = !saving,
                                modifier = Modifier.heightIn(min = MuseIconSizes.touchTarget),
                            )
                        }
                    }
                }
            }
        },
    )
}
