@file:Suppress("FunctionNaming", "LongParameterList", "LongMethod", "CyclomaticComplexMethod", "TooManyFunctions", "ThrowsCount")

package io.zer0.muse.ui.knowledge

import io.zer0.muse.ui.common.settings.SettingsSwitchRow
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.room.withTransaction
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.knowledge.KnowledgeBaseEntity
import io.zer0.muse.data.knowledge.KnowledgeDocDao
import io.zer0.muse.data.knowledge.KnowledgeDocEntity
import io.zer0.muse.data.knowledge.KnowledgeFolderEntity
import io.zer0.muse.knowledge.ingest.KnowledgeImportService
import io.zer0.muse.knowledge.ingest.ParseCoverage
import io.zer0.muse.knowledge.integration.EvidenceSourceResolver
import io.zer0.muse.knowledge.storage.KnowledgeCoverTarget
import io.zer0.muse.knowledge.storage.KnowledgeDocumentMetadataEditor
import io.zer0.muse.knowledge.storage.KnowledgeDocumentMetadataEditor.Outcome
import io.zer0.muse.knowledge.storage.KnowledgeLibraryEdit
import io.zer0.muse.knowledge.study.StudyTopicStore
import io.zer0.muse.rag.KNOWLEDGE_DOCUMENT_PREVIEW_CHARS
import io.zer0.muse.rag.KeywordFallbackResult
import io.zer0.muse.rag.KnowledgeDocumentChanged
import io.zer0.muse.rag.KnowledgeFolderBrowser
import io.zer0.muse.rag.KnowledgeIndexOperation
import io.zer0.muse.rag.KnowledgeIndexOperations
import io.zer0.muse.rag.KnowledgeIndexTarget
import io.zer0.muse.rag.KnowledgeRestoreInProgress
import io.zer0.muse.tools.CoverImageProviderUnavailableException
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.MuseAnchoredMenu
import io.zer0.muse.ui.common.form.MuseChoiceRow
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.navigation.MuseTopBar
import io.zer0.muse.ui.common.state.MuseEmptyState
import io.zer0.muse.ui.common.state.MuseErrorStateBox
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.common.surface.MuseListItem
import io.zer0.muse.ui.common.surface.MusePageScaffold
import io.zer0.muse.ui.screen.KnowledgeSearchPassage
import io.zer0.muse.ui.screen.observeSearchMatches
import io.zer0.muse.ui.settings.SettingField
import io.zer0.muse.ui.theme.MuseDialogSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.util.launchSafely
import java.io.File
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.koin.compose.koinInject

// L-KUI1: 内容截断上限,防止超大文档导致 OOM
private const val MAX_CONTENT_LENGTH = KNOWLEDGE_DOCUMENT_PREVIEW_CHARS

internal fun sortLibraries(libraries: List<KnowledgeBaseEntity>, sort: KnowledgeSortMode): List<KnowledgeBaseEntity> = when (sort) {
    KnowledgeSortMode.UPDATED -> libraries.sortedByDescending { it.updatedAt }
    KnowledgeSortMode.CREATED -> libraries.sortedByDescending { it.createdAt }
    KnowledgeSortMode.TITLE -> libraries.sortedBy { it.name.lowercase() }
    KnowledgeSortMode.SIZE -> libraries.sortedByDescending { it.docCount }
}

private enum class KnowledgeLibraryChoice { Import, Study }

private data class KnowledgeFolderListing(val kbId: String, val folders: List<KnowledgeFolderEntity>, val paths: List<String>)

private data class KnowledgeSelectedSearchHit(val updatedAt: Long, val match: KeywordFallbackResult)

internal fun Outcome.errorMessage(): Int? = when (this) {
    Outcome.SAVED -> null
    Outcome.CHANGED -> R.string.knowledge_document_changed
    Outcome.UNAVAILABLE -> R.string.knowledge_document_unavailable
    Outcome.RESTORING -> R.string.knowledge_document_restore_busy
}

/** 解析覆盖度写入 metadata_json 的键(不新增 Room 列)。 */
private const val META_COVERAGE = "coverage"
private const val META_COVERAGE_NOTE = "coverageNote"

/**
 * 把解析覆盖度写进 metadata_json(与 folderPath 共存,不覆盖其它键)。
 */
internal fun withParseCoverage(metadataJson: String, coverage: io.zer0.muse.knowledge.ingest.ParseCoverage, coverageNote: String): String {
    val existing = runCatching {
        io.zer0.common.AppJson.parseToJsonElement(metadataJson).jsonObject
    }.getOrDefault(JsonObject(emptyMap()))
    val updated = JsonObject(
        existing + mapOf(
            META_COVERAGE to JsonPrimitive(coverage.name),
            META_COVERAGE_NOTE to JsonPrimitive(coverageNote.trim()),
        ),
    )
    return io.zer0.common.AppJson.encodeToString(JsonObject.serializer(), updated)
}

/** 读出文档的解析覆盖度;未写入过的旧文档返回 null(按完整处理,不改变旧行为)。 */
internal fun parseCoverageOf(metadataJson: String): io.zer0.muse.knowledge.ingest.ParseCoverage? = runCatching {
    io.zer0.common.AppJson.parseToJsonElement(metadataJson)
        .jsonObject[META_COVERAGE]
        ?.jsonPrimitive
        ?.content
}.getOrNull()?.let { name ->
    io.zer0.muse.knowledge.ingest.ParseCoverage.entries.firstOrNull { it.name == name }
}

internal fun parseCoverageNoteOf(metadataJson: String): String = resultOf {
    io.zer0.common.AppJson.parseToJsonElement(metadataJson).jsonObject[META_COVERAGE_NOTE]?.jsonPrimitive?.content.orEmpty()
}.onError { _, error ->
    Logger.w("KnowledgeReader", "Could not read document parsing details", error)
}.getOrNull().orEmpty()

private suspend fun deleteConfirmedDocument(doc: KnowledgeDocEntity, ragService: ConfirmedDocumentDeletion) =
    resultOf { ragService.deleteDocument(doc.id) }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun KnowledgeScreen(
    onBack: () -> Unit,
    dao: KnowledgeDocDao = koinInject(),
    ragService: io.zer0.muse.rag.RagService = koinInject(),
    documentParser: io.zer0.muse.doc.DocumentParser = koinInject(),
    ocrManager: io.zer0.muse.doc.OcrManager = koinInject(),
    settings: io.zer0.muse.data.SettingsRepository = koinInject(),
    // F-31: 知识库 DAO,用于列出"目标知识库"供导入选择
    kbDao: io.zer0.muse.data.knowledge.KnowledgeBaseDao = koinInject(),
    // v2.4.6: 文件夹 DAO — 让空文件夹可独立存在,并作为检索隔离单位
    folderDao: io.zer0.muse.data.knowledge.KnowledgeFolderDao = koinInject(),
    // v1.0.53: 封面库路由回调(文档详情 → 封面管理页)
    onOpenCoverManager: ((KnowledgeCoverTarget) -> Unit)? = null,
    // 知识库级联写操作(删库/目录重命名/目录删除)的唯一实现 —— 与知识库工具共用
    chunkDao: io.zer0.muse.data.knowledge.KnowledgeChunkDao = koinInject(),
    assistantRepository: io.zer0.muse.data.assistant.AssistantRepository = koinInject(),
    database: io.zer0.muse.data.session.MuseDb = koinInject(),
    appScope: kotlinx.coroutines.CoroutineScope = koinInject(),
    initialDocumentId: String? = null,
    initialCitation: io.zer0.ai.core.RagCitation? = null,
    onOpenStudyTopics: ((String) -> Unit)? = null,
    initialSearchQuery: String? = null,
    initialStudyTopicId: String? = null,
    initialSearchPassageKey: String? = null,
    manageOnly: Boolean = false,
    onOpenCoverLibrary: (() -> Unit)? = null,
    onOpenRagSettings: (() -> Unit)? = null,
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val localizedResources = LocalResources.current
    val metadataEditor = remember(database, dao) { KnowledgeDocumentMetadataEditor(database, dao) }
    val imports = koinInject<KnowledgeImportService>()
    val tasks by remember(imports) { imports.observeTasks() }.collectAsStateWithLifecycle(initialValue = emptyList())
    var showImportTasks by rememberSaveable { mutableStateOf(false) }
    var searching by rememberSaveable { mutableStateOf(false) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var searchLibraryId by rememberSaveable { mutableStateOf<String?>(null) }
    var searchFolderPath by rememberSaveable { mutableStateOf<String?>(null) }
    var focusSearch by remember { mutableStateOf(false) }
    var showSearchScope by rememberSaveable { mutableStateOf(false) }
    var sortMode by rememberSaveable { mutableStateOf(KnowledgeSortMode.UPDATED) }
    var enqueueFailures by rememberSaveable { mutableIntStateOf(0) }
    val historyPreferences = remember(context) {
        context.getSharedPreferences("knowledge_open_history", android.content.Context.MODE_PRIVATE)
    }
    var shelfMode by rememberSaveable { mutableStateOf(historyPreferences.getBoolean("shelf_mode", true)) }
    var recentIds by remember(historyPreferences) { mutableStateOf(readLibraryRecents(historyPreferences)) }
    DisposableEffect(historyPreferences) {
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { preferences, name ->
            if (name == LIBRARY_RECENTS_KEY) recentIds = readLibraryRecents(preferences)
        }
        historyPreferences.registerOnSharedPreferenceChangeListener(listener)
        onDispose { historyPreferences.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    var showManagement by rememberSaveable(manageOnly) { mutableStateOf(manageOnly) }
    var showLibraryStatus by rememberSaveable { mutableStateOf(false) }
    var statusDocumentId by rememberSaveable { mutableStateOf<String?>(null) }
    var bindingLibraryId by rememberSaveable { mutableStateOf<String?>(null) }
    var askTarget by remember { mutableStateOf<LibraryAskTarget?>(null) }
    val activeSpace by settings.currentSpaceIdFlow.collectAsStateWithLifecycle(initialValue = null)
    val spaceChangedAt by settings.currentSpaceChangedAtFlow.collectAsStateWithLifecycle(initialValue = null)
    val restoreRevision by ProcessWriteGate.restoreChanges.collectAsStateWithLifecycle()
    val documentLoad = remember(dao, activeSpace, spaceChangedAt, restoreRevision) { KnowledgeDocumentLoad() }
    var showSortMenu by remember { mutableStateOf(false) }
    val request = documentLoad.request
    val docs by produceState<List<KnowledgeDocEntity>?>(null, dao, documentLoad, request) {
        try {
            dao.observeLibraryDocuments().collect {
                if (documentLoad.receive(request, failed = false)) value = it
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w("KnowledgeScreen", "Could not load knowledge documents", e)
            documentLoad.receive(request, failed = true)
        }
    }
    var detailTarget by remember { mutableStateOf<KnowledgeDocEntity?>(null) }
    var selectedCover by remember { mutableStateOf<Pair<String, File>?>(null) }
    var selectedSearchHit by remember { mutableStateOf<KnowledgeSelectedSearchHit?>(null) }
    var detailDocumentId by rememberSaveable(initialDocumentId) { mutableStateOf(initialDocumentId) }
    var detailSearchQuery by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(dao, detailDocumentId) {
        val documentId = detailDocumentId ?: return@LaunchedEffect
        try {
            dao.observeLibraryDocument(documentId).collect { document ->
                detailTarget = document
                if (document == null) {
                    detailDocumentId = null
                    MuseToast.show(context.getString(R.string.knowledge_document_unavailable))
                } else if (detailDocumentId == document.id && recentIds.firstOrNull() != document.id && initialCitation == null) {
                    recentIds = recordLibraryRecent(historyPreferences, document.id)
                }
            }
        } catch (error: kotlinx.coroutines.CancellationException) {
            throw error
        } catch (error: Exception) {
            Logger.w("KnowledgeScreen", "Could not load knowledge document", error)
            detailTarget = null
            detailDocumentId = null
            MuseToast.show(context.getString(R.string.common_load_failed))
        }
    }
    // F-32: 文档重命名 / 正文编辑目标
    var renameTarget by remember { mutableStateOf<KnowledgeDocEntity?>(null) }
    var editContentTarget by remember { mutableStateOf<KnowledgeDocEntity?>(null) }
    var importing by remember { mutableStateOf(false) }
    // v1.67-A: 重新索引状态
    val indexOperations: KnowledgeIndexOperations = koinInject()
    val indexOperation by indexOperations.state.collectAsStateWithLifecycle()
    val reindexing = indexOperation is KnowledgeIndexOperation.Running
    var reindexDialogVisible by rememberSaveable { mutableStateOf(false) }
    // v1.0.53: AI 封面生成状态
    var coverJob by remember { mutableStateOf<Job?>(null) }
    var generatingCoverId by remember { mutableStateOf<String?>(null) }
    var coverConfirmation by remember { mutableStateOf<KnowledgeDocEntity?>(null) }
    var coverFeedback by remember { mutableStateOf<Pair<String, Int>?>(null) }
    val coverGenerator: io.zer0.muse.tools.CoverGenerator = koinInject()
    // v1.0.47 P7-3: 文件过大友好提示

    // 文件选择器的结果只使用当前这次选择所关联的目标。
    var importTargetKbId by rememberSaveable { mutableStateOf<String?>(null) }
    var importTargetFolderPath by rememberSaveable { mutableStateOf("") }
    var importSelectionGeneration by rememberSaveable { mutableStateOf(0L) }
    var confirmedImportLibrary by rememberSaveable { mutableStateOf<String?>(null) }
    var confirmImport by rememberSaveable { mutableStateOf(false) }
    var importAssistantLookup by rememberSaveable { mutableStateOf(true) }
    var browsingKbId by rememberSaveable { mutableStateOf<String?>(null) }
    var currentFolderPath by rememberSaveable { mutableStateOf("") }
    var moveFolderTarget by remember { mutableStateOf<KnowledgeDocEntity?>(null) }
    var libraryChoice by rememberSaveable { mutableStateOf<KnowledgeLibraryChoice?>(null) }
    // 选完文件、还没决定导入到哪个库的那一批（普通文件才需要走这一步；压缩包直接开始）
    var pendingImportUris by rememberSaveable { mutableStateOf(arrayListOf<Uri>()) }
    val observedLibraries by kbDao.observeAll().collectAsStateWithLifecycle(initialValue = null)
    val kbs = remember(observedLibraries, sortMode, localizedResources) {
        sortLibraries(observedLibraries.orEmpty().map { kb ->
            kb.copy(
                name = localizedResources.defaultLibraryName(kb.id, kb.name),
                description = localizedResources.defaultLibraryDescription(kb.id, kb.description),
            )
        }, sortMode)
    }
    val normalizedQuery = searchQuery.trim()
    val folderScopePath = searchFolderPath
    val queryLibrary = searchLibraryId
    val searchResult = key(searching, normalizedQuery, queryLibrary, folderScopePath, docs, request) {
        produceState<Ui106LibrarySearchResult>(Ui106LibrarySearchResult.Loading) {
            val documents = docs
            if (!searching || normalizedQuery.isBlank() || documents == null) return@produceState
            delay(300)
            val permitted = documents.filter { doc ->
                !doc.isInternal && (queryLibrary == null || doc.kbId == queryLibrary) &&
                    (folderScopePath == null || KnowledgeFolderBrowser.isWithin(KnowledgeFolderBrowser.folderPath(doc), folderScopePath))
            }.map { it.id }
            val result = resultOf {
                val matches = permitted.chunked(800).flatMap { ids ->
                    dao.observeSearchMatches(normalizedQuery, permittedIds = ids).first()
                }
                val indexed = permitted.chunked(800).flatMap { ids ->
                    ragService.searchIndexedKnowledge(normalizedQuery, 50, ids, assistantUse = false)
                }.sortedByDescending { it.score }
                val byDoc = indexed.distinctBy { it.docId }.associateBy { it.docId }
                val exact = matches.map { match ->
                    byDoc[match.id] ?: KeywordFallbackResult(match.id, match.title, match.passages.firstOrNull()?.text.orEmpty())
                }
                Ui106LibrarySearchResult.Found((exact + indexed).distinctBy { it.docId }.take(50).associateBy { it.docId })
            }.onError { _, error ->
                Logger.w("KnowledgeScreen", "Could not search indexed passages", error)
            }
            value = result.getOrNull() ?: Ui106LibrarySearchResult.Failed
        }.value
    }
    val searchLoading = searching && normalizedQuery.isNotEmpty() && searchResult == Ui106LibrarySearchResult.Loading
    val searchFailed = searching && searchResult == Ui106LibrarySearchResult.Failed
    val searchHitByDocument = (searchResult as? Ui106LibrarySearchResult.Found)?.hits.orEmpty()
    val selectedLibrary = kbs.firstOrNull { it.id == browsingKbId }
    val folderListing by produceState<KnowledgeFolderListing?>(null, database, browsingKbId) {
        value = null
        val kb = browsingKbId ?: return@produceState
        try {
            database.invalidationTracker.createFlow("knowledge_folders", "knowledge_docs").collect {
                value = database.withTransaction {
                    val folders = folderDao.getByKb(kb)
                    val paths = folders.map { KnowledgeFolderBrowser.normalize(it.path) } + dao.getLibraryPlacements(kb).map {
                        KnowledgeFolderBrowser.folderPath(it.filePath, it.metadataJson)
                    }
                    KnowledgeFolderListing(kb, folders, paths)
                }
            }
        } catch (error: kotlinx.coroutines.CancellationException) {
            throw error
        } catch (error: Exception) {
            Logger.w("KnowledgeScreen", "Could not load the knowledge folder tree", error)
            MuseToast.show(context.getString(R.string.common_load_failed))
        }
    }
    val explicitFolders = folderListing?.takeIf { it.kbId == browsingKbId }?.folders.orEmpty()
    LaunchedEffect(observedLibraries, browsingKbId) {
        val libraries = observedLibraries ?: return@LaunchedEffect
        val current = browsingKbId ?: return@LaunchedEffect
        if (libraries.none { it.id == current }) {
            browsingKbId = null
            currentFolderPath = ""
        }
    }
    LaunchedEffect(folderListing) {
        val listing = folderListing?.takeIf { it.kbId == browsingKbId } ?: return@LaunchedEffect
        currentFolderPath = KnowledgeFolderBrowser.nearestExistingFolder(currentFolderPath, listing.paths)
    }

    // v2.4.6: 知识库生命周期(KB 新建/重命名/删除/重索引) — 从管理页合并进来
    var editingKb by rememberSaveable { mutableStateOf<KnowledgeLibraryEdit?>(null) }
    var deletingKb by remember { mutableStateOf<LibraryDeleteRequest?>(null) }
    var reindexConfirmKb by remember { mutableStateOf<io.zer0.muse.data.knowledge.KnowledgeBaseEntity?>(null) }
    // v2.4.6: 文件夹生命周期(新建/重命名/删除)
    var folderRequest by rememberSaveable { mutableStateOf<KnowledgeFolderRequest?>(null) }

    // 知识库级联写操作的共享实现:UI 与 knowledge_delete_kb 工具必须走同一套语义,
    // 否则助手的知识库/文件夹绑定会在删库后变成失效引用。
    val cascade = remember(dao, chunkDao, kbDao, folderDao, ragService, assistantRepository, database) {
        io.zer0.muse.tools.KnowledgeCascade(
            docDao = dao,
            chunkDao = chunkDao,
            kbDao = kbDao,
            folderDao = folderDao,
            ragService = ragService,
            assistantRepository = assistantRepository,
            db = database,
        )
    }

    val currentRagConfig by settings.ragConfigFlow.collectAsStateWithLifecycle(initialValue = io.zer0.muse.rag.RagConfig())
    val lastEmbedKey by settings.lastEmbeddingModelKeyFlow.collectAsStateWithLifecycle(initialValue = null)
    val currentEmbedKey = io.zer0.muse.rag.RagConfig.embeddingModelKey(currentRagConfig)
    val embeddingMigrated by remember(dao, currentEmbedKey, lastEmbedKey) {
        dao.observeLibraryEmbeddingMismatch(currentEmbedKey, lastEmbedKey)
    }.collectAsStateWithLifecycle(initialValue = false)

    fun startImport(uris: List<Uri>, targetKbId: String, targetFolderPath: String?, assistantLookup: Boolean) {
        if (importing || uris.isEmpty()) return
        importing = true
        enqueueFailures = 0
        val generation = ProcessWriteGate.generation
        scope.launch {
            try {
                uris.forEach { uri ->
                    if (ProcessWriteGate.restoring || ProcessWriteGate.generation != generation) {
                        enqueueFailures++
                        return@forEach
                    }
                    persistKnowledgeUriReadPermission(context, uri)
                    resultOf { imports.enqueue(uri, targetKbId, targetFolderPath.orEmpty(), assistantLookup = assistantLookup) }
                        .onError { _, error ->
                            Logger.w("KnowledgeScreen", "Could not queue document import", error)
                            enqueueFailures++
                        }
                }
                showImportTasks = true
            } finally {
                importing = false
            }
        }
    }

    // v2.6.x: 导入支持多选批量。目标知识库/文件夹在启动前算好,避免逐文件重算。
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        val target = importTargetKbId
        val folder = importTargetFolderPath
        importTargetKbId = null
        if (uris.isEmpty()) {
            importTargetFolderPath = ""
            return@rememberLauncherForActivityResult
        }
        if (ProcessWriteGate.restoring || ProcessWriteGate.generation != importSelectionGeneration) {
            importTargetFolderPath = ""
            MuseToast.show(context.getString(R.string.ui107_library_scope_changed))
            return@rememberLauncherForActivityResult
        }
        pendingImportUris = ArrayList(uris)
        if (uris.all { uri -> isArchiveUri(context, uri) }) {
            confirmedImportLibrary = null
            importTargetFolderPath = ""
            confirmImport = true
        } else if (target != null) {
            confirmedImportLibrary = target
            importTargetFolderPath = folder
            confirmImport = true
        } else {
            libraryChoice = KnowledgeLibraryChoice.Import
        }
    }

    var replacementId by rememberSaveable { mutableStateOf<String?>(null) }
    var replacementVersion by rememberSaveable { mutableStateOf(0L) }
    var replacementGeneration by rememberSaveable { mutableStateOf(0L) }
    val replaceSource = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val id = replacementId
        val version = replacementVersion
        val generation = replacementGeneration
        replacementId = null
        if (uri != null) {
            scope.launch {
                resultOf {
                    val target = id?.let { dao.getLibraryDocument(it) }
                    if (target == null || target.updatedAt != version || ProcessWriteGate.restoring ||
                        generation != ProcessWriteGate.generation
                    ) {
                        MuseToast.show(context.getString(R.string.knowledge_document_changed))
                        return@resultOf
                    }
                    persistKnowledgeUriReadPermission(context, uri)
                    imports.enqueue(uri, target.kbId, KnowledgeFolderBrowser.folderPath(target), target)
                    showImportTasks = true
                }.onError { _, error ->
                    Logger.w("KnowledgeScreen", "Could not queue a replacement file", error)
                    MuseToast.show(context.getString(R.string.knowledge_import_status_failed))
                }
            }
        }
    }

    fun replaceDocumentSource(document: KnowledgeDocEntity) {
        replacementId = document.id
        replacementVersion = document.updatedAt
        replacementGeneration = ProcessWriteGate.generation
        if (!replaceSource.launchSafely(arrayOf("*/*"), context)) replacementId = null
    }

    fun launchImportPicker(targetKb: String? = null, targetFolder: String = "") {
        if (importing) return
        importAssistantLookup = true
        importSelectionGeneration = ProcessWriteGate.generation
        importTargetKbId = targetKb
        importTargetFolderPath = targetFolder
        if (!importLauncher.launchSafely(arrayOf("*/*"), context)) {
            importTargetKbId = null
            importTargetFolderPath = ""
        }
    }

    fun startReindex(target: KnowledgeIndexTarget) {
        indexOperations.start(target)
        reindexDialogVisible = true
    }

    fun generateCoverFor(doc: KnowledgeDocEntity) {
        if (generatingCoverId != null) return
        val target = KnowledgeCoverTarget(doc)
        coverFeedback = null
        generatingCoverId = doc.id
        coverJob = scope.launch {
            try {
                val excerpt = doc.content.take(200).let { if (it.lastOrNull()?.isHighSurrogate() == true) it.dropLast(1) else it }
                val item = coverGenerator.generateCover(doc.title, excerpt).getOrThrow()
                val outcome = metadataEditor.applyCover(target, item.fileName, generatedFrom = doc)
                val message = if (outcome == Outcome.SAVED) R.string.cover_applied else R.string.knowledge_cover_saved_to_library
                if (outcome != Outcome.SAVED) coverFeedback = doc.id to message
                MuseToast.show(context.getString(message))
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Logger.w("KnowledgeScreen", "Could not generate or apply the document cover", error)
                val message = (error as? CoverImageProviderUnavailableException)?.messageResource
                    ?: R.string.knowledge_cover_generation_failed
                coverFeedback = doc.id to message
            } finally {
                generatingCoverId = null
                coverJob = null
            }
        }
    }

    val focusManager = LocalFocusManager.current
    val closeReader: () -> Unit = {
        if (initialDocumentId != null) onBack() else detailDocumentId = null
    }
    val backToLibrary: () -> Unit = {
        when {
            searching -> {
                focusManager.clearFocus()
                searching = false
                searchQuery = ""
                showSearchScope = false
            }
            currentFolderPath.isNotBlank() -> currentFolderPath = KnowledgeFolderBrowser.parent(currentFolderPath)
            browsingKbId != null -> browsingKbId = null
            showManagement && !manageOnly -> showManagement = false
            else -> onBack()
        }
    }
    BackHandler {
        if (detailDocumentId != null) closeReader() else backToLibrary()
    }
    val libraryScroll = rememberSaveableStateHolder()
    val startSearch = {
        libraryScroll.removeState("search")
        searchLibraryId = selectedLibrary?.id
        searchFolderPath = currentFolderPath.takeIf { selectedLibrary != null && it.isNotEmpty() }
        searchQuery = ""
        focusSearch = true
        searching = true
    }
    val openDocument: (KnowledgeDocEntity, File?) -> Unit = { doc, cover ->
        focusManager.clearFocus()
        detailSearchQuery = searchQuery.trim().takeIf { searching && it.isNotEmpty() }
        selectedSearchHit = searchHitByDocument[doc.id]?.let { KnowledgeSelectedSearchHit(doc.updatedAt, it) }
        selectedCover = cover?.let { doc.id to it }
        detailTarget = doc
        detailDocumentId = doc.id
    }
    val rowActions: (KnowledgeBaseEntity) -> KbRowActions = { kb ->
        KbRowActions(
            onOpen = {
                browsingKbId = kb.id
                currentFolderPath = ""
            },
            onEdit = {
                observedLibraries?.firstOrNull { it.id == kb.id }?.let { original ->
                    editingKb = KnowledgeLibraryEdit(original.id, original.name, original.description)
                }
            },
            onDelete = { deletingKb = LibraryDeleteRequest(kb.id, kb.name) },
            onReindex = { if (reindexing) reindexDialogVisible = true else reindexConfirmKb = kb },
            onAddDocument = { launchImportPicker(kb.id) },
        )
    }
    val scopeChoices = remember(kbs) { kbs.associateBy { it.id } }
    val libraryStatus = remember(docs, tasks, scopeChoices) {
        libraryStatusCounts(docs.orEmpty(), tasks, scopeChoices.keys)
    }
    val searchScopeLabel = when {
        observedLibraries != null && searchLibraryId?.let { it !in scopeChoices } == true ->
            stringResource(R.string.ui107_library_scope_unavailable)
        searchFolderPath != null -> searchFolderPath.orEmpty()
        else -> searchLibraryId?.let(scopeChoices::get)?.name ?: stringResource(R.string.ui106_library_all)
    }
    val inOverview = browsingKbId == null
    val scrollKey = when {
        searching -> "search"
        inOverview -> when {
            showManagement -> "management"
            shelfMode -> "shelf"
            else -> "list"
        }
        else -> "folder:$browsingKbId/$currentFolderPath"
    }
    val readerScroll = rememberSaveableStateHolder()
    val readerKey = detailTarget?.let { "${it.id}:${it.contentHash}" }
    var previousReaderKey by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(readerKey, detailDocumentId) {
        if (readerKey != null && detailTarget?.id == detailDocumentId && readerKey != previousReaderKey) {
            previousReaderKey?.let(readerScroll::removeState)
            previousReaderKey = readerKey
        }
    }

    KnowledgeReaderTransition(
        showingReader = detailDocumentId != null && detailTarget?.id == detailDocumentId,
        list = {
            MusePageScaffold(
                topBar = {
                    MuseTopBar(
                        title = when {
                            searching -> stringResource(R.string.ui106_library_search)
                            currentFolderPath.isNotEmpty() -> currentFolderPath.substringAfterLast('/')
                            showManagement && inOverview -> stringResource(R.string.ui107_library_manage)
                            else -> selectedLibrary?.name ?: stringResource(R.string.knowledge_title)
                        },
                        onBack = backToLibrary,
                        actions = {
                            if (!searching) {
                                onOpenStudyTopics?.let { open ->
                                    MuseTactileButton(
                                        icon = MuseIcons.school,
                                        onClick = {
                                            val direct = selectedLibrary ?: kbs.singleOrNull()
                                            if (direct != null) open(direct.id) else libraryChoice = KnowledgeLibraryChoice.Study
                                        },
                                        contentDescription = stringResource(R.string.study_topics_title),
                                        enabled = kbs.isNotEmpty(),
                                    )
                                }
                                Box {
                                    var expanded by remember { mutableStateOf(false) }
                                    MuseTactileButton(
                                        icon = MuseIcons.moreVertical,
                                        onClick = { expanded = true },
                                        contentDescription = stringResource(R.string.action_more),
                                    )
                                    MuseAnchoredMenu(expanded, onDismissRequest = { expanded = false }, alignEnd = true) {
                                        if (inOverview && !showManagement) {
                                            MuseListItem(
                                                onClick = {
                                                    expanded = false
                                                    showManagement = true
                                                },
                                                headlineContent = { Text(stringResource(R.string.ui107_library_manage)) },
                                            )
                                        }
                                        onOpenCoverLibrary?.let { open ->
                                            MuseListItem(
                                                onClick = {
                                                    expanded = false
                                                    open()
                                                },
                                                headlineContent = { Text(stringResource(R.string.cover_library_title)) },
                                            )
                                        }
                                        onOpenRagSettings?.let { open ->
                                            MuseListItem(
                                                onClick = {
                                                    expanded = false
                                                    open()
                                                },
                                                headlineContent = { Text(stringResource(R.string.ui107_library_rag_settings)) },
                                            )
                                        }
                                        selectedLibrary?.let { kb ->
                                            MuseListItem(
                                                onClick = {
                                                    expanded = false
                                                    askTarget = LibraryAskTarget(kb.id, kb.name, folder = currentFolderPath)
                                                },
                                                headlineContent = { Text(stringResource(R.string.ui107_library_ask_scope)) },
                                            )
                                            MuseListItem(
                                                onClick = {
                                                    expanded = false
                                                    bindingLibraryId = kb.id
                                                },
                                                headlineContent = { Text(stringResource(R.string.ui107_library_assistant_access)) },
                                            )
                                        }
                                        MuseListItem(
                                            onClick = {
                                                expanded = false
                                                showImportTasks = true
                                            },
                                            headlineContent = { Text(stringResource(R.string.knowledge_import_tasks)) },
                                        )
                                        MuseListItem(
                                            onClick = {
                                                expanded = false
                                                showSortMenu = true
                                            },
                                            headlineContent = { Text(stringResource(R.string.knowledge_sort)) },
                                        )
                                        if (indexOperation != null) {
                                            MuseListItem(
                                                onClick = {
                                                    expanded = false
                                                    reindexDialogVisible = true
                                                },
                                                headlineContent = {
                                                    Text(stringResource(if (reindexing) R.string.knowledge_index_progress else R.string.knowledge_index_result))
                                                },
                                            )
                                        }
                                        if (!reindexing) {
                                            MuseListItem(
                                                onClick = {
                                                    expanded = false
                                                    startReindex(KnowledgeIndexTarget.KeywordRepair)
                                                },
                                                headlineContent = { Text(stringResource(R.string.knowledge_keyword_repair)) },
                                            )
                                        }
                                        selectedLibrary?.let { kb ->
                                            MuseListItem(
                                                onClick = {
                                                    expanded = false
                                                    rowActions(kb).onEdit()
                                                },
                                                headlineContent = { Text(stringResource(R.string.kb_manage_edit)) },
                                            )
                                            MuseListItem(
                                                onClick = {
                                                    expanded = false
                                                    rowActions(kb).onReindex()
                                                },
                                                headlineContent = {
                                                    Text(stringResource(if (reindexing) R.string.knowledge_index_progress else R.string.kb_reindex_all))
                                                },
                                            )
                                        }
                                    }
                                }
                            }
                        },
                    )
                },
                bottomBar = {
                    if (!searching) {
                        val importLabel = stringResource(R.string.knowledge_import)
                        Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background).navigationBarsPadding()) {
                            Ui106LibraryAction(
                                label = stringResource(if (inOverview) R.string.ui106_library_import else R.string.ui110_library_add_material),
                                icon = MuseIcons.upload,
                                onClick = { launchImportPicker(selectedLibrary?.id, currentFolderPath) },
                                enabled = !importing,
                                emphasis = true,
                                modifier = Modifier.fillMaxWidth().padding(horizontal = MusePaddings.screen, vertical = MuseSpacing.sm)
                                    .testTag("ui106_library_import").semantics { contentDescription = importLabel },
                            )
                        }
                    }
                },
            ) { inset ->
                BoxWithConstraints(
                    Modifier.fillMaxSize().padding(inset).imePadding()
                        .then(if (searching) Modifier.navigationBarsPadding() else Modifier)
                        .padding(horizontal = MusePaddings.screen),
                ) {
                    val shelfColumns = if (maxWidth >= MusePaddings.previewThumb * 3 && LocalDensity.current.fontScale < 1.35f) 2 else 1
                    val libraryRows = remember(kbs, shelfColumns) { kbs.chunked(shelfColumns) }
                    val folderId = browsingKbId
                    val visibleDocs = remember(docs, sortMode) { docs.orEmpty().filterNot { it.isInternal }.sortedWith(sortMode.comparator) }
                    val libraryDocuments = remember(visibleDocs, folderId) { visibleDocs.filter { it.kbId == folderId } }
                    val childFolders = remember(libraryDocuments, currentFolderPath, explicitFolders) {
                        ui106ChildFolders(libraryDocuments, explicitFolders, currentFolderPath)
                    }
                    val folderFiles = remember(libraryDocuments, currentFolderPath) {
                        KnowledgeFolderBrowser.documentsInFolder(libraryDocuments, currentFolderPath)
                    }
                    val visibleById = remember(visibleDocs) { visibleDocs.associateBy { it.id } }
                    val recentDocs = remember(recentIds, visibleById, scopeChoices) {
                        recentIds.mapNotNull(visibleById::get).filter { it.kbId in scopeChoices }
                    }
                    val resultDocs = remember(searchHitByDocument, visibleById, sortMode) {
                        searchHitByDocument.keys.mapNotNull(visibleById::get).sortedWith(sortMode.comparator)
                    }
                    val attentionImports = tasks.count { it.needsUi106Attention() } + enqueueFailures
                    val activeImports = tasks.count { !it.state.isTerminal }
                    libraryScroll.SaveableStateProvider(scrollKey) {
                        val listState = rememberLazyListState()
                        PullToRefreshBox(
                            isRefreshing = documentLoad.refreshing,
                            onRefresh = documentLoad::refresh,
                            modifier = Modifier.fillMaxSize(),
                        ) {
                            LazyColumn(
                                state = listState,
                                contentPadding = PaddingValues(vertical = MuseSpacing.sm),
                                verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                                modifier = Modifier.fillMaxSize().testTag("ui106_library_content"),
                            ) {
                                if (searching) {
                                    item(key = "search-input") {
                                        Ui106LibrarySearchField(searchQuery, { searchQuery = it }, focusSearch, { focusSearch = false })
                                    }
                                    item(key = "search-scope") {
                                        MuseChoiceRow(
                                            title = stringResource(R.string.ui106_library_scope, searchScopeLabel),
                                            trailingIcon = MuseIcons.chevronDown,
                                            onClick = {
                                                focusManager.clearFocus()
                                                showSearchScope = true
                                            },
                                            modifier = Modifier.fillMaxWidth().padding(vertical = MuseSpacing.sm).testTag("ui106_library_scope"),
                                        )
                                    }
                                } else {
                                    item(key = "search-entry") {
                                        Ui106LibraryAction(
                                            label = stringResource(R.string.ui106_library_search),
                                            icon = MuseIcons.search,
                                            onClick = startSearch,
                                            modifier = Modifier.fillMaxWidth().padding(bottom = MuseSpacing.sm).testTag("ui106_library_search"),
                                        )
                                    }
                                }
                                if (!searching && inOverview && !showManagement && recentDocs.isNotEmpty()) {
                                    item(key = "recent-heading") {
                                        Ui106LibraryHeading(stringResource(R.string.ui106_library_recent), Modifier.padding(bottom = MuseSpacing.sm))
                                    }
                                    items(recentDocs, key = { "recent:${it.id}" }) { recent ->
                                        Ui106LibraryRecent(recent, scopeChoices[recent.kbId]?.name.orEmpty()) { cover ->
                                            openDocument(recent, cover)
                                        }
                                    }
                                }
                                if (!searching && inOverview && showManagement && docs != null && observedLibraries != null) {
                                    item(key = "library-status") {
                                        LibraryStatusOverview(libraryStatus) { showLibraryStatus = true }
                                    }
                                }
                                if (!searching && (attentionImports > 0 || activeImports > 0)) {
                                    item(key = "import-status") {
                                        Ui106LibraryAction(
                                            label = stringResource(R.string.knowledge_import_tasks),
                                            detail = when {
                                                attentionImports > 0 -> stringResource(R.string.ui106_library_import_attention, attentionImports)
                                                activeImports > 0 -> stringResource(R.string.ui106_library_import_active, activeImports)
                                                else -> null
                                            },
                                            icon = MuseIcons.clock,
                                            trailingIcon = MuseIcons.chevronRight,
                                            onClick = { showImportTasks = true },
                                            modifier = Modifier.fillMaxWidth().padding(top = MuseSpacing.md),
                                        )
                                    }
                                }
                                if (!searching) {
                                    indexOperation?.let { operation ->
                                        item(key = "index-status") {
                                            Box(Modifier.padding(top = MuseSpacing.md)) {
                                                KnowledgeIndexNotice(operation, onOpen = { reindexDialogVisible = true })
                                            }
                                        }
                                    }
                                    if (embeddingMigrated && !reindexing) {
                                        item(key = "embedding-migrated") {
                                            Ui106LibraryAction(
                                                label = stringResource(R.string.knowledge_reindex),
                                                detail = stringResource(R.string.knowledge_embedding_migrated),
                                                icon = MuseIcons.refresh,
                                                onClick = { startReindex(KnowledgeIndexTarget.AllLibraries) },
                                                modifier = Modifier.fillMaxWidth().padding(top = MuseSpacing.md),
                                            )
                                        }
                                    }
                                }
                                val failed = documentLoad.failed || searchFailed
                                if (failed) {
                                    item(key = "load-error") {
                                        MuseErrorStateBox(
                                            message = stringResource(R.string.common_load_failed),
                                            onRetry = documentLoad::refresh,
                                        )
                                    }
                                }
                                when {
                                    failed || !documentLoad.writable(request) && docs != null -> Unit
                                    searching && searchQuery.isBlank() -> Unit
                                    docs == null || observedLibraries == null || searchLoading -> item(key = "loading") {
                                        Box(Modifier.fillMaxWidth().padding(MuseSpacing.xl), contentAlignment = Alignment.Center) { MuseSpinner() }
                                    }
                                    searching -> {
                                        if (resultDocs.isEmpty()) {
                                            item(key = "no-results") {
                                                MuseEmptyState(icon = MuseIcons.search, title = stringResource(R.string.knowledge_no_match_title))
                                            }
                                        }
                                    }
                                    inOverview -> {
                                        if (!showManagement) {
                                            item(key = "shelf-heading") {
                                                Row(
                                                    Modifier.fillMaxWidth().padding(top = MuseSpacing.sm),
                                                    horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                ) {
                                                    if (recentDocs.isNotEmpty()) {
                                                        Ui106LibraryHeading(stringResource(R.string.ui106_library_my_libraries), Modifier.weight(1f))
                                                    } else {
                                                        Spacer(Modifier.weight(1f))
                                                    }
                                                    Ui106LibraryLayoutSelector(shelfMode) { useShelf ->
                                                        shelfMode = useShelf
                                                        historyPreferences.edit().putBoolean("shelf_mode", useShelf).apply()
                                                    }
                                                }
                                            }
                                        }
                                        item(key = "create-library") {
                                            Ui106LibraryAction(
                                                label = stringResource(R.string.kb_manage_create),
                                                icon = MuseIcons.plus,
                                                onClick = { editingKb = KnowledgeLibraryEdit() },
                                                modifier = Modifier.fillMaxWidth().padding(bottom = MuseSpacing.sm),
                                            )
                                        }
                                        if (kbs.isEmpty()) {
                                            item(key = "no-libraries") {
                                                MuseEmptyState(icon = MuseIcons.bookOpen, title = stringResource(R.string.knowledge_empty_title))
                                            }
                                        } else if (shelfMode && !showManagement) {
                                            items(libraryRows, key = { "shelf:${it.first().id}" }) { row ->
                                                Row(
                                                    Modifier.fillMaxWidth().padding(bottom = MuseSpacing.xs),
                                                    horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                                                ) {
                                                    row.forEach { kb ->
                                                        key(kb.id) {
                                                            Ui106LibraryShelfTile(
                                                                kb,
                                                                rowActions(kb),
                                                                reindexing,
                                                                Modifier.weight(1f),
                                                            )
                                                        }
                                                    }
                                                    if (row.size < shelfColumns) Spacer(Modifier.weight(1f))
                                                }
                                            }
                                        } else {
                                            items(kbs, key = { "library:${it.id}" }) { kb ->
                                                KbRow(kb, rowActions(kb), reindexing)
                                            }
                                        }
                                    }
                                    folderId != null -> {
                                        if (currentFolderPath.isNotEmpty()) {
                                            item(key = "folder-context") {
                                                val parent = currentFolderPath.substringBeforeLast('/', "")
                                                LibraryLocationText(listOfNotNull(selectedLibrary?.name, parent.takeIf(String::isNotBlank)).joinToString(" / "))
                                            }
                                        } else {
                                            selectedLibrary?.description?.takeIf(String::isNotBlank)?.let { description ->
                                                item(key = "folder-context") {
                                                    Text(description, style = MaterialTheme.typography.bodyMedium)
                                                }
                                            }
                                        }
                                        if (childFolders.isNotEmpty()) {
                                            item(key = "folder-heading") {
                                                Ui106LibraryHeading(stringResource(R.string.ui106_library_folders), Modifier.padding(vertical = MuseSpacing.sm))
                                            }
                                            items(childFolders, key = { "folder:${it.path}" }) { folder ->
                                                Ui106LibraryFolderRow(
                                                    title = folder.name,
                                                    documentCount = folder.documentCount,
                                                    onOpen = { currentFolderPath = folder.path },
                                                    onRename = { folderRequest = KnowledgeFolderRequest(KnowledgeFolderAction.Rename, folderId, folder.path) },
                                                    onDelete = { folderRequest = KnowledgeFolderRequest(KnowledgeFolderAction.Delete, folderId, folder.path) },
                                                )
                                            }
                                        }
                                        item(key = "new-folder") {
                                            Ui106LibraryAction(
                                                label = stringResource(R.string.knowledge_folder_new),
                                                icon = MuseIcons.folderPlus,
                                                onClick = { folderRequest = KnowledgeFolderRequest(KnowledgeFolderAction.Create, folderId, currentFolderPath) },
                                                modifier = Modifier.fillMaxWidth().padding(vertical = MuseSpacing.sm),
                                            )
                                        }
                                        if (folderFiles.isNotEmpty() && childFolders.isNotEmpty()) {
                                            item(key = "file-heading") {
                                                Ui106LibraryHeading(stringResource(R.string.ui106_library_files), Modifier.padding(vertical = MuseSpacing.sm))
                                            }
                                        } else if (folderFiles.isEmpty() && childFolders.isEmpty()) {
                                            item(key = "empty-folder") {
                                                MuseEmptyState(
                                                    icon = MuseIcons.folder,
                                                    title = stringResource(R.string.ui106_library_folder_empty),
                                                )
                                            }
                                        }
                                    }
                                }
                                val listingDocs = when {
                                    !documentLoad.writable(request) || searchFailed || searchLoading || docs == null -> emptyList()
                                    searching -> resultDocs
                                    !inOverview -> folderFiles
                                    else -> emptyList()
                                }
                                items(listingDocs, key = { "document:${it.id}" }) { doc ->
                                    val coverage = remember(doc.metadataJson) { parseCoverageOf(doc.metadataJson) }
                                    val brokenIndex = doc.embeddingModel == KnowledgeDocDao.INDEX_BROKEN_SENTINEL
                                    val status = when {
                                        coverage == ParseCoverage.PARTIAL -> R.string.knowledge_doc_partial_badge
                                        coverage == ParseCoverage.NO_TEXT -> R.string.knowledge_status_needs_recognition
                                        coverage == ParseCoverage.FAILED -> R.string.ux89_knowledge_parse_failed
                                        doc.content.isBlank() && doc.chunkCount <= 0 -> R.string.ux89_knowledge_parse_pending
                                        brokenIndex -> R.string.ui106_library_readable
                                        doc.chunkCount > 0 -> R.string.ui110_reader_personal_search_available
                                        else -> R.string.ui106_library_readable
                                    }
                                    Ui106LibraryDocumentRow(
                                        document = doc,
                                        sharedCover = selectedCover?.takeIf { it.first == doc.id }?.second,
                                        statuses = listOfNotNull(
                                            stringResource(status),
                                            if (brokenIndex) stringResource(R.string.ux89_knowledge_index_failed) else null,
                                        ),
                                        problem = brokenIndex || coverage == ParseCoverage.FAILED || coverage == ParseCoverage.NO_TEXT,
                                        resultLocation = if (searching) {
                                            listOfNotNull(scopeChoices[doc.kbId]?.name, KnowledgeFolderBrowser.folderPath(doc).takeIf(String::isNotBlank))
                                                .joinToString(" / ").takeIf(String::isNotBlank)
                                        } else {
                                            null
                                        },
                                        snippet = searchHitByDocument[doc.id]?.snippet?.takeIf { searching && it.isNotBlank() },
                                        onOpen = { cover -> openDocument(doc, cover) },
                                        onStatus = { statusDocumentId = doc.id },
                                        deletionScope = documentLoad,
                                        captureDelete = capture@{
                                            val space = activeSpace ?: return@capture null
                                            val epoch = spaceChangedAt ?: return@capture null
                                            if (!documentLoad.writable(request) || ProcessWriteGate.restoring) return@capture null
                                            ConfirmedDocumentDeletion(
                                                doc, space, epoch, ProcessWriteGate.generation, documentLoad, request, settings, ragService,
                                            )
                                        },
                                        onDelete = { confirmed, onResult ->
                                            scope.launch {
                                                PendingDocumentDeletes.run(doc.id) {
                                                    deleteConfirmedDocument(doc, confirmed)
                                                        .onSuccess {
                                                            onResult(null)
                                                            documentLoad.refresh()
                                                            MuseToast.show(context.getString(R.string.knowledge_deleted))
                                                        }
                                                        .onError { message, error ->
                                                            Logger.w("KnowledgeScreen", "Could not delete knowledge document", error)
                                                            if (error is KnowledgeDocumentChanged) {
                                                                onResult(null)
                                                                documentLoad.refresh()
                                                                MuseToast.show(context.getString(R.string.knowledge_document_changed))
                                                            } else {
                                                                onResult(
                                                                    context.getString(
                                                                        R.string.knowledge_delete_failed_reason,
                                                                        message.take(80).ifBlank { context.getString(R.string.common_load_failed) },
                                                                    ),
                                                                )
                                                            }
                                                        }
                                                }
                                            }
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        reader = {
            detailTarget?.let { doc ->
                val indexTarget = KnowledgeIndexTarget.Document(doc.id, doc.title)
                val documentOperation = indexOperation?.takeIf { (it.target as? KnowledgeIndexTarget.Document)?.id == doc.id }
                val runningForDocument = when (val target = (indexOperation as? KnowledgeIndexOperation.Running)?.target) {
                    is KnowledgeIndexTarget.Document -> target.id == doc.id
                    is KnowledgeIndexTarget.Library -> target.id == doc.kbId
                    KnowledgeIndexTarget.AllLibraries -> true
                    KnowledgeIndexTarget.KeywordRepair, null -> false
                }
                val bulkFailure = (indexOperation as? KnowledgeIndexOperation.Completed)
                    ?.report?.failures?.any { it.documentId == doc.id } == true
                val entrySearchQuery = if (doc.id == initialDocumentId) initialSearchQuery else detailSearchQuery
                var openingOriginal by remember(doc.id, doc.filePath) { mutableStateOf(false) }
                var originalError by remember(doc.id, doc.filePath) { mutableStateOf<Int?>(null) }
                val citationTarget = initialCitation?.takeIf { it.docId == doc.id }
                var citationResolved by remember(doc.id, doc.updatedAt, doc.contentHash, citationTarget, initialStudyTopicId) {
                    mutableStateOf(citationTarget == null)
                }
                val citedPassage by produceState<io.zer0.muse.knowledge.integration.EvidenceSourceResolution?>(
                    null,
                    initialCitation,
                    doc.id,
                    doc.contentHash,
                    doc.updatedAt,
                    initialStudyTopicId,
                ) {
                    value = null
                    val citation = citationTarget ?: return@produceState
                    value = resultOf {
                        if (initialStudyTopicId == null) {
                            ragService.resolveCitationSource(citation)
                        } else {
                            val source = StudyTopicStore(database).resolveCitation(initialStudyTopicId, citation)
                            EvidenceSourceResolver.resolve(
                                doc.id, doc.title, citation.revisionId, citation.locator, citation.snippet,
                                docExists = true, revisionExists = source != null, hasRevisionInfo = true,
                                sourceText = source?.excerpt, documentAvailable = source != null,
                            )
                        }
                    }.onError { _, error ->
                        Logger.w("KnowledgeScreen", "Could not verify citation in reader", error)
                        MuseToast.show(context.getString(R.string.common_load_failed))
                    }.getOrNull()
                    citationResolved = true
                }
                val passageKey = initialSearchPassageKey.takeIf { doc.id == initialDocumentId }
                var searchResolved by remember(doc.id, doc.updatedAt, doc.contentHash, entrySearchQuery, passageKey) {
                    mutableStateOf(entrySearchQuery.isNullOrBlank())
                }
                val entrySearchPassage = key(doc.id, doc.updatedAt, doc.contentHash, entrySearchQuery, passageKey) {
                    produceState<KnowledgeSearchPassage?>(null) {
                        if (entrySearchQuery.isNullOrBlank()) return@produceState
                        value = resultOf {
                            val passages = dao.observeSearchMatches(entrySearchQuery, documentId = doc.id)
                                .first().singleOrNull()?.passages.orEmpty()
                            if (passageKey == null) passages.firstOrNull() else passages.singleOrNull { it.jumpKey == passageKey }
                        }.onError { _, error ->
                            Logger.w("KnowledgeScreen", "Could not resolve the matching passage", error)
                        }.getOrNull()
                        searchResolved = true
                    }.value
                }
                val selectedSearchPassage = selectedSearchHit
                    ?.takeIf { it.match.docId == doc.id && it.updatedAt == doc.updatedAt && it.match.snippet.isNotBlank() }
                    ?.let { KnowledgeSearchPassage(it.match.snippet, locator = null) }
                val documentStateKey = "${doc.id}:${doc.contentHash}"
                readerScroll.SaveableStateProvider(documentStateKey) {
                    KnowledgeDocumentReader(
                        doc = doc,
                        dao = dao,
                        entryResolved = citationResolved && searchResolved,
                        citedPassage = citedPassage?.takeIf { citationResolved && citationTarget != null && it.docId == doc.id },
                        searchPassage = entrySearchPassage ?: selectedSearchPassage.takeIf { passageKey == null },
                        entrySearchQuery = entrySearchQuery.takeIf { passageKey == null || entrySearchPassage != null },
                        isExcerptSourceCurrent = { detailDocumentId == doc.id && detailTarget == doc },
                        onReplaceSource = { replaceDocumentSource(doc) },
                        sharedCover = selectedCover?.takeIf { it.first == doc.id }?.second,
                        onBack = closeReader,
                        onReindex = { if (!reindexing) startReindex(indexTarget) },
                        onIndexInfo = if (documentOperation != null || runningForDocument || bulkFailure) {
                            { reindexDialogVisible = true }
                        } else {
                            null
                        },
                        indexingDocument = runningForDocument,
                        failedIndexAttempt = documentOperation is KnowledgeIndexOperation.Failed || bulkFailure,
                        indexBusy = reindexing,
                        onOpenCoverManager = onOpenCoverManager?.let { open -> { open(KnowledgeCoverTarget(doc)) } },
                        onGenerateCover = { coverConfirmation = doc },
                        generatingCover = generatingCoverId == doc.id,
                        canGenerateCover = generatingCoverId == null,
                        onCancelCover = { coverJob?.cancel() },
                        onRemoveCover = {
                            val target = KnowledgeCoverTarget(doc)
                            scope.launch {
                                coverFeedback = null
                                when (val result = resultOf { metadataEditor.applyCover(target, null) }) {
                                    is io.zer0.common.Result.Success -> {
                                        val error = result.data.errorMessage()
                                        if (error == null) {
                                            MuseToast.show(context.getString(R.string.knowledge_cover_removed))
                                        } else {
                                            coverFeedback = doc.id to error
                                        }
                                    }
                                    is io.zer0.common.Result.Error -> {
                                        Logger.w("KnowledgeCover", "Could not remove a document cover", result.throwable)
                                        coverFeedback = doc.id to R.string.common_save_failed
                                    }
                                }
                            }
                        },
                        coverMessage = coverFeedback?.takeIf { it.first == doc.id }?.second,
                        // F-32: 重命名 / 编辑正文入口
                        onRename = { renameTarget = doc },
                        onEditContent = { editContentTarget = doc },
                        openingOriginal = openingOriginal,
                        originalError = originalError,
                        onOpenOriginal = if (doc.originalFileUri(context) != null) {
                            {
                                if (!openingOriginal) {
                                    openingOriginal = true
                                    originalError = null
                                    val generation = ProcessWriteGate.generation
                                    scope.launch {
                                        try {
                                            val result = openKnowledgeOriginal(context, doc, isCurrent = {
                                                detailDocumentId == doc.id && detailTarget?.filePath == doc.filePath &&
                                                    generation == ProcessWriteGate.generation && !ProcessWriteGate.restoring
                                            })
                                            originalError = when (result) {
                                                OriginalFileResult.Opened, OriginalFileResult.Dismissed -> null
                                                OriginalFileResult.Unavailable -> R.string.knowledge_reindex_source_missing
                                                OriginalFileResult.NoViewer -> R.string.knowledge_original_no_viewer
                                            }
                                        } finally {
                                            openingOriginal = false
                                        }
                                    }
                                }
                            }
                        } else {
                            null
                        },
                        onMoveToFolder = { moveFolderTarget = doc },
                    )
                }
            }
        },
    )

    coverConfirmation?.let { doc ->
        MuseDialog(
            title = stringResource(R.string.cover_generate),
            content = { Text(stringResource(R.string.knowledge_cover_generate_confirmation)) },
            confirmText = stringResource(R.string.cover_generate),
            onConfirm = {
                coverConfirmation = null
                generateCoverFor(doc)
            },
            onDismissRequest = { coverConfirmation = null },
        )
    }

    moveFolderTarget?.let { doc ->
        var destination by remember(doc.id) { mutableStateOf(KnowledgeFolderBrowser.folderPath(doc)) }
        var moveInProgress by remember(doc.id) { mutableStateOf(false) }
        var moveError by remember(doc.id) { mutableStateOf<Int?>(null) }
        val generation = remember(doc.id) { ProcessWriteGate.generation }
        val targetPath = KnowledgeFolderBrowser.normalize(destination)
        MuseDialog(
            onDismissRequest = { if (!moveInProgress) moveFolderTarget = null },
            title = stringResource(R.string.knowledge_move_folder_title),
            content = {
                Column(verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap)) {
                    SettingField(
                        label = stringResource(R.string.knowledge_move_to_folder),
                        value = destination,
                        enabled = !moveInProgress,
                        onValueChange = {
                            destination = it
                            moveError = null
                        },
                    )
                    Text(
                        text = stringResource(R.string.knowledge_move_folder_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    moveError?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmText = stringResource(
                if (moveInProgress) R.string.knowledge_move_saving else R.string.common_save,
            ),
            confirmEnabled = !moveInProgress && targetPath != KnowledgeFolderBrowser.folderPath(doc),
            onConfirm = {
                if (!moveInProgress) {
                    moveInProgress = true
                    moveError = null
                    scope.launch {
                        try {
                            resultOf { metadataEditor.move(doc, targetPath, generation) }.onSuccess { outcome ->
                                if (outcome == Outcome.SAVED) {
                                    browsingKbId = doc.kbId
                                    currentFolderPath = targetPath
                                    searchQuery = ""
                                    searching = false
                                    detailDocumentId = null
                                    moveFolderTarget = null
                                    MuseToast.show(context.getString(R.string.knowledge_move_success))
                                } else {
                                    moveError = outcome.errorMessage()
                                }
                            }.onError { _, error ->
                                Logger.w("KnowledgeScreen", "Could not move knowledge document", error)
                                moveError = R.string.common_save_failed
                            }
                        } finally {
                            moveInProgress = false
                        }
                    }
                }
            },
            dismissText = if (moveInProgress) null else stringResource(R.string.common_cancel),
            onDismiss = { if (!moveInProgress) moveFolderTarget = null },
        )
    }

    // F-32: 重命名对话框(保存到文档 title)
    renameTarget?.let { doc ->
        var newTitle by remember(doc.id) { mutableStateOf(doc.title.trim()) }
        var saving by remember(doc.id) { mutableStateOf(false) }
        var renameError by remember(doc.id) { mutableStateOf<Int?>(null) }
        val generation = remember(doc.id) { ProcessWriteGate.generation }
        val trimmedTitle = newTitle.trim()
        MuseDialog(
            onDismissRequest = { if (!saving) renameTarget = null },
            title = stringResource(R.string.knowledge_rename_doc),
            content = {
                Column(verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap)) {
                    SettingField(
                        label = stringResource(R.string.knowledge_rename_new_title),
                        value = newTitle,
                        enabled = !saving,
                        onValueChange = {
                            newTitle = it
                            renameError = null
                        },
                    )
                    renameError?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmText = stringResource(if (saving) R.string.knowledge_document_saving else R.string.common_save),
            confirmEnabled = !saving && trimmedTitle.isNotBlank() && trimmedTitle != doc.title,
            onConfirm = {
                if (!saving) {
                    saving = true
                    renameError = null
                    scope.launch {
                        try {
                            resultOf { metadataEditor.rename(doc, trimmedTitle, generation) }.onSuccess { outcome ->
                                if (outcome == Outcome.SAVED) {
                                    ragService.invalidateTitlesCache()
                                    renameTarget = null
                                    MuseToast.show(context.getString(R.string.knowledge_renamed, trimmedTitle))
                                } else {
                                    renameError = outcome.errorMessage()
                                }
                            }.onError { _, error ->
                                Logger.w("KnowledgeScreen", "Could not rename knowledge document", error)
                                renameError = R.string.common_save_failed
                            }
                        } finally {
                            saving = false
                        }
                    }
                }
            },
            dismissText = if (saving) null else stringResource(R.string.common_cancel),
            onDismiss = { if (!saving) renameTarget = null },
        )
    }

    editContentTarget?.let { doc ->
        var draft by remember(doc.id) { mutableStateOf(doc.content) }
        var saving by remember(doc.id) { mutableStateOf(false) }
        var saveError by remember(doc.id) { mutableStateOf<Int?>(null) }
        val generation = remember(doc.id) { ProcessWriteGate.generation }
        val draftTooLong = draft.length > MAX_CONTENT_LENGTH
        MuseDialog(
            onDismissRequest = { if (!saving) editContentTarget = null },
            title = stringResource(R.string.knowledge_edit_content),
            content = {
                Column(verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap)) {
                    BasicTextField(
                        value = draft,
                        onValueChange = {
                            draft = it
                            saveError = null
                        },
                        enabled = !saving,
                        cursorBrush = androidx.compose.ui.graphics.SolidColor(MaterialTheme.colorScheme.primary),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = MuseDialogSizes.contentMaxHeight / 4, max = MuseDialogSizes.contentMaxHeight / 2)
                            .background(MaterialTheme.colorScheme.surfaceVariant, MuseShapes.small)
                            .padding(MusePaddings.cardInner),
                        textStyle = MaterialTheme.typography.bodySmall.copy(color = MaterialTheme.colorScheme.onSurface),
                    )
                    if (draftTooLong) {
                        Text(
                            stringResource(R.string.knowledge_edit_limit, MAX_CONTENT_LENGTH),
                            color = MaterialTheme.colorScheme.error,
                        )
                    } else {
                        saveError?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
                    }
                }
            },
            confirmText = stringResource(if (saving) R.string.knowledge_document_saving else R.string.knowledge_edit_save_reindex),
            confirmEnabled = !saving && draft.isNotBlank() && draft != doc.content && !draftTooLong,
            onConfirm = {
                if (!saving) {
                    saving = true
                    saveError = null
                    val content = draft
                    scope.launch {
                        try {
                            val config = settings.getRagConfig()
                            ragService.saveDocumentBody(doc, content, config, generation)
                            editContentTarget = null
                            scope.launch { settings.saveLastEmbeddingModelKey(io.zer0.muse.rag.RagConfig.embeddingModelKey(config)) }
                            MuseToast.show(context.getString(R.string.knowledge_content_edited))
                        } catch (error: kotlinx.coroutines.CancellationException) {
                            throw error
                        } catch (error: Exception) {
                            Logger.w("KnowledgeScreen", "Could not save knowledge document body", error)
                            saveError = when (error) {
                                is KnowledgeDocumentChanged -> R.string.knowledge_document_changed
                                is KnowledgeRestoreInProgress -> R.string.knowledge_document_restore_busy
                                else -> R.string.knowledge_edit_index_failed
                            }
                        } finally {
                            saving = false
                        }
                    }
                }
            },
            dismissText = if (saving) null else stringResource(R.string.common_cancel),
            onDismiss = { if (!saving) editContentTarget = null },
        )
    }

    if (showImportTasks) {
        Ui106LibraryImportHistory(
            tasks, enqueueFailures, imports, scope,
            libraryNames = scopeChoices.mapValues { it.value.name },
            availableDocuments = docs.orEmpty().map { it.id }.toSet(),
            onOpenDocument = { id ->
                docs?.firstOrNull { it.id == id && it.kbId in scopeChoices }?.let {
                    showImportTasks = false
                    statusDocumentId = it.id
                }
            },
            onReplaceSource = { id ->
                val target = docs?.firstOrNull { it.id == id && it.kbId in scopeChoices }
                if (target == null) {
                    MuseToast.show(context.getString(R.string.knowledge_document_unavailable))
                } else {
                    showImportTasks = false
                    replaceDocumentSource(target)
                }
            },
            onChooseAgain = { id, folder ->
                showImportTasks = false
                launchImportPicker(id, folder)
            },
        ) { showImportTasks = false }
    }

    if (showLibraryStatus) {
        LibraryStatusDialog(
            documents = docs.orEmpty().filter { it.kbId in scopeChoices },
            libraries = scopeChoices,
            counts = libraryStatus,
            onOpenDocument = {
                showLibraryStatus = false
                statusDocumentId = it.id
            },
            onOpenImports = {
                showLibraryStatus = false
                showImportTasks = true
            },
            onDismiss = { showLibraryStatus = false },
        )
    }
    statusDocumentId?.let { id ->
        val document = (docs?.firstOrNull { it.id == id } ?: detailTarget?.takeIf { it.id == id })
            ?.takeIf { it.kbId in scopeChoices }
        LibraryDocumentStatusDialog(
            document = document,
            indexBusy = reindexing,
            onOpenDocument = {
                statusDocumentId = null
                openDocument(it, null)
            },
            onAsk = {
                statusDocumentId = null
                askTarget = LibraryAskTarget(it.kbId, it.title, documentId = it.id)
            },
            onReindex = {
                statusDocumentId = null
                startReindex(KnowledgeIndexTarget.Document(it.id, it.title))
            },
            onReplace = {
                statusDocumentId = null
                replaceDocumentSource(it)
            },
            onDismiss = { statusDocumentId = null },
        )
    }
    bindingLibraryId?.let { id ->
        scopeChoices[id]?.let { library ->
            LibraryAssistantAccessDialog(library, onDismiss = { bindingLibraryId = null })
        }
    }
    askTarget?.let { target ->
        LibraryAskDialog(
            target,
            onOpenSource = { source ->
                askTarget = null
                openDocument(source, null)
            },
            onDismiss = { askTarget = null },
        )
    }

    if (searching && showSearchScope) {
        val choices = buildList {
            add(Ui106LibraryOption(context.getString(R.string.ui106_library_all), searchLibraryId == null) {
                searchLibraryId = null
                searchFolderPath = null
            })
            selectedLibrary?.takeIf { currentFolderPath.isNotEmpty() }?.let { library ->
                add(
                    Ui106LibraryOption(
                        context.getString(R.string.ui106_library_scope_folder, currentFolderPath),
                        searchFolderPath == currentFolderPath && searchLibraryId == library.id,
                    ) {
                        searchLibraryId = library.id
                        searchFolderPath = currentFolderPath
                    },
                )
            }
            kbs.forEach { library ->
                add(Ui106LibraryOption(library.name, searchLibraryId == library.id && searchFolderPath == null) {
                    searchLibraryId = library.id
                    searchFolderPath = null
                })
            }
        }
        Ui106LibraryChoiceDialog(stringResource(R.string.ui106_library_scope_title), choices) { showSearchScope = false }
    }

    indexOperation?.takeIf { reindexDialogVisible }?.let { operation ->
        key(operation.target) {
            KnowledgeIndexDialog(
                operation = operation,
                onDismiss = {
                    reindexDialogVisible = false
                    if (operation is KnowledgeIndexOperation.Completed &&
                        operation.report.failures.isEmpty() && operation.report.internalFailures == 0
                    ) {
                        indexOperations.clear(operation)
                    }
                },
                onOpenDocument = if (detailDocumentId == null) {
                    { id ->
                        reindexDialogVisible = false
                        detailSearchQuery = null
                        selectedSearchHit = null
                        detailDocumentId = id
                    }
                } else {
                    null
                },
                onRetry = { startReindex(operation.target) },
            )
        }
    }

    libraryChoice?.let { choice ->
        KnowledgeLibraryChooser(
            title = stringResource(
                when (choice) {
                    KnowledgeLibraryChoice.Import -> R.string.knowledge_import_target_title
                    KnowledgeLibraryChoice.Study -> R.string.knowledge_choose_study_library
                },
            ),
            libraries = kbs,
            onSelect = { library ->
                libraryChoice = null
                when (choice) {
                    KnowledgeLibraryChoice.Import -> {
                        confirmedImportLibrary = library.id
                        importTargetFolderPath = KnowledgeFolderBrowser.importFolderPath(
                            library.id, browsingKbId, currentFolderPath, searchQuery,
                        )
                        confirmImport = true
                    }
                    KnowledgeLibraryChoice.Study -> onOpenStudyTopics?.invoke(library.id)
                }
            },
            onDismiss = {
                pendingImportUris = arrayListOf()
                libraryChoice = null
            },
        )
    }

    if (confirmImport) {
        val destination = confirmedImportLibrary?.let(scopeChoices::get)
        val archivesOnly = confirmedImportLibrary == null
        val dismiss = {
            confirmImport = false
            confirmedImportLibrary = null
            pendingImportUris = arrayListOf()
            importTargetFolderPath = ""
        }
        MuseDialog(
            title = stringResource(R.string.knowledge_import_target_title),
            onDismissRequest = dismiss,
            onDismiss = dismiss,
            confirmText = stringResource(R.string.knowledge_import),
            confirmEnabled = pendingImportUris.isNotEmpty() && !importing && (archivesOnly || destination != null),
            content = {
                Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                    Text(stringResource(R.string.ui107_library_import_count, pendingImportUris.size))
                    if (destination != null) {
                        Text(listOf(destination.name, importTargetFolderPath).filter(String::isNotBlank).joinToString(" / "))
                    }
                    if (pendingImportUris.any { isArchiveUri(context, it) }) {
                        Text(stringResource(R.string.ui107_library_archive_destination))
                    }
                    if (!archivesOnly && destination == null) Text(stringResource(R.string.ui107_library_scope_unavailable))
                    SettingsSwitchRow(
                        title = stringResource(R.string.ui107_allow_assistant_lookup),
                        subtitle = stringResource(R.string.ui107_allow_assistant_lookup_detail),
                        checked = importAssistantLookup,
                        onCheckedChange = { importAssistantLookup = it },
                    )
                }
            },
            onConfirm = {
                val selection = pendingImportUris.toList()
                val folder = importTargetFolderPath
                dismiss()
                if (ProcessWriteGate.restoring || ProcessWriteGate.generation != importSelectionGeneration) {
                    MuseToast.show(context.getString(R.string.ui107_library_scope_changed))
                } else if (archivesOnly || destination != null) {
                    startImport(selection, destination?.id.orEmpty(), folder, importAssistantLookup)
                }
            },
        )
    }

    if (showSortMenu) {
        val choices = KnowledgeSortMode.entries.map { mode ->
            Ui106LibraryOption(stringResource(mode.labelRes), mode == sortMode) { sortMode = mode }
        }
        Ui106LibraryChoiceDialog(stringResource(R.string.knowledge_sort), choices) { showSortMenu = false }
    }

    KnowledgeLibraryDialogs(
        editingKb = editingKb,
        deletingKb = deletingKb,
        reindexConfirmKb = reindexConfirmKb,
        folderRequest = folderRequest,
        reindexing = reindexing,
        database = database,
        kbDao = kbDao,
        cascade = cascade,
        appScope = appScope,
        scope = scope,
        onCloseEditor = { editingKb = null },
        onCloseDeletion = { deletingKb = null },
        onLibraryDeleted = { id ->
            if (browsingKbId == id) {
                browsingKbId = null
                currentFolderPath = ""
            }
        },
        onCloseReindex = { reindexConfirmKb = null },
        onReindex = ::startReindex,
        onCloseFolder = { folderRequest = null },
        onFolderRenamed = { libraryId, oldPath, newPath ->
            if (browsingKbId == libraryId && KnowledgeFolderBrowser.isWithin(currentFolderPath, oldPath)) {
                currentFolderPath = newPath + currentFolderPath.removePrefix(oldPath)
            }
        },
    )
}

private sealed interface Ui106LibrarySearchResult {
    data object Loading : Ui106LibrarySearchResult
    data object Failed : Ui106LibrarySearchResult
    data class Found(val hits: Map<String, KeywordFallbackResult>) : Ui106LibrarySearchResult
}

private fun ui106ChildFolders(
    libraryDocuments: List<KnowledgeDocEntity>,
    explicitFolders: List<KnowledgeFolderEntity>,
    parent: String,
): List<KnowledgeFolderBrowser.Folder> {
    val inferred = KnowledgeFolderBrowser.childFolders(libraryDocuments, parent)
    val prefix = if (parent.isEmpty()) "" else "$parent/"
    val explicit = explicitFolders.mapNotNull { folder ->
        val path = KnowledgeFolderBrowser.normalize(folder.path)
        if (path == parent || !path.startsWith(prefix)) return@mapNotNull null
        val name = path.removePrefix(prefix).substringBefore('/').takeIf(String::isNotBlank) ?: return@mapNotNull null
        KnowledgeFolderBrowser.Folder(name = name, path = prefix + name, documentCount = 0)
    }
    return (inferred + explicit).distinctBy { it.path }.sortedBy { it.name.lowercase() }
}
