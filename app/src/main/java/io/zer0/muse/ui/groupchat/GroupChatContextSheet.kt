package io.zer0.muse.ui.groupchat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import io.zer0.muse.R
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.groupchat.GroupChatEntity
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseBottomSheet
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseSwitch
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.surface.MuseListItem
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import kotlinx.coroutines.launch
import java.util.UUID

private enum class ContextEditor { DOCUMENT, MEMBER_NOTE, MEMORY }

internal const val GROUP_DOCUMENT_TITLE_FIELD = "group-document-title"
internal const val GROUP_DOCUMENT_BODY_FIELD = "group-document-body"
internal const val GROUP_MEMBER_NOTE_FIELD = "group-member-note"

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun GroupChatContextSheet(
    chat: GroupChatEntity,
    members: List<AssistantEntity>,
    viewModel: GroupChatViewModel,
    knownMembers: Map<String, AssistantEntity> = members.associateBy { it.id },
    onDismiss: () -> Unit,
) {
    val documents = remember(chat.id, chat.sharedDocsJson) { viewModel.parseSharedDocs(chat) }
    val notes = remember(chat.id, chat.memberPrivateContextJson) { viewModel.parseMemberPrivateContext(chat) }
    var title by rememberSaveable(chat.id) { mutableStateOf("") }
    var body by rememberSaveable(chat.id) { mutableStateOf("") }
    var draftDocumentId by rememberSaveable(chat.id) { mutableStateOf<String?>(null) }
    var editingMember by rememberSaveable(chat.id) { mutableStateOf<String?>(null) }
    var noteDraft by rememberSaveable(chat.id) { mutableStateOf("") }
    var previewDocument by rememberSaveable(chat.id) { mutableStateOf<String?>(null) }
    var deletingDocument by rememberSaveable(chat.id) { mutableStateOf<String?>(null) }
    var clearingFormer by rememberSaveable(chat.id) { mutableStateOf<String?>(null) }
    var clearingMember by rememberSaveable(chat.id) { mutableStateOf<String?>(null) }
    var saving by remember(chat.id) { mutableStateOf<ContextEditor?>(null) }
    var failed by rememberSaveable(chat.id) { mutableStateOf<ContextEditor?>(null) }
    val scope = rememberCoroutineScope()

    fun save(editor: ContextEditor, persist: suspend () -> Boolean, onSaved: () -> Unit) {
        if (saving != null) return
        saving = editor
        failed = null
        scope.launch {
            try {
                if (persist()) onSaved() else failed = editor
            } finally {
                saving = null
            }
        }
    }

    MuseBottomSheet(
        onDismissRequest = { if (saving == null) onDismiss() },
        canDismiss = { saving == null },
        headerContent = {
            Ui106GroupHeading(
                text = stringResource(R.string.groupchat_tool_context),
                modifier = Modifier.padding(bottom = MusePaddings.contentGap),
            )
        },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.groupchat_memory_switch),
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                MuseSwitch(
                    checked = !chat.ignoreMemory,
                    onCheckedChange = if (saving == null) {
                        { enabled -> save(ContextEditor.MEMORY, { viewModel.setChatMemoryEnabled(chat.id, enabled) }) {} }
                    } else {
                        null
                    },
                    contentDescription = stringResource(R.string.groupchat_memory_switch),
                )
            }
            if (failed == ContextEditor.MEMORY) ContextSaveError()
            HorizontalDivider(thickness = MuseBorderWidth.hairline)
            ContextHeading(R.string.groupchat_context_shared_docs, R.string.ui106_group_docs_scope)
            if (documents.isEmpty()) {
                Text(
                    stringResource(R.string.groupchat_context_no_docs),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (documents.isNotEmpty()) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MuseShapes.medium,
                    color = MaterialTheme.colorScheme.surfaceContainer,
                ) {
                    Column {
                        documents.forEachIndexed { index, document ->
                            if (index > 0) HorizontalDivider(thickness = MuseBorderWidth.hairline)
                            MuseListItem(
                                modifier = Modifier.testTag("ui106-group-document-${document.id}"),
                                onClick = if (saving == null) ({ previewDocument = document.id }) else null,
                                headlineContent = { Text(document.title) },
                                supportingContent = {
                                    Text(stringResource(R.string.groupchat_context_doc_chars, document.content.length))
                                },
                                leadingContent = {
                                    Icon(MuseIcons.fileText, contentDescription = null, modifier = Modifier.size(MuseIconSizes.icon))
                                },
                            )
                        }
                    }
                }
            }
            MuseTextField(
                value = title,
                onValueChange = {
                    title = it
                    draftDocumentId = null
                },
                enabled = saving == null,
                label = { Text(stringResource(R.string.groupchat_context_doc_title)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().testTag(GROUP_DOCUMENT_TITLE_FIELD),
            )
            MuseTextField(
                value = body,
                onValueChange = {
                    body = it
                    draftDocumentId = null
                },
                enabled = saving == null,
                label = { Text(stringResource(R.string.groupchat_context_doc_content)) },
                minLines = 3,
                maxLines = 6,
                modifier = Modifier.fillMaxWidth().testTag(GROUP_DOCUMENT_BODY_FIELD),
            )
            if (failed == ContextEditor.DOCUMENT) ContextSaveError()
            MuseCapsuleButton(
                text = stringResource(R.string.groupchat_context_add_doc),
                enabled = saving == null && title.isNotBlank() && body.isNotBlank(),
                loading = saving == ContextEditor.DOCUMENT,
                onClick = {
                    val docId = draftDocumentId ?: UUID.randomUUID().toString().also { draftDocumentId = it }
                    val submittedTitle = title
                    val submittedBody = body
                    save(ContextEditor.DOCUMENT, { viewModel.addSharedDoc(chat.id, submittedTitle, submittedBody, docId) }) {
                        title = ""
                        body = ""
                        draftDocumentId = null
                    }
                },
                variant = IosCapsuleButtonVariant.Secondary,
                fillWidth = false,
                modifier = Modifier.align(Alignment.End),
            )

            HorizontalDivider(thickness = MuseBorderWidth.hairline)
            ContextHeading(R.string.groupchat_context_private_context, R.string.ui106_group_notes_scope)
            if (members.isEmpty()) {
                Text(
                    stringResource(R.string.groupchat_no_members),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            val former = if (notes.isEmpty()) emptySet() else notes.keys - viewModel.parseMemberIds(chat).toSet()
            LaunchedEffect(former) {
                if (clearingFormer?.let { it !in former } == true) clearingFormer = null
            }
            former.forEach { id ->
                val name = knownMembers[id]?.let { "${it.name} ($id)" } ?: id
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(R.string.groupchat_former_member, name),
                        modifier = Modifier.weight(1f),
                        maxLines = 3,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    )
                    MuseCapsuleButton(
                        text = stringResource(R.string.groupchat_context_clear),
                        onClick = { clearingFormer = id },
                        enabled = saving == null,
                        variant = IosCapsuleButtonVariant.Text,
                        fillWidth = false,
                    )
                }
                if (clearingFormer == id) {
                    ContextRemoveDialog(
                        title = stringResource(R.string.groupchat_context_clear_note_title),
                        target = name,
                        confirm = stringResource(R.string.groupchat_context_clear),
                        onDismiss = { clearingFormer = null },
                        onRemove = { viewModel.clearFormerMemberContext(chat.id, id) },
                    )
                }
            }
            members.forEachIndexed { index, member ->
                if (index > 0) HorizontalDivider(thickness = MuseBorderWidth.hairline)
                val savedNote = notes[member.id].orEmpty()
                val editing = editingMember == member.id
                Column(
                    modifier = Modifier.padding(MusePaddings.itemGap),
                    verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(member.name, style = MaterialTheme.typography.bodyLarge)
                            Text(
                                stringResource(
                                    if (savedNote.isNotBlank()) {
                                        R.string.groupchat_context_private_context_set
                                    } else {
                                        R.string.groupchat_context_private_context_empty
                                    },
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (!editing) {
                            MuseCapsuleButton(
                                text = stringResource(R.string.common_edit),
                                enabled = saving == null && (editingMember == null || members.none { it.id == editingMember }),
                                onClick = {
                                    editingMember = member.id
                                    noteDraft = savedNote
                                    failed = null
                                },
                                variant = IosCapsuleButtonVariant.Text,
                                fillWidth = false,
                            )
                        }
                    }
                    if (editing) {
                        MuseTextField(
                            value = noteDraft,
                            onValueChange = { noteDraft = it },
                            enabled = saving == null,
                            label = { Text(stringResource(R.string.groupchat_context_private_context)) },
                            minLines = 2,
                            maxLines = 6,
                            modifier = Modifier.fillMaxWidth().testTag(GROUP_MEMBER_NOTE_FIELD),
                        )
                        if (failed == ContextEditor.MEMBER_NOTE) ContextSaveError()
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(MusePaddings.tightGap, Alignment.End),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            if (savedNote.isNotBlank()) {
                                MuseCapsuleButton(
                                    text = stringResource(R.string.groupchat_context_clear),
                                    enabled = saving == null,
                                    onClick = { clearingMember = member.id },
                                    variant = IosCapsuleButtonVariant.Text,
                                    fillWidth = false,
                                )
                            }
                            MuseCapsuleButton(
                                text = stringResource(R.string.common_cancel),
                                enabled = saving == null,
                                onClick = {
                                    editingMember = null
                                    noteDraft = ""
                                    failed = null
                                },
                                variant = IosCapsuleButtonVariant.Text,
                                fillWidth = false,
                            )
                            MuseCapsuleButton(
                                text = stringResource(R.string.common_save),
                                enabled = saving == null && noteDraft.isNotBlank(),
                                loading = saving == ContextEditor.MEMBER_NOTE,
                                onClick = {
                                    val submitted = noteDraft
                                    save(ContextEditor.MEMBER_NOTE, {
                                        viewModel.setMemberPrivateContext(chat.id, member.id, submitted)
                                    }) {
                                        editingMember = null
                                        noteDraft = ""
                                    }
                                },
                                variant = IosCapsuleButtonVariant.Secondary,
                                fillWidth = false,
                            )
                        }
                    }
                }
            }
        }
    }

    val preview = documents.firstOrNull { it.id == previewDocument }
    if (preview != null) {
        MuseDialog(
            title = preview.title,
            onDismissRequest = { previewDocument = null },
            content = { SelectionContainer { Text(preview.content, style = MaterialTheme.typography.bodyMedium) } },
            confirmText = stringResource(R.string.common_close),
            onConfirm = { previewDocument = null },
            dismissText = stringResource(R.string.common_delete),
            onDismiss = {
                previewDocument = null
                deletingDocument = preview.id
            },
        )
    }
    val deleting = documents.firstOrNull { it.id == deletingDocument }
    if (deleting != null) {
        ContextRemoveDialog(
            title = stringResource(R.string.groupchat_context_delete_doc_title),
            target = deleting.title,
            confirm = stringResource(R.string.common_delete),
            onDismiss = { deletingDocument = null },
            onRemove = { viewModel.removeSharedDoc(chat.id, deleting.id) },
        )
    }
    val clearing = members.firstOrNull { it.id == clearingMember }
    if (clearing != null) {
        ContextRemoveDialog(
            title = stringResource(R.string.groupchat_context_clear_note_title),
            target = clearing.name,
            confirm = stringResource(R.string.groupchat_context_clear),
            onDismiss = { clearingMember = null },
            onRemove = {
                if (viewModel.setMemberPrivateContext(chat.id, clearing.id, "")) {
                    editingMember = null
                    noteDraft = ""
                    failed = null
                    true
                } else {
                    false
                }
            },
        )
    }
}

@Composable
private fun ContextHeading(@androidx.annotation.StringRes title: Int, @androidx.annotation.StringRes description: Int) {
    Column(verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap)) {
        Ui106GroupHeading(stringResource(title))
        Text(
            stringResource(description),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun ContextSaveError() {
    Text(
        stringResource(R.string.common_save_failed),
        color = MaterialTheme.colorScheme.error,
        style = MaterialTheme.typography.bodySmall,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
    )
}

@Composable
private fun ContextRemoveDialog(title: String, target: String, confirm: String, onDismiss: () -> Unit, onRemove: suspend () -> Boolean) {
    GroupChatManagementDialog(
        title = title,
        confirmText = confirm,
        destructive = true,
        failureText = R.string.groupchat_context_remove_failed,
        onDismiss = onDismiss,
        onSubmit = { if (onRemove()) GroupChatFormResult.SAVED else GroupChatFormResult.FAILED },
        content = { Text(target, style = MaterialTheme.typography.bodyMedium) },
    )
}
