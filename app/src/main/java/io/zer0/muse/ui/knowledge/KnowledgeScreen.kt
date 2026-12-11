@file:Suppress("FunctionNaming", "LongParameterList", "LongMethod", "CyclomaticComplexMethod", "TooManyFunctions", "ThrowsCount")

package io.zer0.muse.ui.knowledge

import io.zer0.muse.knowledge.domain.KnowledgeJobState
import io.zer0.muse.knowledge.ingest.KnowledgeImportResult
import io.zer0.muse.knowledge.ingest.KnowledgeImportService
import io.zer0.muse.tools.CoverImageProviderUnavailableException
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.room.withTransaction
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.knowledge.KnowledgeDocDao
import io.zer0.muse.data.knowledge.KnowledgeDocEntity
import io.zer0.muse.data.knowledge.KnowledgeFolderEntity
import io.zer0.muse.knowledge.storage.KnowledgeDocumentMetadataEditor
import io.zer0.muse.knowledge.storage.KnowledgeDocumentMetadataEditor.Outcome
import io.zer0.muse.knowledge.storage.KnowledgeCoverTarget
import io.zer0.muse.knowledge.storage.KnowledgeLibraryEdit
import io.zer0.muse.rag.KNOWLEDGE_DOCUMENT_PREVIEW_CHARS
import io.zer0.muse.rag.KnowledgeDocumentChanged
import io.zer0.muse.rag.KnowledgeFolderBrowser
import io.zer0.muse.rag.KnowledgeIndexOperation
import io.zer0.muse.rag.KnowledgeIndexOperations
import io.zer0.muse.rag.KnowledgeIndexTarget
import io.zer0.muse.rag.KnowledgeRestoreInProgress
import io.zer0.muse.rag.RagService
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseFloatingButton
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.museAnimateItem
import io.zer0.muse.ui.common.navigation.MuseTopBar
import io.zer0.muse.ui.common.state.MuseEmptyState
import io.zer0.muse.ui.common.state.MuseErrorStateBox
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.settings.SettingField
import io.zer0.muse.ui.theme.MuseAnimation
import io.zer0.muse.ui.theme.MuseDialogSizes
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.semiLarge
import io.zer0.muse.util.launchSafely
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.koin.compose.koinInject
import java.io.File

// L-KUI1: 内容截断上限,防止超大文档导致 OOM
private const val MAX_CONTENT_LENGTH = KNOWLEDGE_DOCUMENT_PREVIEW_CHARS

private enum class KnowledgeLibraryChoice { Import, Study }

private data class KnowledgeFolderListing(val kbId: String, val folders: List<KnowledgeFolderEntity>, val paths: List<String>)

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
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val metadataEditor = remember(database, dao) { KnowledgeDocumentMetadataEditor(database, dao) }
    val imports = koinInject<KnowledgeImportService>()
    val tasks by remember(imports) { imports.observeTasks() }.collectAsStateWithLifecycle(initialValue = emptyList())
    var showImportTasks by rememberSaveable { mutableStateOf(false) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    // v1.0.74 fix (前端审计 6.5): 搜索 300ms 防抖 — 原 remember(searchQuery) 每敲一个字符
    // 都重启 Room Flow 查询,输入卡顿。用 snapshotFlow+debounce 驱动实际查询词。
    var debouncedQuery by remember { mutableStateOf("") }
    LaunchedEffect(searchQuery) {
        snapshotFlow { searchQuery }
            .debounce(300)
            .collect { debouncedQuery = it }
    }
    // v1.66: 知识库排序切换(原仅按 updated_at DESC,现支持 4 种排序)
    var sortMode by remember { mutableStateOf(KnowledgeSortMode.UPDATED) }
    // v1.0.62: 下拉刷新键,自增会重建 DAO flow 触发重新查询
    var refreshKey by remember { mutableStateOf(0) }
    var isRefreshing by remember { mutableStateOf(false) }
    var showSortMenu by remember { mutableStateOf(false) }
    // v1.48: h13 首次加载用 null 显示加载态;搜索场景保留 emptyList,避免每次输入闪加载态
    // M-KB1: 搜索时转义 LIKE 通配符(% _ \),配合 DAO 的 ESCAPE '\' 子句
    // 浏览和搜索共用资料库查询，避免把会话附件当成可管理的资料。
    // v1.0.74 fix (前端审计 6.5): 用防抖后的 debouncedQuery 驱动查询
    // ST-01: DAO Flow 加错误捕获 + 重试。loadError 独立于 produceState,
    // producer 仅在 retryKey 变化时重启,避免在 producer 内写 loadError 触发重组死循环。
    var docsRetryKey by remember { mutableStateOf(0) }
    var docsLoadError by remember { mutableStateOf<String?>(null) }
    val docs by produceState<List<KnowledgeDocEntity>?>(
        if (debouncedQuery.isBlank()) null else emptyList(),
        debouncedQuery,
        refreshKey,
        docsRetryKey,
    ) {
        value = if (debouncedQuery.isBlank()) null else emptyList()
        try {
            dao.observeLibraryDocuments().collect {
                docsLoadError = null
                value = it
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            docsLoadError = e.message ?: context.getString(R.string.common_load_failed)
        }
    }
    // v1.0.62: 下拉刷新时短暂显示指示器,让重新查询有可感知反馈
    LaunchedEffect(refreshKey) {
        if (refreshKey > 0) {
            isRefreshing = true
            delay(500)
            isRefreshing = false
        }
    }
    var detailTarget by remember { mutableStateOf<KnowledgeDocEntity?>(null) }
    var selectedCover by remember { mutableStateOf<Pair<String, File>?>(null) }
    val documentListState = rememberLazyListState()
    var selectedSearchHit by remember { mutableStateOf<io.zer0.muse.rag.KeywordFallbackResult?>(null) }
    var detailDocumentId by rememberSaveable(initialDocumentId) { mutableStateOf(initialDocumentId) }
    LaunchedEffect(dao, detailDocumentId) {
        val documentId = detailDocumentId ?: return@LaunchedEffect
        try {
            dao.observeLibraryDocument(documentId).collect { document ->
                detailTarget = document
                if (document == null) {
                    detailDocumentId = null
                    MuseToast.show(context.getString(R.string.knowledge_document_unavailable))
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
    var browsingKbId by rememberSaveable { mutableStateOf<String?>(null) }
    var currentFolderPath by rememberSaveable { mutableStateOf("") }
    var moveFolderTarget by remember { mutableStateOf<KnowledgeDocEntity?>(null) }
    var libraryChoice by rememberSaveable { mutableStateOf<KnowledgeLibraryChoice?>(null) }
    // 选完文件、还没决定导入到哪个库的那一批（普通文件才需要走这一步；压缩包直接开始）
    var pendingImportUris by rememberSaveable { mutableStateOf(arrayListOf<Uri>()) }
    val observedLibraries by kbDao.observeAll().collectAsStateWithLifecycle(initialValue = null)
    val kbs = observedLibraries.orEmpty()
    val searchHits by produceState<List<io.zer0.muse.rag.KeywordFallbackResult>>(
        emptyList(), debouncedQuery, browsingKbId, currentFolderPath, docs, refreshKey,
    ) {
        value = emptyList()
        if (debouncedQuery.isBlank()) return@produceState
        val libraryId = browsingKbId
        val permitted = libraryId?.let { id ->
            docs.orEmpty().filter { doc ->
                doc.kbId == id && KnowledgeFolderBrowser.isWithin(KnowledgeFolderBrowser.folderPath(doc), currentFolderPath)
            }.map { it.id }
        }
        value = resultOf { ragService.searchIndexedKnowledge(debouncedQuery, 50, permitted) }
            .onError { _, error -> Logger.w("KnowledgeScreen", "Could not search indexed passages", error) }
            .getOrNull().orEmpty()
    }
    val searchHitByDocument = remember(searchHits) {
        searchHits.distinctBy { it.docId }.associateBy { it.docId }
    }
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

    fun startImport(uris: List<Uri>, targetKbId: String, targetFolderPath: String?) {
        if (importing || uris.isEmpty()) return
        importing = true
        scope.launch {
            try {
                uris.forEach { uri ->
                    persistKnowledgeUriReadPermission(context, uri)
                    resultOf { imports.enqueue(uri, targetKbId, targetFolderPath.orEmpty()) }
                        .onError { _, error ->
                            Logger.w("KnowledgeScreen", "Could not queue document import", error)
                            MuseToast.show(context.getString(R.string.knowledge_import_status_failed))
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
        importTargetFolderPath = ""
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        when {
            uris.all { uri -> isArchiveUri(context, uri) } -> startImport(uris, targetKbId = "", targetFolderPath = null)
            target != null -> startImport(uris, target, folder)
            else -> {
                uris.forEach { persistKnowledgeUriReadPermission(context, it) }
                pendingImportUris = ArrayList(uris)
                libraryChoice = KnowledgeLibraryChoice.Import
            }
        }
    }

    var replacementTarget by remember { mutableStateOf<KnowledgeDocEntity?>(null) }
    val replaceSource = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val target = replacementTarget
        replacementTarget = null
        if (target != null && uri != null) {
            persistKnowledgeUriReadPermission(context, uri)
            scope.launch {
                resultOf { imports.enqueue(uri, target.kbId, KnowledgeFolderBrowser.folderPath(target), target) }
                    .onSuccess { showImportTasks = true }
                    .onError { _, error ->
                        Logger.w("KnowledgeScreen", "Could not queue a replacement file", error)
                        MuseToast.show(context.getString(R.string.knowledge_import_status_failed))
                    }
            }
        }
    }

    fun launchImportPicker(targetKb: String? = null, targetFolder: String = "") {
        if (importing) return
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

    // v2.5.0 fix: 系统返回手势与顶栏返回键同层退出 —— 搜索 > 文件夹上一级 > KB 列表 > 退出知识库。
    // 此前文件夹/KB 视图内没有接 BackHandler，系统手势直接退出整个知识库页面。
    val closeReader: () -> Unit = {
        if (initialDocumentId != null) onBack() else detailDocumentId = null
    }
    BackHandler {
        when {
            detailDocumentId != null -> closeReader()
            searchQuery.isNotBlank() -> searchQuery = ""
            currentFolderPath.isNotBlank() -> currentFolderPath = KnowledgeFolderBrowser.parent(currentFolderPath)
            browsingKbId != null -> browsingKbId = null
            else -> onBack()
        }
    }

    KnowledgeReaderTransition(
        showingReader = detailDocumentId != null && detailTarget?.id == detailDocumentId,
        list = {
            io.zer0.muse.ui.common.surface.MusePageScaffold(
                topBar = {
                    MuseTopBar(
                        title = stringResource(R.string.knowledge_title),
                        onBack = {
                            when {
                                searchQuery.isNotBlank() -> searchQuery = ""
                                currentFolderPath.isNotBlank() -> currentFolderPath = KnowledgeFolderBrowser.parent(currentFolderPath)
                                browsingKbId != null -> browsingKbId = null
                                else -> onBack()
                            }
                        },
                        largeTitle = false,
                        actions = {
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
                            // v2.4.6: 新建知识库(顶层视图时可用)
                            if (browsingKbId == null) {
                                MuseTactileButton(
                                    icon = MuseIcons.plus,
                                    onClick = { editingKb = KnowledgeLibraryEdit() },
                                    contentDescription = stringResource(R.string.kb_manage_create),
                                )
                            }
                            // v1.66: 排序切换入口(动作弹窗)
                            MuseTactileButton(
                                icon = MuseIcons.sort,
                                onClick = { showSortMenu = true },
                                contentDescription = stringResource(R.string.knowledge_sort),
                            )
                            MuseTactileButton(
                                icon = MuseIcons.refresh,
                                onClick = {
                                    if (reindexing) reindexDialogVisible = true else startReindex(KnowledgeIndexTarget.KeywordRepair)
                                },
                                contentDescription = stringResource(
                                    if (reindexing) R.string.knowledge_index_progress else R.string.knowledge_keyword_repair,
                                ),
                            )
                        },
                    )
                },
                floatingActionButton = {
                    MuseFloatingButton(
                        icon = MuseIcons.plus,
                        // 先选文件，选完再看类型：
                        //  - 压缩包自带一个完整资料集 → 直接解压成它自己的新库，不问你放哪；
                        //  - 单个/多个普通文件 → 才需要问一句要进哪个库。
                        // 原来反着来（先问库再选文件），导入压缩包时那个问题纯属多余。
                        onClick = {
                            val library = selectedLibrary?.takeIf { searchQuery.isBlank() }
                            launchImportPicker(library?.id, if (library != null) currentFolderPath else "")
                        },
                        contentDescription = stringResource(R.string.knowledge_import),
                    )
                },
                containerColor = MaterialTheme.colorScheme.background,
            ) { innerPadding ->
                Column(
                    Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                        .padding(horizontal = MusePaddings.screen),
                ) {
                    // 凹槽式搜索栏(surfaceVariant 背景 + 无框输入 + 圆角 + 搜索/清空图标)
                    Surface(
                        shape = MuseShapes.semiLarge,
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                imageVector = MuseIcons.search,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp),
                            )
                            Box(
                                modifier = Modifier.weight(1f),
                                contentAlignment = Alignment.CenterStart,
                            ) {
                                if (searchQuery.isEmpty()) {
                                    Text(
                                        text = stringResource(R.string.knowledge_search_placeholder),
                                        style = MaterialTheme.typography.bodyLarge,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                BasicTextField(
                                    value = searchQuery,
                                    onValueChange = { searchQuery = it },
                                    singleLine = true,
                                    cursorBrush = androidx.compose.ui.graphics.SolidColor(MaterialTheme.colorScheme.primary),
                                    textStyle = MaterialTheme.typography.bodyLarge.copy(
                                        color = MaterialTheme.colorScheme.onSurface,
                                    ),
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                            if (searchQuery.isNotEmpty()) {
                                MuseTactileButton(
                                    icon = MuseIcons.x,
                                    onClick = { searchQuery = "" },
                                    contentDescription = stringResource(R.string.common_clear),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    size = 48.dp,
                                    iconSize = 18.dp,
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(MusePaddings.itemGap))

                    if (tasks.isNotEmpty()) {
                        MuseCapsuleButton(
                            text = stringResource(R.string.knowledge_import_tasks),
                            onClick = { showImportTasks = true },
                            fillWidth = false,
                        )
                    }

                    indexOperation?.let { operation ->
                        KnowledgeIndexNotice(operation, onOpen = { reindexDialogVisible = true })
                        Spacer(Modifier.height(MusePaddings.itemGap))
                    }

                    if (embeddingMigrated && !reindexing) {
                        androidx.compose.material3.Surface(
                            shape = MuseShapes.semiLarge,
                            color = MaterialTheme.colorScheme.errorContainer,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Icon(
                                    MuseIcons.info,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onErrorContainer,
                                    modifier = Modifier.size(18.dp),
                                )
                                Text(
                                    text = stringResource(R.string.knowledge_embedding_migrated),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                    modifier = Modifier.weight(1f),
                                )
                                MuseCapsuleButton(
                                    text = stringResource(R.string.knowledge_reindex),
                                    onClick = { startReindex(KnowledgeIndexTarget.AllLibraries) },
                                    enabled = !reindexing,
                                    fillWidth = false,
                                )
                            }
                        }
                        Spacer(Modifier.height(MusePaddings.itemGap))
                    }

                    PullToRefreshBox(
                        isRefreshing = isRefreshing,
                        onRefresh = { refreshKey++ },
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                    ) {
                        val docsList = docs
                        // v2.x: 动效补齐 — 加载/错误/空/列表四态切换走令牌淡入淡出
                        val knowledgeContentState = when {
                            docsLoadError != null && docsList.isNullOrEmpty() -> 0
                            docsList == null -> 1
                            else -> 2
                        }
                        Crossfade(
                            targetState = knowledgeContentState,
                            animationSpec = MuseMotion.tween(MuseAnimation.NORMAL_MS),
                            label = "knowledgeContent",
                            modifier = Modifier.fillMaxSize(),
                        ) { kind ->
                            when (kind) {
                                0 -> {
                                    Box(
                                        modifier = Modifier.fillMaxSize(),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        MuseErrorStateBox(
                                            message = docsLoadError.orEmpty(),
                                            onRetry = {
                                                docsLoadError = null
                                                docsRetryKey++
                                            },
                                        )
                                    }
                                }
                                1 -> {
                                    // v1.0.62: 首次加载中显示转圈指示器
                                    Column(
                                        modifier = Modifier.fillMaxSize(),
                                        verticalArrangement = Arrangement.Center,
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                    ) {
                                        MuseSpinner()
                                    }
                                }
                                else -> {
                                    // v0.43: 隐藏开发文档(isInternal=true 的内部文档只供 LLM 通过 knowledge_search 查询,不向用户展示)
                                    // v1.133: 改用 isInternal 字段判断(替代原 fileType="devdoc" 硬编码,与 MIGRATION_38_39 标记一致)
                                    // v1.66: 按 sortMode 排序(DAO 仅 updated_at DESC,其余维度在 UI 排序)
                                    // M-Kn1: 用 remember 缓存 filter+sort 结果,避免每次重组都重算
                                    val searching = searchQuery.isNotBlank()
                                    val visibleDocs = remember(docsList, sortMode, searching, searchHitByDocument) {
                                        val visible = docsList.orEmpty().filterNot { it.isInternal }
                                        if (searching) {
                                            val byId = visible.associateBy { it.id }
                                            searchHitByDocument.keys.mapNotNull(byId::get)
                                        } else visible.sortedWith(sortMode.comparator)
                                    }
                                    val selectedKb = browsingKbId
                                    val kbDocs = remember(visibleDocs, selectedKb) {
                                        if (selectedKb == null) emptyList() else visibleDocs.filter { it.kbId == selectedKb }
                                    }
                                    val childFolders = remember(kbDocs, currentFolderPath, searching, explicitFolders) {
                                        if (selectedKb == null || searching) {
                                            emptyList()
                                        } else {
                                            // v2.4.6: 合并"从文档推导的子文件夹"与"显式文件夹表里的空文件夹",
                                            // 使没有文档的文件夹也能显示。
                                            val fromDocs = KnowledgeFolderBrowser.childFolders(kbDocs, currentFolderPath)
                                            val parentPrefix =
                                                if (currentFolderPath.isEmpty()) "" else "$currentFolderPath/"
                                            val explicitChildren = explicitFolders.mapNotNull { f ->
                                                val p = KnowledgeFolderBrowser.normalize(f.path)
                                                if (p.isEmpty() || p == currentFolderPath) return@mapNotNull null
                                                if (!p.startsWith(parentPrefix)) return@mapNotNull null
                                                val childName = p.removePrefix(parentPrefix).substringBefore('/')
                                                if (childName.isBlank()) return@mapNotNull null
                                                val childPath =
                                                    if (currentFolderPath.isEmpty()) childName else "$currentFolderPath/$childName"
                                                KnowledgeFolderBrowser.Folder(name = childName, path = childPath, documentCount = 0)
                                            }
                                            (fromDocs + explicitChildren)
                                                .distinctBy { it.path }
                                                .sortedBy { it.name.lowercase() }
                                        }
                                    }
                                    val folderFiles = remember(kbDocs, currentFolderPath, visibleDocs, searching) {
                                        if (searching) {
                                            visibleDocs
                                        } else {
                                            KnowledgeFolderBrowser.documentsInFolder(kbDocs, currentFolderPath)
                                                .sortedWith(sortMode.comparator)
                                        }
                                    }
                                    when {
                                        searching && visibleDocs.isEmpty() -> MuseEmptyState(
                                            icon = MuseIcons.fileText,
                                            title = stringResource(R.string.knowledge_no_match_title),
                                        )
                                        !searching && selectedKb == null -> {
                                            if (kbs.isEmpty()) {
                                                MuseEmptyState(
                                                    icon = MuseIcons.bookOpen,
                                                    title = stringResource(R.string.knowledge_empty_title),
                                                )
                                            } else {
                                                LazyColumn(
                                                    verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
                                                    contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 80.dp),
                                                ) {
                                                    // v2.4.6: 顶层 = 知识库列表(知识库即根、文件夹为子目录)
                                                    items(kbs, key = { it.id }) { kb ->
                                                        Box(museAnimateItem()) {
                                                            KbRow(
                                                                kb = kb,
                                                                indexRunning = reindexing,
                                                                actions = KbRowActions(
                                                                    onOpen = {
                                                                        browsingKbId = kb.id
                                                                        currentFolderPath = ""
                                                                    },
                                                                    onEdit = { editingKb = KnowledgeLibraryEdit(kb.id, kb.name, kb.description) },
                                                                    onDelete = { deletingKb = LibraryDeleteRequest(kb.id, kb.name) },
                                                                    onReindex = {
                                                                        if (reindexing) reindexDialogVisible = true else reindexConfirmKb = kb
                                                                    },
                                                                    onAddDocument = { launchImportPicker(kb.id) },
                                                                ),
                                                            )
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                        else -> {
                                            LazyColumn(
                                                state = documentListState,
                                                verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
                                                contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 80.dp),
                                            ) {
                                                if (!searching && selectedKb != null) {
                                                    item(key = "folder-path") {
                                                        val kbName = kbs.firstOrNull { it.id == selectedKb }?.name ?: selectedKb
                                                        val displayPath = listOf(kbName, currentFolderPath)
                                                            .filter { it.isNotBlank() }
                                                            .joinToString(" / ")
                                                        Text(
                                                            displayPath,
                                                            modifier = Modifier.padding(vertical = MusePaddings.tightGap),
                                                            style = MaterialTheme.typography.titleSmall,
                                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                        )
                                                    }
                                                    item(key = "folder-help") {
                                                        Text(
                                                            text = stringResource(R.string.knowledge_folder_browser_hint),
                                                            modifier = Modifier.padding(vertical = MusePaddings.tightGap),
                                                            style = MaterialTheme.typography.bodySmall,
                                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                        )
                                                    }
                                                    items(childFolders, key = { "folder:${it.path}" }) { folder ->
                                                        Box(museAnimateItem()) {
                                                            KnowledgeFolderCard(
                                                                title = folder.name,
                                                                detail = stringResource(R.string.knowledge_folder_item_files, folder.documentCount),
                                                                onClick = { currentFolderPath = folder.path },
                                                                // v2.4.6: 重命名 = 改路径末段;删除 = 含子路径递归删
                                                                onRename = { folderRequest = KnowledgeFolderRequest(KnowledgeFolderAction.Rename, selectedKb, folder.path) },
                                                                onDelete = { folderRequest = KnowledgeFolderRequest(KnowledgeFolderAction.Delete, selectedKb, folder.path) },
                                                            )
                                                        }
                                                    }
                                                    // v2.4.6: 新建文件夹入口(放在子文件夹之后)
                                                    item(key = "new-folder") {
                                                        NewFolderRow(onClick = {
                                                            folderRequest = KnowledgeFolderRequest(KnowledgeFolderAction.Create, selectedKb, currentFolderPath)
                                                        })
                                                    }
                                                    if (childFolders.isEmpty() && folderFiles.isEmpty()) {
                                                        item(key = "empty-folder") {
                                                            MuseEmptyState(
                                                                icon = MuseIcons.folder,
                                                                title = stringResource(R.string.knowledge_empty_title),
                                                            )
                                                        }
                                                    }
                                                }
                                                items(folderFiles, key = { it.id }) { doc ->
                                                    Box(museAnimateItem()) {
                                                        Column {
                                                            DocCard(
                                                                doc = doc,
                                                                sharedCover = selectedCover?.takeIf { it.first == doc.id }?.second,
                                                                onClick = { cover ->
                                                                    selectedSearchHit = searchHitByDocument[doc.id]
                                                                    selectedCover = cover?.let { doc.id to it }
                                                                    detailTarget = doc
                                                                    detailDocumentId = doc.id
                                                                },
                                                                onDelete = {
                                                                    // 等真删完再提示：删除失败时弹「已删除」会让用户以为清干净了,
                                                                    // 文档其实还在列表里。
                                                                    scope.launch {
                                                                        resultOf { ragService.deleteDocument(doc.id) }
                                                                            .onSuccess {
                                                                                MuseToast.show(context.getString(R.string.knowledge_deleted))
                                                                            }
                                                                            .onError { message, error ->
                                                                                Logger.w(
                                                                                    "KnowledgeScreen",
                                                                                    "删除文档失败: ${doc.id}: $message",
                                                                                    error,
                                                                                )
                                                                                MuseToast.show(
                                                                                    context.getString(
                                                                                        R.string.knowledge_delete_failed_reason,
                                                                                        message.take(80).ifBlank {
                                                                                            context.getString(R.string.common_load_failed)
                                                                                        },
                                                                                    ),
                                                                                )
                                                                            }
                                                                    }
                                                                },
                                                            )
                                                            // 部分导入必须在列表上看得见:索引存在但内容不全,
                                                            // 只靠导入时那一条 toast,过一会儿就没人记得了。
                                                            searchHitByDocument[doc.id]?.takeIf { searching }?.let { match ->
                                                                Text(
                                                                    match.snippet,
                                                                    modifier = Modifier.padding(horizontal = MuseSpacing.lg),
                                                                    style = MaterialTheme.typography.bodySmall,
                                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                                )
                                                            }
                                                            if (
                                                                parseCoverageOf(doc.metadataJson) ==
                                                                io.zer0.muse.knowledge.ingest.ParseCoverage.PARTIAL
                                                            ) {
                                                                Text(
                                                                    text = stringResource(R.string.knowledge_doc_partial_badge),
                                                                    modifier = Modifier.padding(
                                                                        start = MuseSpacing.sm,
                                                                        top = MuseSpacing.xs,
                                                                    ),
                                                                    style = MaterialTheme.typography.labelSmall,
                                                                    color = MaterialTheme.colorScheme.error,
                                                                )
                                                            }
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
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
                val hasDocumentResult = (indexOperation?.target as? KnowledgeIndexTarget.Document)?.id == doc.id
                var openingOriginal by remember(doc.id, doc.filePath) { mutableStateOf(false) }
                var originalError by remember(doc.id, doc.filePath) { mutableStateOf<Int?>(null) }
                val citedPassage by produceState<io.zer0.muse.knowledge.integration.EvidenceSourceResolution?>(
                    null, initialCitation, doc.id, doc.contentHash,
                ) {
                    value = initialCitation?.takeIf { it.docId == doc.id }?.let { citation ->
                        resultOf { ragService.resolveCitationSource(citation) }
                            .onError { _, error -> Logger.w("KnowledgeScreen", "Could not verify citation in reader", error) }
                            .getOrNull()
                    }
                }
                KnowledgeDocumentReader(
                    doc = doc,
                    citedPassage = citedPassage,
                    searchPassage = selectedSearchHit?.takeIf { it.docId == doc.id },
                    onReplaceSource = {
                        replacementTarget = doc
                        if (!replaceSource.launchSafely(arrayOf("*/*"), context)) replacementTarget = null
                    },
                    sharedCover = selectedCover?.takeIf { it.first == doc.id }?.second,
                    onBack = closeReader,
                    onReindex = {
                        if (reindexing || hasDocumentResult) reindexDialogVisible = true else startReindex(indexTarget)
                    },
                    reindexLabel = when {
                        reindexing -> R.string.knowledge_index_progress
                        hasDocumentResult -> R.string.knowledge_index_result
                        else -> R.string.knowledge_reindex
                    },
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
                                    if (error == null) MuseToast.show(context.getString(R.string.knowledge_cover_removed))
                                    else coverFeedback = doc.id to error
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

    // 取消要二次确认：导入几十上百个文件时，手指蹭到对话框外面就会把整批掐掉，
    // 而已经写进去的那些行不会回滚 —— 用户看到「取消了」，却不知道有一部分其实进去了。

    if (showImportTasks) {
        MuseDialog(
            onDismissRequest = { showImportTasks = false },
            title = stringResource(R.string.knowledge_import_tasks),
            content = {
                Column(verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap)) {
                    tasks.forEach { task ->
                        val message = when (task.result) {
                            KnowledgeImportResult.AVAILABLE -> R.string.knowledge_import_status_available
                            KnowledgeImportResult.PARTIAL -> R.string.knowledge_import_status_partial
                            KnowledgeImportResult.NEEDS_OCR -> R.string.knowledge_import_status_needs_ocr
                            KnowledgeImportResult.FAILED -> R.string.knowledge_import_status_failed
                            null -> when (task.state) {
                                KnowledgeJobState.CANCELLED -> R.string.knowledge_import_cancelled
                                KnowledgeJobState.CANCEL_REQUESTED -> R.string.knowledge_import_cancelling
                                else -> R.string.knowledge_importing
                            }
                        }
                        Text(task.title, style = MaterialTheme.typography.bodyMedium)
                        Text(stringResource(message), style = MaterialTheme.typography.bodySmall)
                        task.details?.let { details ->
                            Text(
                                stringResource(R.string.knowledge_import_archive_counts, details.available, details.partial, details.needsOcr, details.failed),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            details.problems.take(3).forEach { problem ->
                                val problemStatus = when (problem.result) {
                                    KnowledgeImportResult.NEEDS_OCR -> R.string.knowledge_import_status_needs_ocr
                                    KnowledgeImportResult.PARTIAL -> R.string.knowledge_import_status_partial
                                    KnowledgeImportResult.FAILED -> R.string.knowledge_import_status_failed
                                    KnowledgeImportResult.AVAILABLE -> R.string.knowledge_import_status_available
                                }
                                Text(
                                    stringResource(R.string.knowledge_import_archive_entry, problem.name, stringResource(problemStatus)),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        when (task.state) {
                            KnowledgeJobState.QUEUED, KnowledgeJobState.RUNNING, KnowledgeJobState.WAITING_FOR_INPUT ->
                                MuseCapsuleButton(
                                    text = stringResource(R.string.common_cancel),
                                    onClick = { scope.launch { imports.cancel(task.id) } },
                                    fillWidth = false,
                                )
                            KnowledgeJobState.FAILED, KnowledgeJobState.CANCELLED, KnowledgeJobState.SUCCEEDED_WITH_WARNINGS ->
                                MuseCapsuleButton(
                                    text = stringResource(R.string.common_retry),
                                    onClick = { scope.launch { imports.retry(task.id) } },
                                    fillWidth = false,
                                )
                            KnowledgeJobState.CANCEL_REQUESTED, KnowledgeJobState.SUCCEEDED -> Unit
                        }
                    }
                }
            },
            onConfirm = null,
            dismissText = stringResource(R.string.common_close),
            onDismiss = { showImportTasks = false },
        )
    }


    indexOperation?.takeIf { reindexDialogVisible }?.let { operation ->
        key(operation.target) {
            KnowledgeIndexDialog(
                operation = operation,
                onDismiss = {
                    reindexDialogVisible = false
                    indexOperations.clear(operation)
                },
                onOpenDocument = { id ->
                    reindexDialogVisible = false
                    detailDocumentId = id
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
                val pending = pendingImportUris.toList()
                pendingImportUris = arrayListOf()
                libraryChoice = null
                when (choice) {
                    KnowledgeLibraryChoice.Import -> startImport(
                        pending,
                        library.id,
                        KnowledgeFolderBrowser.importFolderPath(library.id, browsingKbId, currentFolderPath, searchQuery),
                    )
                    KnowledgeLibraryChoice.Study -> onOpenStudyTopics?.invoke(library.id)
                }
            },
            onDismiss = {
                pendingImportUris = arrayListOf()
                libraryChoice = null
            },
        )
    }

    // 排序选择弹窗
    if (showSortMenu) {
        MuseDialog(
            onDismissRequest = { showSortMenu = false },
            title = stringResource(R.string.knowledge_sort),
            content = {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
                ) {
                    KnowledgeSortMode.entries.forEach { mode ->
                        val selected = mode == sortMode
                        Surface(
                            onClick = {
                                sortMode = mode
                                showSortMenu = false
                            },
                            shape = MuseShapes.semiLarge,
                            color = if (selected) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(
                                        horizontal = MusePaddings.iconPadding,
                                        vertical = MusePaddings.inputPadding,
                                    ),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(MusePaddings.iconPadding),
                            ) {
                                Icon(
                                    imageVector = mode.icon,
                                    contentDescription = null,
                                    tint = if (selected) {
                                        MaterialTheme.colorScheme.onPrimaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                    modifier = Modifier.size(MuseIconSizes.iconMedium),
                                )
                                Text(
                                    text = stringResource(mode.labelRes),
                                    style = MaterialTheme.typography.bodyMedium.copy(
                                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                    ),
                                    color = if (selected) {
                                        MaterialTheme.colorScheme.onPrimaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                    modifier = Modifier.weight(1f),
                                )
                                if (selected) {
                                    Icon(
                                        imageVector = MuseIcons.check,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                        modifier = Modifier.size(MuseIconSizes.iconMedium),
                                    )
                                }
                            }
                        }
                    }
                }
            },
            dismissText = stringResource(R.string.common_cancel),
            onDismiss = { showSortMenu = false },
        )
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
