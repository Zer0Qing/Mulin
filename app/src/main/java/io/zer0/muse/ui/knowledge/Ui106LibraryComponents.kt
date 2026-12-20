package io.zer0.muse.ui.knowledge

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import coil.compose.AsyncImage
import io.zer0.muse.R
import io.zer0.muse.data.knowledge.KnowledgeBaseEntity
import io.zer0.muse.data.knowledge.KnowledgeDocEntity
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseAnchoredMenu
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.settings.ConfirmDeleteDialog
import io.zer0.muse.ui.common.surface.MuseListItem
import io.zer0.muse.ui.theme.MuseButtonSize
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import java.io.File

@Composable
internal fun Ui106LibraryHeading(label: String, modifier: Modifier = Modifier) {
    Text(
        text = label,
        style = MaterialTheme.typography.titleMedium,
        modifier = modifier.semantics { heading() },
    )
}

@Composable
internal fun Ui106LibraryRecent(
    document: KnowledgeDocEntity,
    libraryName: String,
    onOpen: (File?) -> Unit,
) {
    val cover = rememberKnowledgeCover(document, null).file
    Surface(
        onClick = { onOpen(cover) },
        modifier = Modifier.fillMaxWidth().testTag("ui106_library_recent"),
        shape = MuseShapes.extraLarge,
        color = MaterialTheme.colorScheme.surface,
    ) {
        Row(
            Modifier.heightIn(min = MuseIconSizes.touchTarget).padding(MuseSpacing.md),
            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.md),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Ui106LibraryDocCover(document, cover)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
                Text(
                    document.title,
                    modifier = Modifier.knowledgeReaderBounds(document.id, "title"),
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
                if (libraryName.isNotBlank()) LibraryLocationText(libraryName)
            }
            Icon(MuseIcons.chevronRight, contentDescription = null, modifier = Modifier.size(MuseIconSizes.iconSmall))
        }
    }
}

@Composable
internal fun Ui106LibraryShelfTile(
    library: KnowledgeBaseEntity,
    actions: KbRowActions,
    indexing: Boolean,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        shape = MuseShapes.extraLarge,
        color = MaterialTheme.colorScheme.surface,
    ) {
        Column(Modifier.padding(bottom = MuseSpacing.xs)) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    Modifier.weight(1f)
                        .clickable(role = Role.Button, onClick = actions.onOpen)
                        .heightIn(min = MuseIconSizes.touchTarget)
                        .padding(start = MuseSpacing.md, top = MuseSpacing.sm, bottom = MuseSpacing.sm),
                    horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        MuseIcons.book,
                        contentDescription = null,
                        modifier = Modifier.size(MuseIconSizes.iconMedium),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xxs)) {
                        Text(
                            library.name,
                            style = MaterialTheme.typography.bodyLarge,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            stringResource(R.string.kb_manage_doc_count, library.docCount),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Ui106LibraryRowActions(library, actions, indexing, includeImport = false)
            }
            MuseCapsuleButton(
                text = stringResource(R.string.ui110_library_add_material),
                onClick = actions.onAddDocument,
                modifier = Modifier.padding(horizontal = MuseSpacing.sm).heightIn(min = MuseIconSizes.touchTarget),
                variant = IosCapsuleButtonVariant.Text,
                leadingIcon = MuseIcons.plus,
                fillWidth = false,
                size = MuseButtonSize.Compact,
                labelMaxLines = 2,
            )
        }
    }
}

@Composable
internal fun Ui106LibraryListRow(library: KnowledgeBaseEntity, actions: KbRowActions, indexing: Boolean) {
    Row(
        Modifier.fillMaxWidth().clip(MuseShapes.medium).background(MaterialTheme.colorScheme.surface)
            .clickable(role = Role.Button, onClick = actions.onOpen)
            .padding(start = MuseSpacing.md),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
    ) {
        Icon(MuseIcons.book, contentDescription = null, modifier = Modifier.size(MuseIconSizes.iconMedium))
        Column(
            Modifier.weight(1f).padding(vertical = MuseSpacing.sm),
            verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
        ) {
            Text(library.name, style = MaterialTheme.typography.bodyLarge, maxLines = 3, overflow = TextOverflow.Ellipsis)
            Text(
                stringResource(R.string.kb_manage_doc_count, library.docCount),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (library.description.isNotBlank()) {
                Text(
                    library.description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Ui106LibraryRowActions(library, actions, indexing)
    }
}

@Composable
private fun Ui106LibraryRowActions(
    library: KnowledgeBaseEntity,
    actions: KbRowActions,
    indexing: Boolean,
    includeImport: Boolean = true,
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        MuseTactileButton(
            icon = MuseIcons.moreVertical,
            onClick = { expanded = true },
            contentDescription = stringResource(R.string.kb_manage_more_actions, library.name),
            iconSize = MuseIconSizes.iconMedium,
        )
        MuseAnchoredMenu(expanded, onDismissRequest = { expanded = false }, alignEnd = true) {
            if (includeImport) {
                MuseListItem(
                    onClick = {
                        expanded = false
                        actions.onAddDocument()
                    },
                    headlineContent = { Text(stringResource(R.string.kb_manage_add_doc)) },
                )
            }
            MuseListItem(
                onClick = {
                    expanded = false
                    actions.onEdit()
                },
                headlineContent = { Text(stringResource(R.string.kb_manage_edit)) },
            )
            MuseListItem(
                onClick = {
                    expanded = false
                    actions.onReindex()
                },
                headlineContent = {
                    Text(stringResource(if (indexing) R.string.knowledge_index_progress else R.string.kb_reindex_all))
                },
            )
            if (library.id != "default") {
                MuseListItem(
                    onClick = {
                        expanded = false
                        actions.onDelete()
                    },
                    headlineContent = { Text(stringResource(R.string.common_delete), color = MaterialTheme.colorScheme.error) },
                )
            }
        }
    }
}

@Composable
internal fun Ui106LibraryFolderRow(title: String, documentCount: Int, onOpen: () -> Unit, onRename: () -> Unit, onDelete: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(MuseShapes.medium).background(MaterialTheme.colorScheme.surface)
            .clickable(role = Role.Button, onClick = onOpen)
            .padding(start = MuseSpacing.md),
        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(MuseIcons.folder, contentDescription = null, modifier = Modifier.size(MuseIconSizes.iconMedium))
        Column(Modifier.weight(1f).padding(vertical = MuseSpacing.sm)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, maxLines = 3, overflow = TextOverflow.Ellipsis)
            Text(
                stringResource(R.string.knowledge_folder_item_files, documentCount),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Row {
            MuseTactileButton(
                icon = MuseIcons.edit,
                onClick = onRename,
                contentDescription = stringResource(R.string.knowledge_folder_rename),
                iconSize = MuseIconSizes.iconMedium,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            MuseTactileButton(
                icon = MuseIcons.trash,
                onClick = onDelete,
                contentDescription = stringResource(R.string.knowledge_folder_delete),
                iconSize = MuseIconSizes.iconMedium,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun Ui106LibraryDocumentRow(
    document: KnowledgeDocEntity,
    sharedCover: File?,
    statuses: List<String>,
    problem: Boolean,
    resultLocation: String?,
    snippet: String?,
    onOpen: (File?) -> Unit,
    deletionScope: KnowledgeDocumentLoad,
    captureDelete: () -> ConfirmedDocumentDeletion?,
    onDelete: (ConfirmedDocumentDeletion, onResult: (String?) -> Unit) -> Unit,
    onStatus: (() -> Unit)? = null,
) {
    val cover = rememberKnowledgeCover(document, sharedCover).file
    var confirmation by remember(document, deletionScope, deletionScope.request) {
        mutableStateOf<ConfirmedDocumentDeletion?>(null)
    }
    val deleting = PendingDocumentDeletes.busy(document.id)
    var deleteError by remember(confirmation) { mutableStateOf<String?>(null) }
    val subdued = MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        Modifier.fillMaxWidth().clip(MuseShapes.medium).background(MaterialTheme.colorScheme.surface)
            .clickable(role = Role.Button) { onOpen(cover) }
            .heightIn(min = MuseIconSizes.touchTarget).padding(start = MuseSpacing.md),
        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Ui106LibraryDocCover(document, cover)
        Column(
            Modifier.weight(1f).padding(vertical = MuseSpacing.sm),
            verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
        ) {
            Text(
                document.title,
                modifier = Modifier.knowledgeReaderBounds(document.id, "title"),
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
            resultLocation?.let { LibraryLocationText(it) }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                verticalArrangement = Arrangement.spacedBy(MuseSpacing.xxs),
            ) {
                statuses.forEach { LibraryStatusLabel(it, problem) }
            }
            snippet?.let {
                Text(it, color = subdued, style = MaterialTheme.typography.bodySmall, maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
        }
        Row {
            onStatus?.let {
                MuseTactileButton(
                    icon = MuseIcons.info,
                    onClick = it,
                    contentDescription = stringResource(R.string.ui107_library_document_status),
                    iconSize = MuseIconSizes.iconMedium,
                    tint = subdued,
                )
            }
            MuseTactileButton(
                icon = MuseIcons.trash,
                enabled = !deleting && deletionScope.writable(deletionScope.request),
                onClick = { confirmation = captureDelete() },
                contentDescription = stringResource(R.string.common_delete),
                iconSize = MuseIconSizes.iconMedium,
                tint = subdued,
            )
        }
    }
    confirmation?.let { confirmed ->
        ConfirmDeleteDialog(
            title = stringResource(R.string.knowledge_delete_doc),
            itemName = document.title,
            deleting = deleting,
            errorMessage = deleteError,
            onConfirm = {
                if (!deleting) {
                    deleteError = null
                    onDelete(confirmed) { reason ->
                        deleteError = reason
                        if (reason == null) confirmation = null
                    }
                }
            },
            onDismiss = {
                if (!deleting) {
                    confirmation = null
                    deleteError = null
                }
            },
        )
    }
}

@Composable
private fun Ui106LibraryDocCover(document: KnowledgeDocEntity, cover: File?) {
    if (cover == null) {
        Icon(
            MuseIcons.fileText,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(MuseIconSizes.iconMedium),
        )
    } else {
        AsyncImage(
            model = rememberKnowledgeCoverRequest(cover),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.size(MuseIconSizes.touchTarget)
                .knowledgeReaderBounds(document.id, "cover").clip(MuseShapes.small),
        )
    }
}
