package io.zer0.muse.ui.knowledge

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import io.zer0.muse.R
import io.zer0.muse.data.knowledge.KnowledgeBaseEntity
import io.zer0.muse.data.knowledge.KnowledgeDocDao
import io.zer0.muse.data.knowledge.KnowledgeDocEntity
import io.zer0.muse.knowledge.domain.KnowledgeJobState
import io.zer0.muse.knowledge.ingest.KnowledgeImportResult
import io.zer0.muse.knowledge.ingest.KnowledgeImportTask
import io.zer0.muse.knowledge.ingest.ParseCoverage
import io.zer0.muse.knowledge.retrieval.allowsAssistantLookup
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.MuseSelectionSheet
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.surface.MuseDivider
import io.zer0.muse.ui.common.surface.MuseListItem
import io.zer0.muse.ui.common.surface.MuseSurface
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.semiLarge

internal enum class LibraryDocumentState(val label: Int) {
    Searchable(R.string.knowledge_import_status_available),
    Readable(R.string.ui106_library_readable),
    Unrecognized(R.string.knowledge_status_needs_recognition),
    ImportFailed(R.string.ux89_knowledge_parse_failed),
}

internal fun libraryDocumentState(document: KnowledgeDocEntity): LibraryDocumentState = when (parseCoverageOf(document.metadataJson)) {
    ParseCoverage.NO_TEXT -> LibraryDocumentState.Unrecognized
    ParseCoverage.FAILED -> LibraryDocumentState.ImportFailed
    ParseCoverage.COMPLETE, ParseCoverage.PARTIAL, null -> when {
        document.allowsAssistantLookup() && document.chunkCount > 0 && document.embeddingModel != KnowledgeDocDao.INDEX_BROKEN_SENTINEL ->
            LibraryDocumentState.Searchable
        document.content.isNotBlank() -> LibraryDocumentState.Readable
        else -> LibraryDocumentState.Unrecognized
    }
}

internal data class LibraryStatusCounts(
    val searchable: Int,
    val readable: Int,
    val unrecognized: Int,
    val importsNeedingRecognition: Int,
    val failedImports: Int,
)

internal fun libraryStatusCounts(
    documents: List<KnowledgeDocEntity>,
    tasks: List<KnowledgeImportTask>,
    libraryIds: Set<String>,
): LibraryStatusCounts {
    val states = documents.filter { !it.isInternal && it.kbId in libraryIds }.groupingBy(::libraryDocumentState).eachCount()
    val failed = tasks.sumOf { task ->
        task.details?.failed ?: if (task.state == KnowledgeJobState.FAILED && task.result != KnowledgeImportResult.NEEDS_OCR) 1 else 0
    }
    val awaitingRecognition = tasks.sumOf { task ->
        task.details?.needsOcr ?: if (task.result == KnowledgeImportResult.NEEDS_OCR) 1 else 0
    }
    return LibraryStatusCounts(
        states.getOrDefault(LibraryDocumentState.Searchable, 0),
        states.getOrDefault(LibraryDocumentState.Readable, 0),
        states.getOrDefault(LibraryDocumentState.Unrecognized, 0),
        awaitingRecognition,
        failed,
    )
}

@Composable
internal fun LibraryStatusOverview(counts: LibraryStatusCounts, onOpen: () -> Unit) {
    val problems = libraryProblemLabels(counts, includeZero = false)
    Ui106LibraryAction(
        label = stringResource(R.string.ui107_library_document_status),
        detail = problems.takeIf { it.isNotEmpty() }?.joinToString("\n"),
        icon = MuseIcons.bookOpen,
        trailingIcon = MuseIcons.chevronRight,
        onClick = onOpen,
        modifier = Modifier.fillMaxWidth().padding(vertical = MuseSpacing.sm)
            .semantics { role = Role.Button }
            .testTag("ui107_library_overview"),
    )
}

@Composable
private fun libraryProblemLabels(counts: LibraryStatusCounts, includeZero: Boolean): List<String> =
    listOf(
        R.string.library_status_unrecognized_documents_count to counts.unrecognized,
        R.string.library_status_import_sources_need_recognition_count to counts.importsNeedingRecognition,
        R.string.library_status_failed_import_sources_count to counts.failedImports,
    ).filter { (_, count) -> includeZero || count > 0 }
        .map { (label, count) -> stringResource(label, count) }

@Composable
internal fun LibraryStatusDialog(
    documents: List<KnowledgeDocEntity>,
    libraries: Map<String, KnowledgeBaseEntity>,
    counts: LibraryStatusCounts,
    onOpenDocument: (KnowledgeDocEntity) -> Unit,
    onOpenImports: () -> Unit,
    onDismiss: () -> Unit,
) {
    var filter by rememberSaveable { mutableStateOf<LibraryDocumentState?>(null) }
    var choosingFilter by remember { mutableStateOf(false) }
    val states = remember(documents) { documents.filterNot { it.isInternal }.associateWith(::libraryDocumentState) }
    val visible = remember(states, filter) {
        states.filterValues { filter == null || it == filter }.keys.sortedByDescending { it.updatedAt }
    }
    val colors = MaterialTheme.colorScheme
    MuseSelectionSheet(
        title = stringResource(R.string.ui107_library_document_status),
        onDismissRequest = onDismiss,
        maxHeightFraction = 0.86f,
        scrollContent = false,
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxWidth().weight(1f, fill = false).testTag("library_status_list"),
            verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
        ) {
            item(key = "controls") {
                MuseSurface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MuseShapes.semiLarge,
                    color = colors.surfaceContainerLow,
                    border = BorderStroke(MuseBorderWidth.hairline, colors.outlineVariant),
                ) {
                    Column(Modifier.fillMaxWidth()) {
                        MuseListItem(
                            onClick = { choosingFilter = true },
                            leadingContent = {
                                Icon(
                                    MuseIcons.filter,
                                    contentDescription = null,
                                    modifier = Modifier.size(MuseIconSizes.iconMedium),
                                    tint = colors.onSurfaceVariant,
                                )
                            },
                            headlineContent = {
                                Text(stringResource(filter?.label ?: R.string.ui106_library_all))
                            },
                            trailingContent = {
                                Icon(
                                    MuseIcons.chevronDown,
                                    contentDescription = null,
                                    modifier = Modifier.size(MuseIconSizes.iconSmall),
                                    tint = colors.onSurfaceVariant,
                                )
                            },
                        )
                        MuseDivider()
                        MuseListItem(
                            onClick = onOpenImports,
                            leadingContent = {
                                Icon(
                                    MuseIcons.clock,
                                    contentDescription = null,
                                    modifier = Modifier.size(MuseIconSizes.iconMedium),
                                    tint = colors.onSurfaceVariant,
                                )
                            },
                            headlineContent = {
                                Text(stringResource(R.string.knowledge_import_tasks))
                            },
                            trailingContent = {
                                Icon(
                                    MuseIcons.chevronRight,
                                    contentDescription = null,
                                    modifier = Modifier.size(MuseIconSizes.iconSmall),
                                    tint = colors.onSurfaceVariant,
                                )
                            },
                        )
                    }
                }
            }
            item(key = "counts") {
                val totals = listOf(
                    stringResource(R.string.library_status_libraries_count, libraries.size),
                    stringResource(R.string.library_status_searchable_documents_count, counts.searchable),
                    stringResource(R.string.library_status_readable_documents_count, counts.readable),
                ) + libraryProblemLabels(counts, includeZero = true)
                MuseSurface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MuseShapes.semiLarge,
                    color = colors.surfaceContainerLow,
                    border = BorderStroke(MuseBorderWidth.hairline, colors.outlineVariant),
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(MusePaddings.cardInner),
                        verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                    ) {
                        totals.forEach { total ->
                            Text(
                                text = total,
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
            if (visible.isEmpty()) {
                item {
                    Text(
                        stringResource(R.string.knowledge_no_match_title),
                        modifier = Modifier.padding(MuseSpacing.md),
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.onSurfaceVariant,
                    )
                }
            }
            itemsIndexed(visible, key = { _, it -> "document:${it.id}" }) { index, document ->
                if (index > 0) MuseDivider()
                LibraryStatusDocumentRow(
                    document = document,
                    libraryName = libraries[document.kbId]?.name,
                    state = states.getValue(document),
                    onOpen = { onOpenDocument(document) },
                )
            }
        }
    }
    if (choosingFilter) {
        val options = listOf(Ui106LibraryOption(stringResource(R.string.ui106_library_all), filter == null) { filter = null }) +
            LibraryDocumentState.entries.map { state ->
                Ui106LibraryOption(stringResource(state.label), filter == state) { filter = state }
            }
        Ui106LibraryChoiceDialog(stringResource(R.string.ui107_library_document_status), options) { choosingFilter = false }
    }
}

@Composable
private fun LibraryStatusDocumentRow(
    document: KnowledgeDocEntity,
    libraryName: String?,
    state: LibraryDocumentState,
    onOpen: () -> Unit,
) {
    MuseListItem(
        onClick = onOpen,
        minHeight = MuseIconSizes.touchTarget,
        contentHorizontalPadding = MuseSpacing.sm,
        leadingContent = {
            Icon(
                MuseIcons.fileText,
                contentDescription = null,
                modifier = Modifier.size(MuseIconSizes.iconMedium),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        headlineContent = {
            Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xxs)) {
                Text(
                    document.title,
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
                LibraryStatusMetadata(libraryName, state)
            }
        },
        trailingContent = {
            Icon(MuseIcons.chevronRight, null, Modifier.size(MuseIconSizes.iconSmall))
        },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LibraryStatusMetadata(libraryName: String?, state: LibraryDocumentState) {
    val problem = state == LibraryDocumentState.Unrecognized || state == LibraryDocumentState.ImportFailed
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
        verticalArrangement = Arrangement.spacedBy(MuseSpacing.xxs),
    ) {
        libraryName?.takeIf(String::isNotBlank)?.let { LibraryLocationText(it) }
        LibraryStatusLabel(stringResource(state.label), problem)
    }
}

@Composable
internal fun LibraryLocationText(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        softWrap = false,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
internal fun LibraryStatusLabel(text: String, problem: Boolean = false) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer,
        shape = MuseShapes.small,
        border = BorderStroke(MuseBorderWidth.hairline, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Text(
            text = text,
            modifier = Modifier.padding(horizontal = MuseSpacing.sm, vertical = MuseSpacing.xxs),
            style = MaterialTheme.typography.labelSmall,
            color = if (problem) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
internal fun LibraryDocumentStatusDialog(
    document: KnowledgeDocEntity?,
    indexBusy: Boolean,
    onOpenDocument: (KnowledgeDocEntity) -> Unit,
    onAsk: (KnowledgeDocEntity) -> Unit,
    onReindex: (KnowledgeDocEntity) -> Unit,
    onReplace: (KnowledgeDocEntity) -> Unit,
    onDismiss: () -> Unit,
) {
    MuseDialog(
        title = stringResource(R.string.ui107_library_document_status),
        onDismissRequest = onDismiss,
        dismissText = stringResource(R.string.common_close),
        content = {
            Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                if (document == null) {
                    Text(stringResource(R.string.knowledge_document_unavailable))
                } else {
                    val state = libraryDocumentState(document)
                    Text(
                        document.title,
                        style = MaterialTheme.typography.bodyLarge,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = MuseSpacing.xs),
                    )
                    LibraryStatusMetadata(libraryName = null, state = state)
                    if (state == LibraryDocumentState.Unrecognized) {
                        Text(
                            stringResource(R.string.knowledge_import_status_needs_ocr),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (document.content.isNotBlank() || document.chunkCount > 0) {
                        Ui106LibraryAction(
                            label = stringResource(R.string.ui107_library_open_document),
                            icon = MuseIcons.bookOpen,
                            onClick = { onOpenDocument(document) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    if (state == LibraryDocumentState.Searchable) {
                        Ui106LibraryAction(
                            label = stringResource(R.string.ui107_library_ask_document),
                            icon = MuseIcons.search,
                            onClick = { onAsk(document) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    } else {
                        Ui106LibraryAction(
                            label = stringResource(
                                if (state == LibraryDocumentState.Unrecognized) R.string.ui107_library_identify_text else R.string.knowledge_reindex,
                            ),
                            icon = MuseIcons.search,
                            enabled = !indexBusy,
                            onClick = { onReindex(document) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Ui106LibraryAction(
                            label = stringResource(R.string.ui107_library_choose_source),
                            icon = MuseIcons.upload,
                            onClick = { onReplace(document) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        },
    )
}
