package io.zer0.muse.ui.knowledge

import android.icu.text.ListFormatter
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import io.zer0.common.FileSizeFormatter
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.R
import io.zer0.muse.data.knowledge.KnowledgeDocDao
import io.zer0.muse.data.knowledge.KnowledgeDocEntity
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.knowledge.ingest.ParseCoverage
import io.zer0.muse.knowledge.ingest.parseCoverageDetails
import io.zer0.muse.knowledge.integration.EvidenceSourceResolution
import io.zer0.muse.knowledge.retrieval.allowsAssistantLookup
import io.zer0.muse.rag.KNOWLEDGE_DOCUMENT_PREVIEW_CHARS
import io.zer0.muse.rag.hasCompleteStoredBody
import io.zer0.muse.ui.common.MuseFloatingActionItem
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.navigation.MuseTopBar
import io.zer0.muse.ui.common.navigation.MuseTopBarIconButton
import io.zer0.muse.ui.common.navigation.MuseTopBarMenu
import io.zer0.muse.ui.common.settings.ConfirmDeleteDialog
import io.zer0.muse.ui.common.surface.MusePageScaffold
import io.zer0.muse.ui.common.state.MuseLoadingState
import io.zer0.muse.ui.screen.KnowledgeSearchPassage
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseDateFormats
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.bodyLargeStrong
import io.zer0.muse.ui.theme.bodyMediumStrong
import io.zer0.muse.ui.theme.labelMediumStrong
import io.zer0.muse.ui.theme.statusColors
import org.koin.compose.koinInject
import java.io.File
import java.text.NumberFormat
import java.util.Date
import java.util.Locale
import io.zer0.muse.data.primaryLocale

private const val DETAIL_BODY_PREVIEW_CHARS = 12_000

/**
 * 知识库页的私有组件：文件夹卡、文档卡、详情对话框、PDF 结构化解析。
 *
 * 从 `KnowledgeScreen.kt` 切出——主页面函数超过 1,800 行，这些组件与页面骨架
 * 无耦合，独立成文件后可以单独预览与修改。
 */

@Composable
internal fun KnowledgeFolderCard(
    title: String,
    detail: String,
    onClick: () -> Unit,
    onRename: (() -> Unit)? = null,
    onDelete: (() -> Unit)? = null,
) {
    val actions = buildList {
        onRename?.let {
            add(
                MuseFloatingActionItem(
                    "renameFolder",
                    MuseIcons.edit,
                    stringResource(R.string.knowledge_folder_rename),
                    onClick = it,
                ),
            )
        }
        onDelete?.let {
            add(
                MuseFloatingActionItem(
                    "deleteFolder",
                    MuseIcons.trash,
                    stringResource(R.string.knowledge_folder_delete),
                    destructive = true,
                    onClick = it,
                ),
            )
        }
    }
    Ui106ReaderEntry(
        onOpen = onClick,
        leading = {
            Icon(MuseIcons.folder, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        },
        content = {
            Text(title, style = MaterialTheme.typography.bodyLargeStrong, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (detail.isNotBlank()) {
                Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        actions = actions,
        actionDescription = stringResource(R.string.kb_manage_more_actions, title),
    )
}

@Composable
internal fun NewFolderRow(onClick: () -> Unit) {
    Ui106ReaderEntry(
        onOpen = onClick,
        leading = { Icon(MuseIcons.folderPlus, null, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
        content = { Text(stringResource(R.string.knowledge_folder_new), style = MaterialTheme.typography.bodyLarge) },
        actions = emptyList(),
    )
}

internal data class FileTypeStyle(
    val icon: ImageVector,
    val iconColor: Color,
    val containerColor: Color,
)

@Composable
internal fun fileTypeStyle(fileType: String): FileTypeStyle {
    // v1.0.52: 文档类型色接入语义状态色,深色模式自动切亮档保证图标可读
    val statusColors = MaterialTheme.statusColors
    return when (fileType.lowercase(Locale.getDefault())) {
        "pdf" -> FileTypeStyle(
            icon = MuseIcons.fileText,
            iconColor = statusColors.error,
            containerColor = statusColors.error.copy(alpha = 0.10f),
        )
        "md", "markdown" -> FileTypeStyle(
            icon = MuseIcons.fileText,
            iconColor = statusColors.info,
            containerColor = statusColors.info.copy(alpha = 0.10f),
        )
        "txt" -> FileTypeStyle(
            icon = MuseIcons.bookOpen,
            iconColor = statusColors.success,
            containerColor = statusColors.success.copy(alpha = 0.10f),
        )
        else -> FileTypeStyle(
            icon = MuseIcons.fileText,
            iconColor = statusColors.neutral,
            containerColor = statusColors.neutral.copy(alpha = 0.10f),
        )
    }
}

@Composable
internal fun DocCard(doc: KnowledgeDocEntity, sharedCover: File?, onClick: (File?) -> Unit, onDelete: () -> Unit) {
    val coverFile = rememberKnowledgeCover(doc, sharedCover).file
    var showDeleteConfirm by rememberSaveable(doc.id) { mutableStateOf(false) }
    val style = fileTypeStyle(doc.fileType)
    val coverage = remember(doc.metadataJson) { parseCoverageOf(doc.metadataJson) }
    val hasStoredText = remember(doc.content, doc.fileType) { ui106ReaderParsedPreview(doc).body.isNotBlank() }
    val availability = knowledgeReaderAvailability(
        coverage = coverage,
        hasStoredText = hasStoredText,
        chunkCount = doc.chunkCount,
        brokenIndex = doc.embeddingModel == KnowledgeDocDao.INDEX_BROKEN_SENTINEL,
        indexingDocument = false,
        failedIndexAttempt = false,
    )
    Ui106ReaderEntry(
        onOpen = { onClick(coverFile) },
        leading = {
            if (coverFile != null) {
                coil.compose.AsyncImage(
                    model = rememberKnowledgeCoverRequest(coverFile),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .size(MuseIconSizes.touchTarget)
                        .knowledgeReaderBounds(doc.id, "cover")
                        .clip(MuseShapes.small),
                )
            } else {
                Box(
                    modifier = Modifier.size(MuseIconSizes.topBarSolid).background(style.containerColor, MuseShapes.small),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = style.icon,
                        contentDescription = null,
                        tint = style.iconColor,
                        modifier = Modifier.size(MuseIconSizes.iconMedium),
                    )
                }
            }
        },
        content = {
            Text(
                doc.title,
                modifier = Modifier.knowledgeReaderBounds(doc.id, "title"),
                style = MaterialTheme.typography.bodyMediumStrong,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (doc.fileType.isNotBlank()) {
                Text(
                    doc.fileType.uppercase(Locale.ROOT),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Ui106ReaderAvailability(availability, announceChanges = false)
        },
        actions = listOf(
            MuseFloatingActionItem(
                "deleteDocument",
                MuseIcons.trash,
                stringResource(R.string.common_delete),
                destructive = true,
                onClick = { showDeleteConfirm = true },
            ),
        ),
        actionDescription = stringResource(R.string.kb_manage_more_actions, doc.title),
    )
    if (showDeleteConfirm) {
        ConfirmDeleteDialog(
            title = stringResource(R.string.knowledge_delete_doc),
            itemName = doc.title,
            onConfirm = {
                showDeleteConfirm = false
                onDelete()
            },
            onDismiss = { showDeleteConfirm = false },
        )
    }
}

@Composable
internal fun KnowledgeDocumentReader(
    doc: KnowledgeDocEntity,
    dao: KnowledgeDocDao,
    sharedCover: File?,
    onBack: () -> Unit,
    onReindex: () -> Unit,
    onIndexInfo: (() -> Unit)?,
    indexingDocument: Boolean,
    failedIndexAttempt: Boolean,
    indexBusy: Boolean,
    onReplaceSource: () -> Unit,
    // v1.0.53: 封面能力(打开封面库 / 生成封面 / 生成中状态)
    onOpenCoverManager: (() -> Unit)? = null,
    onGenerateCover: () -> Unit = {},
    generatingCover: Boolean = false,
    canGenerateCover: Boolean = true,
    onCancelCover: () -> Unit = {},
    onRemoveCover: () -> Unit = {},
    coverMessage: Int? = null,
    // F-32: 文档重命名 / 正文编辑入口(仅文本型文档提供正文编辑)
    onRename: () -> Unit = {},
    onEditContent: () -> Unit = {},
    onMoveToFolder: () -> Unit = {},
    onOpenOriginal: (() -> Unit)? = null,
    openingOriginal: Boolean = false,
    originalError: Int? = null,
    citedPassage: EvidenceSourceResolution? = null,
    searchPassage: KnowledgeSearchPassage? = null,
    entrySearchQuery: String? = null,
    entryResolved: Boolean = true,
    isExcerptSourceCurrent: () -> Boolean = { false },
) {
    val database: MuseDb = koinInject()
    var savedLookup by remember(doc.id, ProcessWriteGate.generation) {
        mutableStateOf<Pair<KnowledgeDocEntity, KnowledgeDocEntity>?>(null)
    }
    val committed = savedLookup?.takeIf { (previous, saved) -> doc == previous || doc == saved }
    val lookupDocument = committed?.second ?: doc
    val access = rememberKnowledgeReaderAccess(database, lookupDocument)
    LaunchedEffect(doc, access) {
        if (doc == committed?.second && (access as? KnowledgeReaderAccess.Ready)?.source?.document == doc) {
            savedLookup = null
        }
    }
    var showAssistantLookup by remember(doc.id) { mutableStateOf(false) }
    val assistantLookupAllowed = lookupDocument.allowsAssistantLookup()
    if (showAssistantLookup && access != KnowledgeReaderAccess.Unavailable) {
        Ui107DocumentAssistantLookupDialog(
            database = database,
            document = lookupDocument,
            onSaved = { saved -> savedLookup = doc to saved },
            onClose = { showAssistantLookup = false },
        )
    }
    if (access !is KnowledgeReaderAccess.Ready) {
        MusePageScaffold(topBar = { MuseTopBar(doc.title, onBack = onBack) }) { insets ->
            Box(
                Modifier.fillMaxSize().padding(insets).padding(MusePaddings.screen),
                contentAlignment = Alignment.Center,
            ) {
                if (access == KnowledgeReaderAccess.Checking) {
                    MuseLoadingState()
                } else {
                    Ui106ReaderNotice(stringResource(R.string.ui107_reader_unavailable), isError = true)
                }
            }
        }
        return
    }
    key(doc.id, access.source.version, access.source.generation) {
        val session = rememberKnowledgeReaderSession(database, access.source)
        val reading = access.text
        val record = session.record
        val marks = remember(record?.marks, reading) { record?.marks.orEmpty().filter(reading::markIsCurrent) }
        val scroll = rememberScrollState()
        var searchingBody by rememberSaveable { mutableStateOf(false) }
        var bodyQuery by rememberSaveable(entrySearchQuery) { mutableStateOf(entrySearchQuery.orEmpty()) }
        var showDetails by rememberSaveable { mutableStateOf(false) }
        var showContents by remember { mutableStateOf(false) }
        var showPreferences by remember { mutableStateOf(false) }
        var makingMark by remember { mutableStateOf(false) }
        var editingMark by remember { mutableStateOf<KnowledgeReaderMark?>(null) }
        var deletingMark by remember { mutableStateOf<KnowledgeReaderMark?>(null) }
        var selectedPassage by remember { mutableStateOf<Ui106ReaderMatch?>(null) }
        var entryUnlocated by remember { mutableStateOf(false) }
        var page by remember { mutableIntStateOf(0) }
        var viewportTop by remember { mutableFloatStateOf(0f) }
        var initialPositionSet by remember { mutableStateOf(false) }
        var pendingJump by remember { mutableStateOf<KnowledgeReaderJump?>(null) }
        val currentPage = page.coerceAtMost(reading.pages.lastIndex)
        val pageStart = reading.pages[currentPage]
        val pageText = remember(reading, currentPage) { reading.pageText(currentPage) }
        val entryPosition = remember { KnowledgeEntryPosition() }
        fun takeOver() {
            entryPosition.takeOver()
            initialPositionSet = true
            pendingJump = null
        }
        LaunchedEffect(scroll) {
            scroll.interactionSource.interactions.collect {
                if (it is DragInteraction.Start) takeOver()
            }
        }
        fun jumpTo(offset: Int, highlight: Boolean = false) {
            takeOver()
            if (offset !in reading.body.indices) return
            page = reading.pageAt(offset)
            pendingJump = KnowledgeReaderJump(offset, highlight)
        }
        fun locate(offset: Int) = jumpTo(offset, highlight = true)

        val verifiedCitation = remember(reading, citedPassage) {
            citedPassage?.takeIf { it.canOpenDocument && it.docId == doc.id }?.let { citation ->
                val excerpt = citation.snapshotText.ifBlank { citation.sourceText.orEmpty() }
                reading.locate(excerpt, citation.locator)?.let { citation to it }
            }
        }
        val entryMatch = remember(reading, searchPassage) { searchPassage?.let(reading::locateMatch) }
        LaunchedEffect(entryResolved, session.loading, reading, searchPassage, citedPassage, verifiedCitation) {
            if (!initialPositionSet && entryResolved && !session.loading) {
                val hit = verifiedCitation?.second ?: entryMatch?.first ?: searchPassage
                    ?.takeIf { it.matchedRange == null }
                    ?.let { reading.locate(it.text, it.locator, it.bodyOffset) }
                entryUnlocated = hit == null && (searchPassage != null || citedPassage != null)
                val offset = entryPosition.claim(entryResolved, !session.loading, hit, record?.position)
                initialPositionSet = true
                if (offset != null && offset in reading.body.indices) {
                    page = reading.pageAt(offset)
                    pendingJump = KnowledgeReaderJump(offset, highlight = hit != null)
                }
            }
        }
        if (searchingBody) {
            Ui106ReaderBodySearch(
                documentId = doc.id,
                title = doc.title,
                dao = dao,
                query = bodyQuery,
                onQueryChange = { bodyQuery = it },
                onBack = { searchingBody = false },
                onOpenPassage = { passage ->
                    selectedPassage = passage
                    entryUnlocated = false
                    passage.bodyOffset?.let(::locate)
                    searchingBody = false
                },
                reading = reading,
            )
        } else {
            val cover = rememberKnowledgeCover(doc, sharedCover)
            val coverName = cover.name
            val coverFile = cover.file
            val reducedMotion = MuseMotion.isReducedMotion()
            val titleMotion = remember(scroll, reducedMotion) { KnowledgeReaderTitleMotion(scroll, reducedMotion) }
            val coverVisible by remember(scroll, titleMotion) {
                derivedStateOf { titleMotion.coverHeight == 0 || scroll.value < titleMotion.coverHeight }
            }
            val parsed = reading.parsed
            val coverage = remember(doc.metadataJson) { parseCoverageOf(doc.metadataJson) }
            val complete = access.source.completeBody && (coverage == null || coverage == ParseCoverage.COMPLETE)
            val availability = knowledgeReaderAvailability(
                coverage = coverage,
                hasStoredText = parsed.body.isNotBlank(),
                chunkCount = doc.chunkCount,
                brokenIndex = doc.embeddingModel == KnowledgeDocDao.INDEX_BROKEN_SENTINEL,
                indexingDocument = indexingDocument,
                failedIndexAttempt = failedIndexAttempt,
            )
            val textDoc = isTextDoc(doc.fileType)
            val canEdit = remember(doc.content, doc.contentHash, textDoc, complete) {
                textDoc && complete && doc.content.length <= KNOWLEDGE_DOCUMENT_PREVIEW_CHARS && doc.hasCompleteStoredBody()
            }
            val isPreview = !complete
            val currentMatch = selectedPassage
            val terms = currentMatch?.terms ?: remember(entrySearchQuery) {
                entrySearchQuery.orEmpty().split(Regex("\\s+")).filter(String::isNotBlank).distinct()
            }
            val askExcerpt = if (!isPreview && !indexingDocument && citedPassage == null && pageText.isNotBlank()) {
                rememberKnowledgeAskExcerptAction(
                    lookupDocument, pageText, pageStart, isExcerptSourceCurrent, access.source.version, assistantLookupAllowed,
                )
            } else {
                null
            }

            MusePageScaffold(
                topBar = {
                    MuseTopBar(
                        title = doc.title,
                        onBack = onBack,
                        titleModifier = knowledgeReaderTopBarTitleModifier(doc.id, titleMotion),
                        actions = {
                            if (reading.body.isNotBlank()) {
                                MuseTopBarIconButton(
                                    icon = MuseIcons.menu,
                                    contentDescription = stringResource(R.string.ui107_reader_contents),
                                    onClick = { showContents = true },
                                )
                                MuseTopBarIconButton(
                                    icon = MuseIcons.search,
                                    contentDescription = stringResource(R.string.ux89_knowledge_search_body),
                                    onClick = { searchingBody = true },
                                )
                            }
                            val items = buildList {
                                if (reading.body.isNotBlank()) {
                                    add(
                                        MuseFloatingActionItem(
                                            "markExcerpt",
                                            MuseIcons.edit,
                                            stringResource(R.string.ui107_reader_select),
                                            enabled = record != null,
                                            onClick = {
                                                session.clearActionError()
                                                makingMark = true
                                            },
                                        ),
                                    )
                                }
                                askExcerpt?.let { add(it) }
                                add(
                                    MuseFloatingActionItem(
                                        "assistantLookup",
                                        MuseIcons.search,
                                        stringResource(R.string.ui107_allow_assistant_lookup),
                                        onClick = { showAssistantLookup = true },
                                    ),
                                )
                                if (reading.body.isNotBlank()) {
                                    add(
                                        MuseFloatingActionItem(
                                            "readerPreferences",
                                            MuseIcons.bookOpen,
                                            stringResource(R.string.ui107_reader_preferences),
                                            enabled = record != null,
                                            onClick = {
                                                session.clearActionError()
                                                showPreferences = true
                                            },
                                        ),
                                    )
                                }
                                add(
                                    MuseFloatingActionItem(
                                        "details",
                                        MuseIcons.info,
                                        stringResource(R.string.ux89_knowledge_details),
                                        onClick = { showDetails = true },
                                    ),
                                )
                                if (onOpenOriginal != null) {
                                    add(
                                        MuseFloatingActionItem(
                                            "openOriginal",
                                            MuseIcons.file,
                                            stringResource(R.string.knowledge_open_original),
                                            enabled = !openingOriginal,
                                            onClick = onOpenOriginal,
                                        ),
                                    )
                                }
                                onOpenCoverManager?.let {
                                    add(
                                        MuseFloatingActionItem(
                                            "chooseCover",
                                            MuseIcons.image,
                                            stringResource(R.string.knowledge_cover_choose),
                                            onClick = it,
                                        ),
                                    )
                                }
                                if (coverName != null && !generatingCover) {
                                    add(
                                        MuseFloatingActionItem(
                                            "removeCover",
                                            MuseIcons.trash,
                                            stringResource(R.string.knowledge_cover_remove),
                                            onClick = onRemoveCover,
                                        ),
                                    )
                                }
                                add(
                                    MuseFloatingActionItem(
                                        "rename",
                                        MuseIcons.edit,
                                        stringResource(R.string.knowledge_rename_doc),
                                        onClick = onRename,
                                    ),
                                )
                                if (canEdit) {
                                    add(
                                        MuseFloatingActionItem(
                                            "edit",
                                            MuseIcons.fileText,
                                            stringResource(R.string.knowledge_edit_content),
                                            onClick = onEditContent,
                                        ),
                                    )
                                }
                                add(
                                    MuseFloatingActionItem(
                                        "move",
                                        MuseIcons.folder,
                                        stringResource(R.string.knowledge_move_to_folder),
                                        onClick = onMoveToFolder,
                                    ),
                                )
                                if (availability.next != KnowledgeReaderNext.REPLACE_SOURCE) {
                                    add(
                                        MuseFloatingActionItem(
                                            "replace",
                                            MuseIcons.file,
                                            stringResource(R.string.knowledge_replace_source),
                                            onClick = onReplaceSource,
                                        ),
                                    )
                                }
                                add(
                                    MuseFloatingActionItem(
                                        "generateCover",
                                        MuseIcons.image,
                                        stringResource(R.string.cover_generate),
                                        enabled = canGenerateCover,
                                        onClick = onGenerateCover,
                                    ),
                                )
                                if (availability.next == KnowledgeReaderNext.SEARCH_BODY) {
                                    add(
                                        MuseFloatingActionItem(
                                            "reindex",
                                            MuseIcons.refresh,
                                            stringResource(R.string.knowledge_reindex),
                                            enabled = !indexBusy,
                                            onClick = onReindex,
                                        ),
                                    )
                                    onIndexInfo?.let {
                                        add(
                                            MuseFloatingActionItem(
                                                "indexResult",
                                                MuseIcons.info,
                                                stringResource(R.string.knowledge_index_result),
                                                onClick = it,
                                            ),
                                        )
                                    }
                                }
                            }
                            MuseTopBarMenu(items, contentDescription = stringResource(R.string.action_more))
                        },
                    )
                },
                containerColor = MaterialTheme.colorScheme.background,
            ) { insets ->
                Box(
                    Modifier.fillMaxSize().padding(insets).navigationBarsPadding()
                        .onGloballyPositioned { viewportTop = it.positionInRoot().y },
                    contentAlignment = Alignment.TopCenter,
                ) {
                    Column(
                        modifier = Modifier
                            .widthIn(max = MusePaddings.dialogContentMaxHeight * 2)
                            .fillMaxSize()
                            .onPreviewKeyEvent {
                                takeOver()
                                false
                            }
                            .pointerInput(entryPosition) {
                                // Observe at Initial so a selection press also owns the viewport.
                                awaitPointerEventScope {
                                    while (true) {
                                        val event = awaitPointerEvent(PointerEventPass.Initial)
                                        if (event.type == PointerEventType.Press || event.type == PointerEventType.Scroll) {
                                            takeOver()
                                        }
                                    }
                                }
                            }
                            .verticalScroll(scroll)
                            .padding(MusePaddings.screen),
                    ) {
                        Column(Modifier.onSizeChanged { titleMotion.coverHeight = it.height }) {
                            if (entryUnlocated) {
                                Ui106ReaderNotice(stringResource(R.string.ui107_reader_position_unavailable))
                                Spacer(Modifier.height(MuseSpacing.lg))
                            }
                            coverFile?.let { file ->
                                coil.compose.AsyncImage(
                                    model = rememberKnowledgeCoverRequest(file),
                                    contentDescription = null,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(MusePaddings.previewThumb)
                                        .knowledgeReaderBounds(doc.id, "cover", visible = coverVisible)
                                        .clip(MuseShapes.small),
                                )
                                Spacer(Modifier.height(MusePaddings.contentGap))
                            }
                        }
                        KnowledgeReaderHeading(doc, titleMotion)
                        Spacer(Modifier.height(MuseSpacing.sm))
                        Ui106ReaderAvailability(availability, assistantLookupAllowed = assistantLookupAllowed)
                        if (isPreview && parsed.body.isNotBlank()) {
                            Text(
                                stringResource(if (textDoc && !canEdit) R.string.knowledge_edit_preview_only else R.string.knowledge_body_preview),
                                modifier = Modifier.padding(top = MuseSpacing.xs),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (availability.next != KnowledgeReaderNext.SEARCH_BODY || (reading.body.isBlank() && onOpenOriginal != null)) {
                            Ui106ReaderStatusActions(
                                availability = availability,
                                indexBusy = indexBusy,
                                onReplaceSource = onReplaceSource,
                                onReindex = onReindex,
                                onIndexInfo = onIndexInfo,
                                onOpenOriginal = onOpenOriginal.takeIf { reading.body.isBlank() },
                                openingOriginal = openingOriginal,
                            )
                        }
                        originalError?.let { Ui106ReaderNotice(stringResource(it), isError = true) }
                        if (generatingCover) {
                            Ui106ReaderNotice(stringResource(R.string.cover_generating))
                            Ui106ReaderTextAction(stringResource(R.string.common_cancel), onCancelCover)
                        }
                        coverMessage?.let { Ui106ReaderNotice(stringResource(it), isError = true) }

                        if (reading.body.isNotBlank()) {
                            if (session.failed) {
                                Ui106ReaderNotice(stringResource(R.string.ui107_reader_state_failed), isError = true)
                                Ui106ReaderTextAction(stringResource(R.string.common_retry), session::retry)
                            }
                            if (session.positionFailed) {
                                Ui106ReaderNotice(stringResource(R.string.ui107_reader_position_failed), isError = true)
                            }
                            verifiedCitation?.first?.let { citation ->
                                Text(
                                    citationPositionLabel(citation.locator) ?: stringResource(R.string.knowledge_citation_location),
                                    style = MaterialTheme.typography.labelMedium,
                                )
                                val source = citation.sourceText?.takeIf { reading.locate(it, citation.locator) != null }
                                    ?: citation.snapshotText
                                KnowledgeCitationExcerpt(source, citation.snapshotText)
                            }
                            HorizontalDivider(
                                modifier = Modifier.padding(vertical = MuseSpacing.md),
                                thickness = MuseBorderWidth.hairline,
                                color = MaterialTheme.colorScheme.outlineVariant,
                            )
                            if (pageText.isNotEmpty()) {
                                Ui106ReaderBody(
                                    body = pageText,
                                    pageStart = pageStart,
                                    terms = if (currentMatch != null || searchPassage != null) terms else emptyList(),
                                    activeMatch = currentMatch?.bodyMatch ?: entryMatch,
                                    marks = marks,
                                    typeSize = session.typeSize,
                                    scroll = scroll,
                                    viewportTop = { viewportTop },
                                    pendingJump = pendingJump,
                                    isJumpCurrent = { pendingJump === it },
                                    onJumpHandled = { pendingJump = null },
                                    onPosition = { offset ->
                                        if (initialPositionSet && pendingJump == null) session.savePosition(offset)
                                    },
                                )
                            }
                            if (reading.pages.size > 1) {
                                Text(stringResource(R.string.ui107_reader_page_count, currentPage + 1, reading.pages.size))
                                if (currentPage > 0) {
                                    Ui106ReaderTextAction(stringResource(R.string.ui107_reader_previous), { jumpTo(reading.pages[currentPage - 1]) })
                                }
                                if (currentPage < reading.pages.lastIndex) {
                                    Ui106ReaderTextAction(stringResource(R.string.ui107_reader_next), { jumpTo(reading.pages[currentPage + 1]) })
                                }
                            }
                        }
                    }
                }
            }
            if (showDetails) {
                KnowledgeReaderDetails(doc, coverage == ParseCoverage.PARTIAL, parsed, onDismiss = { showDetails = false })
            }
            if (showContents) {
                KnowledgeReaderContents(
                    text = reading,
                    marks = marks,
                    onJump = { offset ->
                        showContents = false
                        locate(offset)
                    },
                    onEdit = { mark ->
                        session.clearActionError()
                        showContents = false
                        editingMark = mark
                    },
                    onDelete = { mark ->
                        session.clearActionError()
                        showContents = false
                        deletingMark = mark
                    },
                    onDismiss = { showContents = false },
                )
            }
            if (showPreferences) {
                KnowledgeReaderPreferences(
                    typeSize = session.typeSize,
                    saving = session.saving,
                    failed = session.actionFailed,
                    onSave = { size ->
                        session.setTypeSize(size) {
                            showPreferences = false
                            session.record?.position?.takeIf { it > 0 }?.let(::jumpTo)
                        }
                    },
                    onDismiss = { if (!session.saving) showPreferences = false },
                )
            }
            if (makingMark || editingMark != null) {
                KnowledgeReaderMarkDialog(
                    pageText = pageText,
                    pageStart = pageStart,
                    editing = editingMark,
                    saving = session.saving,
                    failed = session.actionFailed,
                    onSave = { mark ->
                        val anchored = mark.copy(
                            paragraphDigest = io.zer0.muse.annotation.DocumentAnnotationAndArtifactContract
                                .paragraphDigestAt(reading.body, mark.start),
                        )
                        session.changeMark(anchored) {
                            makingMark = false
                            editingMark = null
                        }
                    },
                    onDismiss = {
                        if (!session.saving) {
                            makingMark = false
                            editingMark = null
                        }
                    },
                )
            }
            deletingMark?.let { mark ->
                MuseDialog(
                    title = stringResource(R.string.ui107_reader_remove_mark),
                    onDismissRequest = { if (!session.saving) deletingMark = null },
                    confirmText = stringResource(R.string.common_delete),
                    confirmEnabled = !session.saving,
                    destructive = true,
                    onConfirm = {
                        session.changeMark(mark, remove = true) {
                            deletingMark = null
                            showContents = true
                        }
                    },
                    content = {
                        Text(reading.body.substring(mark.start, mark.end), maxLines = 4, overflow = TextOverflow.Ellipsis)
                        if (session.actionFailed) Ui106ReaderNotice(stringResource(R.string.common_save_failed), isError = true)
                    },
                )
            }
        }
    }
}

private fun ui106ReaderParsedPreview(doc: KnowledgeDocEntity): ParsedPdfContent {
    val preview = doc.content.take(DETAIL_BODY_PREVIEW_CHARS)
    val displayable = if (preview.lastOrNull()?.isHighSurrogate() == true) preview.dropLast(1) else preview
    return parsePdfStructuredContent(displayable, doc.fileType)
}

@Composable
private fun KnowledgeReaderDetails(doc: KnowledgeDocEntity, partial: Boolean, parsed: ParsedPdfContent, onDismiss: () -> Unit) {
    val parseDetails = remember(doc.metadataJson, partial) {
        if (partial) parseCoverageDetails(parseCoverageNoteOf(doc.metadataJson)) else null
    }
    MuseDialog(
        title = stringResource(R.string.ux89_knowledge_details),
        onDismissRequest = onDismiss,
        dismissText = stringResource(R.string.common_close),
        onDismiss = onDismiss,
        content = {
            Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                if (parseDetails != null) {
                    if (parseDetails.failedPages.isNotEmpty()) {
                        val locale = LocalConfiguration.current.primaryLocale()
                        val numberFormat = NumberFormat.getIntegerInstance(locale)
                        val pages = ListFormatter.getInstance(locale).format(parseDetails.failedPages.map { numberFormat.format(it) })
                        Text(stringResource(R.string.ux89_knowledge_failed_pages, pages))
                    }
                    if (parseDetails.limitReached) Text(stringResource(R.string.ux89_knowledge_parse_limit))
                }
                val method = when (knowledgeReaderIndexMethod(doc.embeddingModel)) {
                    KnowledgeReaderIndexMethod.KEYWORDS -> stringResource(R.string.settings_rag_local_keyword)
                    KnowledgeReaderIndexMethod.ON_DEVICE -> stringResource(R.string.ux89_knowledge_on_device_index)
                    KnowledgeReaderIndexMethod.CLOUD -> stringResource(R.string.ux89_knowledge_cloud_index)
                    KnowledgeReaderIndexMethod.UNKNOWN -> stringResource(R.string.ux89_knowledge_unknown_index)
                }
                if (doc.chunkCount > 0 && doc.embeddingModel != KnowledgeDocDao.INDEX_BROKEN_SENTINEL) {
                    Text(stringResource(R.string.ux89_knowledge_index_method, method))
                    Text(stringResource(R.string.ux89_knowledge_index_passages, doc.chunkCount))
                }
                if (doc.embeddingModel.isNotBlank()) {
                    Text(stringResource(R.string.ux89_knowledge_index_identifier, doc.embeddingModel))
                }
                val formatter = remember { MuseDateFormats.dateTimeShort() }
                Text(
                    stringResource(
                        R.string.knowledge_doc_meta_with_date,
                        doc.fileType.uppercase(Locale.ROOT),
                        doc.content.length,
                        formatter.format(Date(doc.createdAt)),
                    ),
                )
                if (parsed.outline.isNotEmpty()) PdfOutlineCard(outline = parsed.outline)
                if (parsed.metadata.isNotEmpty()) PdfMetadataCard(metadata = parsed.metadata)
            }
        },
    )
}

/**
 * v1.0.4 P2-2:从 DocumentParser 输出的拼接文本中分离 PDF 元数据 / 目录 / 正文。
 *
 * DocumentParser.readPdf 的输出格式(见 doc/DocumentParser.kt:242-258):
 * ```
 * [文档信息]
 * 标题: xxx
 * 作者: xxx
 *
 * [目录]
 * • 第一章
 *   • 1.1 节
 *
 * <正文>
 * ```
 * 本函数把三块拆开,供 UI 分别结构化渲染。非 PDF 文档(fileType != "pdf")
 * 直接把整个 content 当作 body 返回,保持原有展示行为。
 */
internal fun parsePdfStructuredContent(content: String, fileType: String): ParsedPdfContent {
    if (fileType.lowercase(Locale.getDefault()) != "pdf" || content.isBlank()) {
        return ParsedPdfContent(body = content)
    }
    // 仅在 content 以 [文档信息] 或 [目录] 开头时才解析(避免误吞普通正文)
    if (!content.startsWith("[文档信息]") && !content.startsWith("[目录]")) {
        return ParsedPdfContent(body = content)
    }

    val metadata = LinkedHashMap<String, String>()
    val outline = mutableListOf<String>()
    val bodyBuilder = StringBuilder()

    var section = "meta" // meta / outline / body
    content.lineSequence().forEach { line ->
        when {
            line == "[文档信息]" -> section = "meta"
            line == "[目录]" -> section = "outline"
            // 空行作为 section 切换的隐式分隔(DocumentParser 在块之间会输出空行)
            line.isBlank() && section != "body" -> {
                // 不立即切换:等遇到非 [xxx] 且非空行时再决定
            }
            section == "meta" && line.contains(": ") -> {
                val idx = line.indexOf(": ")
                if (idx > 0) {
                    metadata[line.substring(0, idx).trim()] = line.substring(idx + 2).trim()
                }
            }
            section == "outline" && line.startsWith("•") -> {
                outline.add(line.trimStart(' ', '•').trim())
            }
            section == "outline" && line.startsWith("  •") -> {
                outline.add("  " + line.trimStart(' ', '•').trim())
            }
            else -> {
                // 遇到非元数据/非目录条目,切换到 body 模式
                if (section != "body") section = "body"
                bodyBuilder.appendLine(line)
            }
        }
    }

    return ParsedPdfContent(
        metadata = metadata,
        outline = outline,
        body = bodyBuilder.toString().trim(),
    )
}

/** [parsePdfStructuredContent] 的解析结果。 */
internal data class ParsedPdfContent(
    val metadata: Map<String, String> = emptyMap(),
    val outline: List<String> = emptyList(),
    val body: String = "",
)

/**
 * PDF 元数据卡片 — 字段名 + 值成对展示,limit 8 行避免过长。
 */
@Composable
internal fun PdfMetadataCard(metadata: Map<String, String>) {
    Surface(
        shape = MuseShapes.small,
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(MuseSpacing.md)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = MuseIcons.info,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(MuseIconSizes.iconSmallTiny),
                )
                Spacer(Modifier.size(MuseSpacing.smTight))
                Text(
                    text = stringResource(R.string.knowledge_doc_info),
                    style = MaterialTheme.typography.labelMediumStrong,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
            Spacer(Modifier.height(MuseSpacing.smTight))
            metadata.forEach { (k, v) ->
                Text(
                    text = "$k: $v",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/**
 * PDF 目录卡片 — 默认折叠(避免占用过多弹窗空间),点击标题切换展开/折叠。
 */
@Composable
internal fun PdfOutlineCard(outline: List<String>) {
    var expanded by remember { mutableStateOf(false) }
    Surface(
        shape = MuseShapes.small,
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(MuseSpacing.md)) {
            // 标题行可点击,切换展开/折叠
            Row(
                modifier = Modifier.fillMaxWidth().heightIn(min = MuseIconSizes.touchTarget).clickable { expanded = !expanded },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = MuseIcons.bookOpen,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(MuseIconSizes.iconSmallTiny),
                )
                Spacer(Modifier.size(MuseSpacing.smTight))
                Text(
                    text = stringResource(R.string.knowledge_doc_outline, outline.size),
                    style = MaterialTheme.typography.labelMediumStrong,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = if (expanded) {
                        stringResource(
                            R.string.action_collapse,
                        )
                    } else {
                        stringResource(R.string.common_expand)
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            if (expanded) {
                Spacer(Modifier.height(MuseSpacing.smTight))
                outline.forEach { item ->
                    val indent = if (item.startsWith("  ")) MuseSpacing.lg else Dp.Hairline
                    Text(
                        text = "• " + item.trimStart(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = indent),
                    )
                }
            }
        }
    }
}

/**
 * v1.66: 知识库排序模式。
 * DAO 仅支持 updated_at DESC,其余维度在 UI 层用 comparator 排序。
 */
enum class KnowledgeSortMode(
    val labelRes: Int,
    val icon: androidx.compose.ui.graphics.vector.ImageVector,
    val comparator: Comparator<KnowledgeDocEntity>,
) {
    UPDATED(R.string.knowledge_sort_updated, MuseIcons.clock, compareByDescending { it.updatedAt }),
    CREATED(R.string.knowledge_sort_created, MuseIcons.calendar, compareByDescending { it.createdAt }),
    TITLE(R.string.knowledge_sort_title, MuseIcons.sort, compareBy { it.title.lowercase(Locale.getDefault()) }),
    SIZE(R.string.knowledge_sort_size, MuseIcons.database, compareByDescending { it.content.length }),
}

/**
 * v1.0.47 P7-3: 格式化文件大小为人类可读字符串。
 */
internal fun formatFileSize(bytes: Long): String = FileSizeFormatter.format(bytes)

/**
 * F-32: 判断文档是否为可编辑正文的文本型(md/markdown/txt/csv/json)。
 * PDF/docx/epub/ocr 等由解析器生成的拼接文本不属于"文本型",不提供正文直改功能,
 * 避免误改解析产物导致结构化信息损坏。
 */
internal fun isTextDoc(fileType: String): Boolean = when (fileType.lowercase(Locale.getDefault())) {
    "md", "markdown", "txt", "csv", "json" -> true
    else -> false
}
