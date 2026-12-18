package io.zer0.muse.ui.screen

import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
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
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.common.FileSizeFormatter
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.PageDisplaySettings
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.doc.OfficePreviewFormat
import io.zer0.muse.ui.artifact.ArtifactPreviewArrival
import io.zer0.muse.ui.artifact.LocalArtifactPreviewArrival
import io.zer0.muse.ui.common.MuseFloatingActionItem
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseBottomSheet
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseSearchField
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.media.FullScreenMediaViewer
import io.zer0.muse.ui.common.media.WindowWidthClass
import io.zer0.muse.ui.common.media.fillPageContent
import io.zer0.muse.ui.common.media.rememberWindowWidthClass
import io.zer0.muse.ui.common.navigation.MuseTopBar
import io.zer0.muse.ui.common.navigation.MuseTopBarMenu
import io.zer0.muse.ui.common.state.MuseEmptyState
import io.zer0.muse.ui.common.state.MuseErrorStateBox
import io.zer0.muse.ui.common.state.MuseLoadingState
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.common.surface.MuseDialogWindowEffect
import io.zer0.muse.ui.common.surface.MuseDivider
import io.zer0.muse.ui.media.MuseVideoPlayerDialog
import io.zer0.muse.ui.theme.MuseDateFormats
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.pill
import io.zer0.muse.ui.theme.titleSmallStrong
import io.zer0.muse.ui.workspace.OpenWorkspaceDraft
import io.zer0.muse.ui.workspace.WorkspaceAudioPreview
import io.zer0.muse.ui.workspace.WorkspaceDirectoryScrollAnchor
import io.zer0.muse.ui.workspace.WorkspaceFileAccessDialog
import io.zer0.muse.ui.workspace.WorkspaceFileProcessingDialog
import io.zer0.muse.ui.workspace.WorkspaceProcessingPage
import io.zer0.muse.ui.workspace.WorkspaceProcessingSelection
import io.zer0.muse.ui.workspace.WorkspaceOfficePreview
import io.zer0.muse.ui.workspace.rememberWorkspaceFileExport
import io.zer0.muse.workspace.WorkspaceFileProcessing
import io.zer0.muse.workspace.WorkspaceManager
import io.zer0.muse.workspace.WorkspaceMount
import io.zer0.muse.workspace.WorkspacePathParser
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

@Composable
fun WorkspaceScreen(
    onBack: () -> Unit,
    /** 仅首次进入时采用调用方传入的目录。 */
    initialPath: String? = null,
    /** 打开产物中心。 */
    onOpenArtifacts: () -> Unit = {},
) = WorkspaceScreen(onBack, initialPath, onOpenArtifacts, null, null, null)

@Composable
internal fun WorkspaceScreen(
    onBack: () -> Unit,
    initialPath: String?,
    onOpenArtifacts: () -> Unit,
    onOpenSource: ((String, String?) -> Unit)?,
    onOpenKnowledge: (() -> Unit)?,
    onOpenWorkspaceDraft: OpenWorkspaceDraft?,
) {
    val workspaceManager: WorkspaceManager = koinInject()
    val settings: SettingsRepository = koinInject()
    val showFileTypeIcons by settings.appearance.pageDisplay.workspaceFileTypeIcons
        .collectAsStateWithLifecycle(initialValue = PageDisplaySettings.DEFAULT_VISIBLE)
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val localizedResources = LocalResources.current
    val database: io.zer0.muse.data.session.MuseDb = koinInject()
    val knowledgeImport: io.zer0.muse.knowledge.ingest.KnowledgeImportService = koinInject()
    val fileProcessing = remember(context.applicationContext, workspaceManager, database, knowledgeImport) {
        WorkspaceFileProcessing(context.applicationContext, workspaceManager, database, knowledgeImport)
    }
    var processingSelection by remember { mutableStateOf<WorkspaceProcessingSelection?>(null) }
    var showFileAccess by remember { mutableStateOf(false) }
    fun openProcessing(entry: WorkspaceManager.WorkspaceEntry, page: WorkspaceProcessingPage) {
        processingSelection = WorkspaceProcessingSelection(entry, page)
    }
    val mainMountLabel = stringResource(R.string.workspace_title)
    val toolOutputsMountLabel = stringResource(R.string.workspace_tool_outputs)
    val widthClass = rememberWindowWidthClass()
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val searchFocus = remember { FocusRequester() }
    val history = remember(context.applicationContext) {
        Ui106StoredIds(context.applicationContext, "opened_files")
    }

    // 当前所在目录的相对路径(空串 = 根目录)
    // 前端修复 (持久化-1): currentPath 改 rememberSaveable,旋转/进程重建不丢当前目录
    var currentPath by rememberSaveable { mutableStateOf("") }
    val directoryScroll = rememberSaveableStateHolder()
    // 只播种一次：之后用户在工作区页里自己翻目录，返回不该被拉回进来时的位置。
    var seeded by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(initialPath, seeded) {
        if (!seeded && !initialPath.isNullOrBlank()) {
            currentPath = initialPath.trim().trim('/')
            seeded = true
        }
    }
    var directoryRevision by remember { mutableIntStateOf(0) }
    // 刷新后按路径回到原文件；锚点只属于一个目录，换目录即清空，不跨目录恢复。
    var scrollAnchor by remember { mutableStateOf<WorkspaceDirectoryScrollAnchor.Anchor?>(null) }
    var pendingScrollRestore by remember { mutableStateOf<WorkspaceDirectoryScrollAnchor.Anchor?>(null) }
    LaunchedEffect(currentPath) {
        scrollAnchor = null
        pendingScrollRestore = null
    }
    var isImporting by remember { mutableStateOf(false) }
    var pendingImportDirectory by rememberSaveable { mutableStateOf<String?>(null) }
    val listing by rememberWorkspaceDirectory(currentPath, directoryRevision) { path ->
        resultOf { workspaceManager.listDir(path) }
            .onError { _, error -> Logger.w("WorkspaceScreen", "无法加载工作区目录", error) }
            .getOrNull() ?: WorkspaceManager.ListResult.Error(localizedResources.getString(R.string.workspace_listing_failed))
    }
    val entries = (listing as? WorkspaceManager.ListResult.Success)?.entries.orEmpty()
    val error = listing as? WorkspaceManager.ListResult.Error

    // 弹窗状态
    // 前端修复 (持久化-1): 弹窗目标均为复杂对象类型(WorkspaceEntry?/CreateType?),无法直接 saveable,保持 remember;
    // 弹窗属临时交互态,进程重建后自动关闭可接受
    // 查看文件内容弹窗
    var viewingEntry by remember { mutableStateOf<WorkspaceManager.WorkspaceEntry?>(null) }
    // v2.0.1: PDF 文档预览目标（pdf.js 全屏渲染）
    var docPreviewEntry by remember { mutableStateOf<WorkspaceManager.WorkspaceEntry?>(null) }
    // v2.6.22: 非文本文件的预览/说明弹窗。以前 jpg/mp3 也走文本弹窗，用户只看得见文件名。
    var mediaEntry by remember { mutableStateOf<WorkspaceManager.WorkspaceEntry?>(null) }
    var mediaInfo by remember { mutableStateOf<WorkspaceManager.MediaTarget?>(null) }
    var mediaShareUri by remember { mutableStateOf<android.net.Uri?>(null) }
    var viewingContent by remember { mutableStateOf<String?>(null) }
    var viewingLoading by remember { mutableStateOf(false) }
    var viewingOnlyHistory by remember { mutableStateOf(false) }
    var fileHistoryPath by remember { mutableStateOf<String?>(null) }
    var previewRefresh by remember { mutableIntStateOf(0) }
    var htmlOverlay by remember { mutableStateOf<Pair<String, String>?>(null) }
    var searchQuery by rememberSaveable(currentPath) { mutableStateOf("") }
    var searchRequest by remember(currentPath) { mutableIntStateOf(0) }
    var showSearch by rememberSaveable(currentPath) { mutableStateOf(false) }
    var showLocation by rememberSaveable { mutableStateOf(false) }
    fun closeSearch() {
        focusManager.clearFocus()
        keyboard?.hide()
        showSearch = false
        searchQuery = ""
    }
    val recentFile by key(currentPath, history.ids, directoryRevision) {
        produceState<WorkspaceManager.WorkspaceEntry?>(
            initialValue = null,
        ) {
            if (currentPath.isEmpty()) {
                value = ui106FindRecentFile(workspaceManager, history.ids, ::parentPath)
            }
        }
    }
    var selectedKeys by remember(currentPath) { mutableStateOf(emptySet<String>()) }
    val selection = entries.filter { it.listKey in selectedKeys }

    fun toggleSelection(entry: WorkspaceManager.WorkspaceEntry) {
        selectedKeys = if (entry.listKey in selectedKeys) selectedKeys - entry.listKey else selectedKeys + entry.listKey
    }
    var menuEntry by remember { mutableStateOf<WorkspaceManager.WorkspaceEntry?>(null) }
    // 删除确认弹窗
    var deleteEntry by remember { mutableStateOf<WorkspaceManager.WorkspaceEntry?>(null) }
    // 重命名弹窗
    var renameEntry by remember { mutableStateOf<WorkspaceManager.WorkspaceEntry?>(null) }
    // 新建弹窗(类型:文件 / 文件夹)
    var createDialog by remember { mutableStateOf<CreateType?>(null) }
    var showTemplates by remember { mutableStateOf(false) }
    if (showTemplates) {
        io.zer0.muse.ui.plugin.ToolPkgTemplateGallery(
            kind = io.zer0.muse.data.plugin.ToolPkgTemplates.Kind.PROJECT,
            onProject = { path ->
                currentPath = path
                showTemplates = false
            },
            onDismiss = { showTemplates = false },
        )
    }
    // 挂载表与挂载管理弹窗
    var mounts by remember { mutableStateOf<List<WorkspaceMount>>(emptyList()) }
    var mountsRevision by remember { mutableIntStateOf(0) }
    var mountsLoadFailed by remember { mutableStateOf(false) }
    var mountSheetOpen by remember { mutableStateOf(false) }
    // 将授权管理与文件删除分开，确认前说明原件会保留。
    var removeMountTarget by remember { mutableStateOf<WorkspaceMount?>(null) }

    val dateFormat = remember { SimpleDateFormat(MuseDateFormats.DATE_TIME_FULL, Locale.getDefault()) }

    // Route directory changes and refreshes through the same cancellable load.
    fun reload() {
        pendingScrollRestore = pendingScrollRestore ?: scrollAnchor?.takeIf {
            it.directory == currentPath && it.path.isNotEmpty()
        }
        directoryRevision++
    }

    /**
     * 打开非文本文件（v2.6.22）。
     *
     * 类型与 Uri 都问 [WorkspaceManager.resolveMedia] 要：路径校验、能力位、挂载边界
     * 全走那一条现成的路，界面不自己拼路径；内容嗅探也只有一份，不会出现
     * 「列表说是图、点开又当文本」的两套判定。
     */
    var mediaJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    fun openMediaPreview(entry: WorkspaceManager.WorkspaceEntry) {
        mediaJob?.cancel()
        mediaJob = scope.launch {
            val directory = currentPath
            val target = workspaceManager.resolveMedia(entry.relativePath)
            currentCoroutineContext().ensureActive()
            if (currentPath != directory) return@launch
            mediaInfo = target
            // file:// 不能直接交给其他应用（FileUriExposedException），要过 FileProvider；
            // 挂载到公共目录或 SAF 授权目录时本身就是 content://，直接给。
            mediaShareUri = target?.uri?.let { u ->
                runCatching {
                    if (u.scheme == "file") {
                        FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", java.io.File(requireNotNull(u.path)))
                    } else {
                        u
                    }
                }.getOrNull()
            }
            mediaEntry = entry
            if (target != null) history.promote(entry.relativePath)
        }
    }

    val exportFile = rememberWorkspaceFileExport(workspaceManager)

    val importFilesLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris ->
        val targetDirectory = pendingImportDirectory
        pendingImportDirectory = null
        if (targetDirectory != null && uris.isNotEmpty()) {
            isImporting = true
            scope.launch {
                try {
                    val batch = summarizeFileImports(uris.map { uri -> workspaceManager.importFile(uri, targetDirectory) })
                    if (targetDirectory == currentPath) reload()
                    val message = if (batch.failed == 0) {
                        localizedResources.getString(R.string.workspace_import_success, batch.imported)
                    } else {
                        localizedResources.getString(
                            R.string.files_import_summary,
                            batch.imported,
                            batch.failed,
                            batch.firstFailure,
                        )
                    }
                    MuseToast.show(message)
                } finally {
                    isImporting = false
                }
            }
        }
    }

    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
        mountsRevision++
        reload()
    }

    LaunchedEffect(mountsRevision) {
        mountsLoadFailed = false
        val result = resultOf { workspaceManager.mounts() }
        currentCoroutineContext().ensureActive()
        result.onSuccess { mounts = it }.onError { _, error ->
            Logger.w("WorkspaceScreen", "无法加载挂载列表", error)
            mountsLoadFailed = true
        }
    }

    val knownMountIds = remember(mounts) { mounts.mapTo(mutableSetOf()) { it.id } }
    val currentMountId = remember(currentPath, knownMountIds) {
        val prefix = currentPath.substringBefore(':', "")
        if (prefix.isNotEmpty() && prefix in knownMountIds) prefix else WorkspaceMount.MAIN_ID
    }
    val currentMount = mounts.firstOrNull { it.id == currentMountId }
    val currentReadOnly = currentMount?.isReadOnly == true

    // 选一个目录作为新挂载：拿持久化授权再登记。
    val mountDirectoryLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val label = mountLabelFromUri(uri)
            val id = nextMountId(label, workspaceManager.mounts().mapTo(mutableSetOf()) { it.id })
            when (val r = workspaceManager.registerSafDirectory(uri, id, label)) {
                is io.zer0.muse.workspace.WorkspaceMountStore.MountStoreResult.Success -> {
                    mountsRevision++
                    reload()
                    MuseToast.show(localizedResources.getString(R.string.workspace_mount_added, label))
                }
                is io.zer0.muse.workspace.WorkspaceMountStore.MountStoreResult.Error -> {
                    mountsRevision++
                    MuseToast.show(localizedResources.getString(R.string.workspace_mount_failed, r.message))
                }
            }
        }
    }

    fun openEntry(entry: WorkspaceManager.WorkspaceEntry) {
        mediaJob?.cancel()
        if (selectedKeys.isNotEmpty()) {
            toggleSelection(entry)
            return
        }
        focusManager.clearFocus()
        keyboard?.hide()
        if (entry.isDirectory) {
            currentPath = entry.relativePath
            return
        }
        val guessed = io.zer0.muse.workspace.WorkspaceFileSniffer.guessKind(entry.name)
        when {
            entry.name.endsWith(".pdf", ignoreCase = true) -> docPreviewEntry = entry
            OfficePreviewFormat.from(entry.name, "") != null ||
                guessed in ui106WorkspaceMediaKinds -> openMediaPreview(entry)
            else -> {
                viewingOnlyHistory = false
                viewingEntry = entry
                viewingContent = null
                viewingLoading = true
            }
        }
    }

    // 计算当前目录显示名(根目录 = "工作区",挂载根 = 挂载名,子目录 = 最末段名)
    val currentName = when {
        currentPath.isEmpty() -> stringResource(R.string.workspace_title)
        currentPath.endsWith(":/") || currentPath.endsWith(":") ->
            currentMount?.let { mountDisplayName(it, mainMountLabel, toolOutputsMountLabel) }
                ?: stringResource(R.string.workspace_title)
        else -> currentPath.substringAfterLast('/').let { raw ->
            workspaceDirectoryLabelRes(raw)?.let { stringResource(it) } ?: raw
        }
    }

    // 手势/系统返回必须在模块内逐层退栈：文档预览 → 文本查看 → 媒体弹窗 → 长按菜单 →
    // 挂载表 → 上级目录。缺这层时 NavHost 直接 pop 整个工作区路由，用户在二/三层一划就回首页。
    // 删除确认/重命名/新建走 MuseDialog，Dialog 窗口自己消费返回，不在这里重复处理。
    BackHandler(
        enabled = docPreviewEntry != null || viewingEntry != null || mediaEntry != null ||
            menuEntry != null || mountSheetOpen || selectedKeys.isNotEmpty() ||
            showSearch || currentPath.isNotEmpty(),
    ) {
        when {
            docPreviewEntry != null -> docPreviewEntry = null
            viewingEntry != null -> {
                viewingEntry = null
                viewingContent = null
            }
            mediaEntry != null -> {
                mediaEntry = null
                mediaInfo = null
                mediaShareUri = null
            }
            menuEntry != null -> menuEntry = null
            mountSheetOpen -> mountSheetOpen = false
            selectedKeys.isNotEmpty() -> selectedKeys = emptySet()
            showSearch -> closeSearch()
            else -> currentPath = parentPath(currentPath)
        }
    }

    io.zer0.muse.ui.common.surface.MusePageScaffold(
        topBar = {
            Column {
                MuseTopBar(
                    title = if (selection.isEmpty()) {
                        mainMountLabel
                    } else {
                        stringResource(R.string.workspace_selection_count, selection.size)
                    },
                    onBack = when {
                        selectedKeys.isNotEmpty() -> ({ selectedKeys = emptySet() })
                        showSearch -> ::closeSearch
                        currentPath.isNotEmpty() -> ({ currentPath = parentPath(currentPath) })
                        else -> onBack
                    },
                    largeTitle = false,
                    actions = {
                        if (selection.isNotEmpty()) {
                            MuseTactileButton(
                                icon = MuseIcons.copy,
                                contentDescription = stringResource(R.string.workspace_copy_selected_paths),
                                onClick = {
                                    io.zer0.muse.util.copyFileText(
                                        context,
                                        selection.joinToString("\n") { it.relativePath },
                                        R.string.workspace_path_copied,
                                    )
                                },
                            )
                        } else {
                            Ui106WorkspaceCreate(
                                enabled = !currentReadOnly && !isImporting &&
                                    listing is WorkspaceManager.ListResult.Success,
                                onFile = { createDialog = CreateType.FILE },
                                onFolder = { createDialog = CreateType.FOLDER },
                            )
                            MuseTopBarMenu(
                                contentDescription = stringResource(R.string.action_more),
                                items = listOf(
                                    MuseFloatingActionItem(
                                        "artifacts",
                                        MuseIcons.fileText,
                                        stringResource(R.string.artifact_center_title),
                                        onClick = onOpenArtifacts,
                                    ),
                                    MuseFloatingActionItem(
                                        "import",
                                        MuseIcons.download,
                                        stringResource(R.string.workspace_import_file),
                                        enabled = !isImporting && pendingImportDirectory == null && !currentReadOnly &&
                                            listing is WorkspaceManager.ListResult.Success,
                                        onClick = {
                                            pendingImportDirectory = currentPath
                                            runCatching { importFilesLauncher.launch(arrayOf("*/*")) }.onFailure {
                                                pendingImportDirectory = null
                                                MuseToast.show(localizedResources.getString(R.string.workspace_import_failed, it.message))
                                            }
                                        },
                                    ),
                                    MuseFloatingActionItem(
                                        "find",
                                        MuseIcons.search,
                                        stringResource(R.string.workspace_search_placeholder),
                                        enabled = entries.isNotEmpty(),
                                        onClick = {
                                            showSearch = true
                                            searchRequest++
                                        },
                                    ),
                                    MuseFloatingActionItem(
                                        "locations",
                                        MuseIcons.folderOpen,
                                        stringResource(R.string.workspace_mounts_title),
                                        onClick = { mountSheetOpen = true },
                                    ),
                                    MuseFloatingActionItem(
                                        "file_access",
                                        MuseIcons.shield,
                                        stringResource(R.string.ui107_workspace_access),
                                        onClick = { showFileAccess = true },
                                    ),
                                    MuseFloatingActionItem(
                                        "location",
                                        MuseIcons.folder,
                                        stringResource(R.string.workspace_location_title),
                                        onClick = { showLocation = true },
                                    ),
                                    MuseFloatingActionItem(
                                        "project_template",
                                        MuseIcons.folderOpen,
                                        stringResource(R.string.toolpkg_template_projects),
                                        onClick = { showTemplates = true },
                                    ),
                                    MuseFloatingActionItem(
                                        "root",
                                        MuseIcons.home,
                                        stringResource(R.string.workspace_go_root),
                                        enabled = currentPath.isNotEmpty(),
                                        onClick = {
                                            if (showSearch) closeSearch()
                                            currentPath = ""
                                        },
                                    ),
                                ),
                            )
                        }
                    },
                )
                if (currentPath.isNotEmpty()) {
                    Ui106WorkspaceParent(
                        name = currentName,
                        path = currentPath.takeUnless { it.endsWith(":") || it.endsWith(":/") },
                        onClick = { currentPath = parentPath(currentPath) },
                    )
                }
                if (showSearch) {
                    Row(
                        modifier = Modifier.padding(horizontal = MusePaddings.screen, vertical = MuseSpacing.xs),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        MuseSearchField(
                            query = searchQuery,
                            onQueryChange = { searchQuery = it },
                            placeholder = stringResource(R.string.workspace_search_placeholder),
                            modifier = Modifier.weight(1f).focusRequester(searchFocus),
                            onSearch = {
                                focusManager.clearFocus()
                                keyboard?.hide()
                            },
                        )
                        MuseTactileButton(
                            icon = MuseIcons.x,
                            contentDescription = stringResource(R.string.ui106_workspace_close_search),
                            onClick = ::closeSearch,
                        )
                    }
                    LaunchedEffect(searchRequest) {
                        if (searchRequest > 0) searchFocus.requestFocus()
                    }
                }
                if (currentReadOnly && currentMount?.removalPending != true) {
                    Text(
                        text = stringResource(
                            when {
                                currentMount?.canRead == false -> R.string.workspace_mount_permission_lost
                                else -> R.string.workspace_mount_read_only
                            },
                        ),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(horizontal = MusePaddings.screen, vertical = MusePaddings.tightGap),
                    )
                }
            }
        },
        containerColor = MaterialTheme.colorScheme.background,
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .navigationBarsPadding()
                .imePadding(),
            contentAlignment = Alignment.TopCenter,
        ) {
            when {
                isImporting -> {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(top = innerPadding.calculateTopPadding()),
                        contentAlignment = Alignment.Center,
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            MuseSpinner()
                            Spacer(Modifier.size(MusePaddings.contentGap))
                            Text(stringResource(R.string.workspace_import_in_progress))
                        }
                    }
                }
                listing == null -> {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(top = innerPadding.calculateTopPadding()),
                        contentAlignment = Alignment.Center,
                    ) {
                        MuseLoadingState()
                    }
                }
                error != null -> {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(top = innerPadding.calculateTopPadding()),
                        contentAlignment = Alignment.Center,
                    ) {
                        MuseErrorStateBox(
                            message = error.message,
                            onRetry = { reload() },
                        )
                    }
                }
                else -> {
                    val trimmedQuery = searchQuery.trim()
                    val filteredEntries = remember(entries, trimmedQuery) {
                        val searchesPath = '/' in trimmedQuery || ':' in trimmedQuery
                        entries.filter {
                            it.name.contains(trimmedQuery, ignoreCase = true) ||
                                (searchesPath && it.relativePath.contains(trimmedQuery, ignoreCase = true))
                        }
                    }
                    val visiblePaths = remember(filteredEntries) { filteredEntries.map { it.relativePath } }
                    val indexByListKey = remember(filteredEntries) {
                        filteredEntries.withIndex().associate { (index, entry) -> entry.listKey to index }
                    }
                    val leadingItems = (if (currentPath.isEmpty() && !showSearch && selection.isEmpty()) {
                        (if (recentFile != null) 1 else 0) + 1
                    } else {
                        0
                    }) + if (!showSearch) 1 else 0
                    directoryScroll.SaveableStateProvider(currentPath) {
                        val scroll = androidx.compose.foundation.lazy.rememberLazyListState()
                        LaunchedEffect(trimmedQuery, showSearch) {
                            if (showSearch) scroll.scrollToItem(0)
                        }
                        LaunchedEffect(listing, directoryRevision, currentPath, trimmedQuery, showSearch) {
                            val pending = pendingScrollRestore ?: return@LaunchedEffect
                            pendingScrollRestore = null
                            if (showSearch || trimmedQuery.isNotEmpty() || pending.directory != currentPath) {
                                return@LaunchedEffect
                            }
                            val resolution = WorkspaceDirectoryScrollAnchor.resolve(pending, currentPath, visiblePaths)
                                ?: return@LaunchedEffect
                            scroll.scrollToItem(leadingItems + resolution.index)
                            scrollAnchor = WorkspaceDirectoryScrollAnchor.capture(currentPath, visiblePaths, resolution.index)
                            if (!resolution.exact) {
                                val name = filteredEntries.getOrNull(resolution.index)?.name ?: resolution.path
                                MuseToast.show(
                                    localizedResources.getString(R.string.audit10_scroll_anchor_nearby, name),
                                )
                            }
                        }
                        LaunchedEffect(scroll, filteredEntries, trimmedQuery, showSearch, currentPath) {
                            if (showSearch || trimmedQuery.isNotEmpty()) return@LaunchedEffect
                            snapshotFlow {
                                scroll.layoutInfo.visibleItemsInfo.firstOrNull()?.key
                            }.collect { key ->
                                if (pendingScrollRestore != null) return@collect
                                val index = (key as? String)?.let(indexByListKey::get)
                                scrollAnchor = index?.let {
                                    WorkspaceDirectoryScrollAnchor.capture(currentPath, visiblePaths, it)
                                }
                            }
                        }
                        LazyColumn(
                            state = scroll,
                            modifier = Modifier
                                .fillPageContent(widthClass == WindowWidthClass.Expanded)
                                .padding(horizontal = MusePaddings.screen),
                            contentPadding = PaddingValues(
                                top = innerPadding.calculateTopPadding() + MuseSpacing.sm,
                                bottom = innerPadding.calculateBottomPadding() + MuseSpacing.lg,
                            ),
                        ) {
                            if (currentPath.isEmpty() && !showSearch && selection.isEmpty()) {
                                recentFile?.let { recent ->
                                    item(key = "__recent__") {
                                        Ui106WorkspaceRecent(
                                            entry = recent,
                                            onClick = { openEntry(recent) },
                                            modifier = Modifier.padding(bottom = MuseSpacing.sm),
                                        )
                                    }
                                }
                                item(key = "__artifacts__") {
                                    Ui106WorkspaceArtifacts(onOpenArtifacts)
                                }
                            }
                            if (!showSearch) {
                                item(key = "__files__") {
                                    Ui106WorkspaceHeading(
                                        text = stringResource(R.string.ui106_workspace_files),
                                        modifier = Modifier.padding(top = MuseSpacing.lg, bottom = MuseSpacing.sm),
                                    )
                                }
                            }
                            if (filteredEntries.isEmpty()) {
                                item(key = "__empty__") {
                                    MuseEmptyState(
                                        icon = if (trimmedQuery.isEmpty()) MuseIcons.folder else MuseIcons.search,
                                        title = stringResource(
                                            if (trimmedQuery.isEmpty()) R.string.workspace_empty
                                            else R.string.workspace_search_no_results,
                                        ),
                                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                                    )
                                }
                            }
                            items(filteredEntries, key = { it.listKey }) { entry ->
                                WorkspaceEntryRow(
                                    entry = entry,
                                    dateFormat = dateFormat,
                                    selected = entry.listKey in selectedKeys,
                                    showFileTypeIcons = showFileTypeIcons,
                                    selecting = selectedKeys.isNotEmpty(),
                                    onClick = { openEntry(entry) },
                                    onLongClick = { toggleSelection(entry) },
                                    onOpenMenu = {
                                        focusManager.clearFocus()
                                        keyboard?.hide()
                                        menuEntry = entry
                                    },
                                )
                                MuseDivider(startIndent = Dp.Hairline)
                            }
                        }
                    }
                }
            }
        }
    }

    if (showLocation) {
        MuseDialog(
            onDismissRequest = { showLocation = false },
            content = {
                io.zer0.muse.ui.workspace.WorkspaceLocationCard(workspaceManager.rootDir)
            },
            dismissText = stringResource(R.string.common_close),
            onDismiss = { showLocation = false },
        )
    }

    val hasFileHistory by produceState(false, viewingEntry, previewRefresh, fileHistoryPath) {
        val path = viewingEntry?.relativePath
        value = path != null && workspaceManager.workspaceTextHistory(path).isNotEmpty()
    }
    LaunchedEffect(viewingEntry, previewRefresh) {
        val entry = viewingEntry ?: return@LaunchedEffect
        val r = readCurrentPreview(entry, { viewingEntry }) { workspaceManager.readFile(it) }
            ?: return@LaunchedEffect
        when (r) {
            is WorkspaceManager.ReadResult.Success -> {
                viewingOnlyHistory = false
                viewingContent = r.content
                history.promote(entry.relativePath)
            }
            is WorkspaceManager.ReadResult.Error -> {
                val canViewHistory = workspaceManager.workspaceTextHistory(entry.relativePath).isNotEmpty()
                if (viewingEntry != entry) return@LaunchedEffect
                if (canViewHistory) {
                    viewingOnlyHistory = true
                    viewingContent = ""
                } else {
                    viewingEntry = null
                    MuseToast.show(localizedResources.getString(R.string.workspace_read_failed, entry.name))
                }
            }
            is WorkspaceManager.ReadResult.NotText -> {
                // 扩展名骗了分流（改名成 .txt 的 PNG）：按内容重定向到媒体弹窗，
                // 不把乱码当正文画给用户。
                viewingEntry = null
                viewingContent = null
                openMediaPreview(entry)
            }
        }
        viewingLoading = false
    }

    // 文件内容全屏阅读器 / HTML 全屏预览
    viewingEntry?.let { entry ->
        if (viewingLoading) {
            MuseDialog(
                onDismissRequest = {
                    viewingEntry = null
                    viewingContent = null
                },
                title = entry.name,
                content = {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = MusePaddings.sectionGap),
                        contentAlignment = Alignment.Center,
                    ) {
                        MuseSpinner(size = MuseIconSizes.iconMedium)
                    }
                },
                dismissText = stringResource(R.string.common_close),
                onDismiss = {
                    viewingEntry = null
                    viewingContent = null
                },
            )
        } else {
            val contentText = viewingContent
            if (contentText != null) {
                val (mode, lang) = remember(entry.name) {
                    io.zer0.muse.ui.artifact.inferRenderModeFromFileName(entry.name)
                }
                val openHistory = if (hasFileHistory || viewingOnlyHistory) {
                    { fileHistoryPath = entry.relativePath }
                } else {
                    null
                }
                if (!viewingOnlyHistory && mode == io.zer0.muse.ui.artifact.ArtifactRenderMode.RichWeb) {
                    androidx.compose.ui.window.Dialog(
                        onDismissRequest = {
                            viewingEntry = null
                            viewingContent = null
                        },
                        properties = androidx.compose.ui.window.DialogProperties(
                            usePlatformDefaultWidth = false,
                            decorFitsSystemWindows = false,
                        ),
                    ) {
                        MuseDialogWindowEffect(forceFullScreen = true)
                        CompositionLocalProvider(LocalArtifactPreviewArrival provides ArtifactPreviewArrival.WorkspaceFile) {
                            HtmlPreviewScreen(
                                html = contentText,
                                language = lang ?: "html",
                                title = entry.name,
                                onBack = {
                                    viewingEntry = null
                                    viewingContent = null
                                },
                                onOpenVersions = openHistory,
                                openVersionsLabel = R.string.workspace_file_history,
                                renderedActions = {
                                    Ui106WorkspaceAction(
                                        icon = MuseIcons.link,
                                        label = stringResource(R.string.ui107_workspace_source),
                                        onClick = { openProcessing(entry, WorkspaceProcessingPage.SOURCE) },
                                    )
                                },
                            )
                        }
                    }
                } else {
                    val shareCurrent: () -> Unit = {
                        io.zer0.muse.util.ShareIntentHelper.shareTextOrFileSafely(
                            context = context,
                            mime = "text/plain",
                            content = contentText,
                            subject = entry.name,
                            chooserTitle = localizedResources.getString(R.string.artifact_share_chooser),
                        )
                    }
                    CompositionLocalProvider(LocalArtifactPreviewArrival provides ArtifactPreviewArrival.WorkspaceFile) {
                        io.zer0.muse.ui.artifact.FullScreenDocumentReader(
                            title = entry.name,
                            subtitle = if (viewingOnlyHistory) stringResource(R.string.workspace_history_original_unavailable) else lang?.uppercase(),
                            content = contentText,
                            mode = if (viewingOnlyHistory) io.zer0.muse.ui.artifact.ArtifactRenderMode.PlainText else mode,
                            language = lang,
                            onDismiss = {
                                viewingEntry = null
                                viewingContent = null
                            },
                            onCopy = if (viewingOnlyHistory) null else { copied ->
                                io.zer0.muse.util.copyFileText(context, copied, R.string.quick_notes_copied)
                            },
                            onShare = shareCurrent.takeUnless { viewingOnlyHistory },
                            onHtmlPreview = if (viewingOnlyHistory) null else { previewHtml -> htmlOverlay = previewHtml to entry.name },
                            extraActions = buildList {
                                if (!viewingOnlyHistory) {
                                    add(io.zer0.muse.ui.artifact.ReaderExtraAction(
                                        label = stringResource(R.string.ui107_workspace_source),
                                        icon = MuseIcons.link,
                                        onClick = { openProcessing(entry, WorkspaceProcessingPage.SOURCE) },
                                    ))
                                }
                                if (openHistory != null) {
                                    add(io.zer0.muse.ui.artifact.ReaderExtraAction(
                                        label = stringResource(R.string.workspace_file_history),
                                        icon = MuseIcons.history,
                                        onClick = openHistory,
                                    ))
                                }
                            },
                        )
                    }
                }
            }
        }
    }

    fileHistoryPath?.takeIf { it == viewingEntry?.relativePath }?.let { path ->
        androidx.compose.runtime.key(path) {
            WorkspaceFileHistorySheet(
                manager = workspaceManager,
                path = path,
                onDismiss = { fileHistoryPath = null },
                onSaved = { restored ->
                    directoryRevision++
                    if (restored && viewingEntry?.relativePath == path) previewRefresh++
                },
            )
        }
    }

    htmlOverlay?.let { (previewHtml, previewTitle) ->
        androidx.compose.ui.window.Dialog(
            onDismissRequest = { htmlOverlay = null },
            properties = androidx.compose.ui.window.DialogProperties(
                usePlatformDefaultWidth = false,
                decorFitsSystemWindows = false,
            ),
        ) {
            MuseDialogWindowEffect(forceFullScreen = true)
            CompositionLocalProvider(LocalArtifactPreviewArrival provides ArtifactPreviewArrival.WorkspaceFile) {
                HtmlPreviewScreen(
                    html = previewHtml,
                    title = previewTitle,
                    onBack = { htmlOverlay = null },
                )
            }
        }
    }

    docPreviewEntry?.let { entry ->
        Ui106WorkspacePdfPreview(
            manager = workspaceManager,
            entry = entry,
            onDismiss = { docPreviewEntry = null },
            onLoaded = { history.promote(entry.relativePath) },
            onSaveCopy = { exportFile(WorkspacePathParser.format(entry.mountId, entry.mountRelativePath), entry.name) },
            onOpenFileActions = { openProcessing(entry, WorkspaceProcessingPage.SOURCE) },
        )
    }

    // 媒体文件全屏预览：图片走 FullScreenMediaViewer，视频走 MuseVideoPlayerDialog，其余提供元数据与外部打开
    mediaEntry?.let { entry ->
        val info = mediaInfo
        val uriString = info?.uri?.toString()
        val audio = info?.let { io.zer0.muse.workspace.WorkspaceAudioSource.from(it, entry.relativePath) }
        val office = OfficePreviewFormat.from(entry.name, info?.mimeType.orEmpty())
        val saveCopy: () -> Unit = { exportFile(entry.relativePath, entry.name) }
        val clearMedia = {
            mediaEntry = null
            mediaInfo = null
            mediaShareUri = null
        }
        when {
            office != null -> {
                CompositionLocalProvider(LocalArtifactPreviewArrival provides ArtifactPreviewArrival.WorkspaceFile) {
                    WorkspaceOfficePreview(
                        fileName = entry.name,
                        path = entry.relativePath,
                        format = office,
                        openSource = { info },
                        onDismiss = clearMedia,
                        onSaveCopy = saveCopy,
                    )
                }
            }
            audio != null -> {
                WorkspaceAudioPreview(entry.name, audio, clearMedia, saveCopy)
            }
            info?.kind == io.zer0.muse.workspace.WorkspaceFileKind.IMAGE && uriString != null -> {
                FullScreenMediaViewer(
                    images = listOf(uriString),
                    initialIndex = 0,
                    onDismiss = clearMedia,
                    headerExtra = { _, enabled ->
                        MuseTactileButton(
                            icon = MuseIcons.link,
                            contentDescription = stringResource(R.string.ui107_workspace_source),
                            onClick = { openProcessing(entry, WorkspaceProcessingPage.SOURCE) },
                            enabled = enabled,
                        )
                    },
                    onShareImage = mediaShareUri?.let { shareUri ->
                        { _, _ ->
                            runCatching {
                                val intent = Intent(Intent.ACTION_SEND).apply {
                                    type = info.mimeType.ifBlank { "image/*" }
                                    putExtra(Intent.EXTRA_STREAM, shareUri)
                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                }
                                io.zer0.muse.util.ShareIntentHelper.startChooserSafely(
                                    context = context,
                                    shareIntent = intent,
                                    chooserTitle = localizedResources.getString(R.string.common_share),
                                )
                            }
                        }
                    },
                )
            }
            info?.kind == io.zer0.muse.workspace.WorkspaceFileKind.VIDEO && uriString != null -> {
                MuseVideoPlayerDialog(
                    videoUri = uriString,
                    promptSummary = entry.name,
                    onDismiss = clearMedia,
                )
            }
            else -> {
                MuseDialog(
                    onDismissRequest = clearMedia,
                    title = entry.name,
                    content = {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
                        ) {
                            Text(
                                text = info?.let {
                                    localizedResources.getString(
                                        R.string.workspace_media_info,
                                        it.kind.name,
                                        it.mimeType.ifBlank { "-" },
                                        io.zer0.muse.workspace.WorkspaceMediaReport.formatBytes(it.sizeBytes),
                                    )
                                } ?: localizedResources.getString(R.string.workspace_media_info, "-", "-", "-"),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            MenuActionRow(
                                icon = MuseIcons.link,
                                label = stringResource(R.string.ui107_workspace_source),
                                onClick = { openProcessing(entry, WorkspaceProcessingPage.SOURCE) },
                            )
                            mediaShareUri?.let { uri ->
                                MenuActionRow(
                                    icon = MuseIcons.download,
                                    label = stringResource(R.string.workspace_media_open_external),
                                    onClick = {
                                        runCatching {
                                            context.startActivity(
                                                Intent(Intent.ACTION_VIEW).apply {
                                                    setDataAndType(uri, info?.mimeType?.takeIf { it.isNotBlank() } ?: "*/*")
                                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                                },
                                            )
                                        }.onFailure {
                                            MuseToast.show(localizedResources.getString(R.string.workspace_media_no_handler))
                                        }
                                        clearMedia()
                                    },
                                )
                            }
                        }
                    },
                    confirmText = stringResource(R.string.common_close),
                    onConfirm = clearMedia,
                    dismissText = null,
                )
            }
        }
    }

    menuEntry?.let { entry ->
        val entryMount = mounts.firstOrNull { it.id == entry.mountId }
        val canModify = entryMount?.canWrite == true && !entry.relativePath.endsWith(WorkspacePathParser.PREFIX_SEPARATOR)
        MuseBottomSheet(
            onDismissRequest = { menuEntry = null },
            headerContent = {
                Text(
                    text = entry.name,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(vertical = MuseSpacing.sm),
                )
            },
        ) {
            if (canModify) {
                Ui106WorkspaceAction(
                    icon = MuseIcons.edit,
                    label = stringResource(R.string.workspace_rename),
                    onClick = {
                        renameEntry = entry
                        menuEntry = null
                    },
                )
            }
            Ui106WorkspaceAction(
                icon = MuseIcons.copy,
                label = stringResource(R.string.workspace_copy_path),
                onClick = {
                    io.zer0.muse.util.copyFileText(context, entry.relativePath, R.string.workspace_path_copied)
                    menuEntry = null
                },
            )
            if (!entry.isDirectory && entryMount?.canRead == true) {
                Ui106WorkspaceAction(
                    icon = MuseIcons.link,
                    label = stringResource(R.string.ui107_workspace_source),
                    onClick = {
                        menuEntry = null
                        openProcessing(entry, WorkspaceProcessingPage.SOURCE)
                    },
                )
                Ui106WorkspaceAction(
                    icon = MuseIcons.taskRouting,
                    label = stringResource(R.string.ui107_workspace_task),
                    onClick = {
                        menuEntry = null
                        openProcessing(entry, WorkspaceProcessingPage.TASK)
                    },
                )
                Ui106WorkspaceAction(
                    icon = MuseIcons.book,
                    label = stringResource(R.string.ui107_workspace_import),
                    onClick = {
                        menuEntry = null
                        openProcessing(entry, WorkspaceProcessingPage.IMPORT)
                    },
                )
                if (onOpenWorkspaceDraft != null) {
                    Ui106WorkspaceAction(
                        icon = MuseIcons.send,
                        label = stringResource(R.string.ui107_workspace_draft),
                        onClick = {
                            menuEntry = null
                            openProcessing(entry, WorkspaceProcessingPage.DRAFT)
                        },
                    )
                }
                Ui106WorkspaceAction(
                    icon = MuseIcons.download,
                    label = stringResource(R.string.workspace_export),
                    onClick = {
                        menuEntry = null
                        exportFile(entry.relativePath, entry.name)
                    },
                )
            }
            if (canModify) {
                Ui106WorkspaceAction(
                    icon = MuseIcons.trash,
                    label = stringResource(R.string.common_delete),
                    onClick = {
                        deleteEntry = entry
                        menuEntry = null
                    },
                    destructive = true,
                )
            }
        }
    }

    processingSelection?.let { selected ->
        WorkspaceFileProcessingDialog(
            selection = selected,
            manager = workspaceManager,
            processing = fileProcessing,
            onDismiss = { processingSelection = null },
            onOpenSource = onOpenSource,
            onOpenKnowledge = onOpenKnowledge,
            onOpenDraft = onOpenWorkspaceDraft,
        )
    }
    if (showFileAccess) {
        WorkspaceFileAccessDialog(
            processing = fileProcessing,
            manager = workspaceManager,
            onOpenSource = onOpenSource,
            onDismiss = { showFileAccess = false },
        )
    }

    // 移除挂载确认弹窗
    removeMountTarget?.let { mount ->
        var removing by remember(mount.id) { mutableStateOf(false) }
        var removeFailed by remember(mount.id) { mutableStateOf(false) }
        MuseDialog(
            onDismissRequest = { if (!removing) removeMountTarget = null },
            title = stringResource(R.string.workspace_mount_remove),
            content = {
                Column(verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap)) {
                    Text(
                        text = stringResource(R.string.workspace_mount_remove_confirm, mount.label),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (removeFailed) {
                        Text(
                            text = stringResource(R.string.workspace_mount_remove_failed, mount.label),
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            },
            confirmText = stringResource(R.string.workspace_mount_remove),
            confirmEnabled = !removing,
            onConfirm = {
                if (removing) return@MuseDialog
                val target = mount
                removing = true
                removeFailed = false
                scope.launch {
                    try {
                        val removed = workspaceManager.removeMount(target.id)
                        if (!removed) {
                            Logger.w("WorkspaceScreen", "移除挂载失败 id=${target.id}")
                            removeFailed = true
                        } else {
                            history.removePathTree(WorkspacePathParser.format(target.id, ""))
                            if (WorkspacePathParser.parse(currentPath, setOf(target.id)).mountId == target.id) {
                                currentPath = ""
                            }
                            removeMountTarget = null
                        }
                    } catch (cancelled: kotlinx.coroutines.CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        Logger.w("WorkspaceScreen", "移除挂载失败 id=${target.id}", failure)
                        removeFailed = true
                    } finally {
                        mountsRevision++
                        reload()
                        removing = false
                    }
                }
            },
        )
    }

    deleteEntry?.let { entry ->
        var deleting by remember(entry.listKey) { mutableStateOf(false) }
        var deleteError by remember(entry.listKey) { mutableStateOf<String?>(null) }
        MuseDialog(
            onDismissRequest = { if (!deleting) deleteEntry = null },
            title = stringResource(R.string.common_delete),
            content = {
                Column(verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap)) {
                    val consequence = if (entry.mountSystem) {
                        stringResource(R.string.workspace_delete_confirm, entry.name)
                    } else {
                        stringResource(R.string.workspace_delete_confirm_mount, entry.name, entry.mountLabel.ifBlank { entry.mountId })
                    }
                    Text(consequence, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    deleteError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmText = stringResource(R.string.common_delete),
            confirmEnabled = !deleting,
            onConfirm = {
                if (deleting) return@MuseDialog
                deleting = true
                deleteError = null
                scope.launch {
                    try {
                        when (val result = workspaceManager.delete(entry)) {
                            is WorkspaceManager.OpResult.Success -> {
                                history.removePathTree(entry.relativePath)
                                deleteEntry = null
                                MuseToast.show(localizedResources.getString(R.string.chat_list_deleted_toast))
                                reload()
                            }
                            is WorkspaceManager.OpResult.Error -> deleteError = result.message
                        }
                    } finally {
                        deleting = false
                    }
                }
            },
            destructive = true,
        )
    }

    // 重命名弹窗
    renameEntry?.let { entry ->
        key(entry.relativePath) {
            WorkspaceEntryNameDialog(
                title = stringResource(R.string.workspace_rename),
                initialName = entry.name,
                onDismiss = { renameEntry = null },
                onSaved = {
                    renameEntry = null
                    reload()
                },
                onSubmit = { name ->
                    if (name == entry.name) {
                        WorkspaceManager.OpResult.Success
                    } else {
                        val prefix = entry.relativePath.substring(0, entry.relativePath.lastIndexOf('/') + 1)
                        workspaceManager.move(entry.relativePath, prefix + name).also {
                            if (it is WorkspaceManager.OpResult.Success) {
                                history.movePathTree(entry.relativePath, prefix + name)
                            }
                        }
                    }
                },
            )
        }
    }

    // 挂载管理弹窗
    if (mountSheetOpen) {
        MuseDialog(
            onDismissRequest = { mountSheetOpen = false },
            title = stringResource(R.string.workspace_mounts_title),
            content = {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
                ) {
                    if (mountsLoadFailed) {
                        MuseErrorStateBox(
                            message = stringResource(R.string.workspace_listing_failed),
                            onRetry = { mountsRevision++ },
                        )
                    }
                    mounts.forEach { mount ->
                        val selected = mount.id == currentMountId
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(MuseShapes.medium)
                                .then(
                                    // Keep the name and the pending state together when the row
                                    // loses its click action. The retry button remains independent.
                                    if (mount.removalPending) {
                                        Modifier.semantics(mergeDescendants = true) {}
                                    } else {
                                        Modifier.clickable {
                                            currentPath = if (mount.id == WorkspaceMount.MAIN_ID) "" else mount.id + ":/"
                                            mountSheetOpen = false
                                        }
                                    },
                                )
                                .padding(horizontal = MusePaddings.contentGap, vertical = MusePaddings.contentGap),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
                        ) {
                            Text(
                                text = mountDisplayName(mount, mainMountLabel, toolOutputsMountLabel),
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (selected) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurface
                                },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            if (mount.removalPending || mount.capabilities.isEmpty()) {
                                Text(
                                    text = stringResource(
                                        if (mount.removalPending) {
                                            R.string.workspace_mount_removal_pending
                                        } else {
                                            R.string.workspace_mount_permission_lost
                                        },
                                    ),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            } else if (mount.isReadOnly) {
                                Text(
                                    text = stringResource(R.string.workspace_mount_read_only),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            if (!mount.system) {
                                MuseCapsuleButton(
                                    text = stringResource(R.string.workspace_mount_remove),
                                    onClick = { removeMountTarget = mount },
                                    variant = IosCapsuleButtonVariant.Text,
                                    size = io.zer0.muse.ui.theme.MuseButtonSize.Compact,
                                    fillWidth = false,
                                )
                            }
                        }
                    }
                    MuseCapsuleButton(
                        text = stringResource(R.string.workspace_mount_add),
                        onClick = {
                            mountSheetOpen = false
                            runCatching { mountDirectoryLauncher.launch(null) }
                                .onFailure {
                                    MuseToast.show(
                                        localizedResources.getString(R.string.workspace_mount_failed, it.message),
                                    )
                                }
                        },
                        variant = IosCapsuleButtonVariant.Secondary,
                        size = io.zer0.muse.ui.theme.MuseButtonSize.Compact,
                        fillWidth = false,
                    )
                }
            },
            confirmText = stringResource(R.string.common_close),
            onConfirm = { mountSheetOpen = false },
            // 面板只需要一个出口：默认的 Cancel 与这颗 Close 是同义的并排按钮
            dismissText = null,
        )
    }

    createDialog?.let { type ->
        val titleRes = when (type) {
            CreateType.FILE -> R.string.workspace_new_file
            CreateType.FOLDER -> R.string.workspace_new_folder
        }
        WorkspaceEntryNameDialog(
            title = stringResource(titleRes),
            onDismiss = { createDialog = null },
            onSaved = {
                createDialog = null
                reload()
            },
            onSubmit = { name -> workspaceManager.createEntry(currentPath, name, type == CreateType.FOLDER) },
        ) { enabled ->
            Row(horizontalArrangement = Arrangement.spacedBy(MusePaddings.contentGap)) {
                QuickSwitchChip(
                    icon = MuseIcons.file,
                    label = stringResource(R.string.workspace_new_file),
                    selected = type == CreateType.FILE,
                    modifier = Modifier.weight(1f),
                    enabled = enabled,
                    onClick = { createDialog = CreateType.FILE },
                )
                QuickSwitchChip(
                    icon = MuseIcons.folderPlus,
                    label = stringResource(R.string.workspace_new_folder),
                    selected = type == CreateType.FOLDER,
                    modifier = Modifier.weight(1f),
                    enabled = enabled,
                    onClick = { createDialog = CreateType.FOLDER },
                )
            }
        }
    }
}

internal data class FileImportSummary(val imported: Int, val failed: Int, val firstFailure: String)

internal fun summarizeFileImports(results: List<WorkspaceManager.FileImportResult>): FileImportSummary {
    val failures = results.filterIsInstance<WorkspaceManager.FileImportResult.Error>()
    return FileImportSummary(results.size - failures.size, failures.size, failures.firstOrNull()?.message.orEmpty().take(120))
}

internal suspend fun readCurrentPreview(
    entry: WorkspaceManager.WorkspaceEntry,
    current: () -> WorkspaceManager.WorkspaceEntry?,
    read: suspend (String) -> WorkspaceManager.ReadResult,
): WorkspaceManager.ReadResult? {
    val result = try {
        read(entry.relativePath)
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        Logger.w("WorkspaceScreen", "读取预览失败", failure)
        WorkspaceManager.ReadResult.Error(failure.message.orEmpty())
    }
    currentCoroutineContext().ensureActive()
    return result.takeIf { entry === current() }
}

@Composable
internal fun rememberWorkspaceDirectory(
    path: String,
    revision: Int,
    load: suspend (String) -> WorkspaceManager.ListResult,
): State<WorkspaceManager.ListResult?> = key(path, revision) {
    // Results are owned by the request's state even if a provider finishes after cancellation.
    produceState<WorkspaceManager.ListResult?>(null) {
        value = load(path)
    }
}

@Composable
private fun WorkspaceEntryNameDialog(
    title: String,
    initialName: String = "",
    onDismiss: () -> Unit,
    onSaved: () -> Unit,
    onSubmit: suspend (String) -> WorkspaceManager.OpResult,
    options: (@Composable (Boolean) -> Unit)? = null,
) {
    val scope = rememberCoroutineScope()
    var text by rememberSaveable(initialName) { mutableStateOf(initialName) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val name = WorkspacePathParser.entryName(text)
    val invalid = text.isNotBlank() && name == null
    MuseDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        title = title,
        content = {
            Column(verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap)) {
                MuseTextField(
                    value = text,
                    onValueChange = {
                        text = it
                        error = null
                    },
                    label = { Text(stringResource(R.string.common_name)) },
                    supportingText = {
                        if (invalid) {
                            Text(stringResource(R.string.workspace_name_invalid))
                        } else {
                            error?.let { Text(it) }
                        }
                    },
                    isError = invalid || error != null,
                    enabled = !saving,
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                options?.invoke(!saving)
            }
        },
        confirmText = title,
        confirmEnabled = name != null && !saving,
        onConfirm = {
            if (name == null || saving) return@MuseDialog
            saving = true
            error = null
            scope.launch {
                try {
                    when (val result = onSubmit(name)) {
                        is WorkspaceManager.OpResult.Success -> onSaved()
                        is WorkspaceManager.OpResult.Error -> error = result.message
                    }
                } finally {
                    saving = false
                }
            }
        },
    )
}

// ── 内部辅助组件与函数 ──────────────────────────────────────────────────────

/**
 * 新建类型(文件 / 文件夹)。
 */
private enum class CreateType { FILE, FOLDER }

/**
 * 计算父目录的相对路径。根目录的父仍是空串。
 */
private fun parentPath(path: String): String {
    if (path.isEmpty()) return ""
    // 带挂载前缀时只在挂载内部退一级，到挂载根再退就回到默认工作区。
    val prefixEnd = path.indexOf(":/")
    if (prefixEnd >= 0) {
        val rest = path.substring(prefixEnd + 2)
        if (rest.isEmpty()) return ""
        val cut = rest.lastIndexOf('/')
        val prefix = path.substring(0, prefixEnd)
        return if (cut < 0) "$prefix:/" else "$prefix:/${rest.substring(0, cut)}"
    }
    val idx = path.lastIndexOf('/')
    return if (idx < 0) "" else path.substring(0, idx)
}

/**
 * 从授权 URI 里取一个可读的目录名。
 *
 * 目录 URI 的最后一段形如 `primary:DCIM/Camera`，取冒号后最末一级。
 */
private fun mountLabelFromUri(uri: android.net.Uri): String {
    val raw = uri.lastPathSegment?.substringAfterLast(':')?.trim().orEmpty()
    val name = raw.substringAfterLast('/').trim()
    return name.ifEmpty { "Mounted" }
}

/**
 * 由目录名生成一个合法且不重复的挂载标识。
 *
 * 标识只允许小写字母、数字、下划线与连字符，且以字母开头。
 */
private fun nextMountId(label: String, taken: Set<String>): String {
    val base = label.lowercase()
        .map { if (it in 'a'..'z' || it in '0'..'9') it else '_' }
        .joinToString("")
        .trim('_')
        .ifEmpty { "mount" }
    val normalized = if (base.first() in 'a'..'z') base else "m$base"
    val stem = normalized.take(24)
    if (stem !in taken) return stem
    var index = 1
    while (true) {
        val candidate = "${stem.take(20)}_$index"
        if (candidate !in taken) return candidate
        index++
    }
}

/**
 * 目录行的挂载提示：只在**用户自己挂进来的目录**上显示，默认工作区不加。
 *
 * 根目录里那些挂载入口的名字就是挂载标识（`album`、`downloads`），看不出它指向设备上
 * 哪个真实目录。删错位置的代价在挂载目录上最高（删的是原文件），所以这一行得把展示名
 * 递到眼前。默认工作区不标，避免整列条目多一个每行都一样的噪声。
 */
private fun mountHint(entry: WorkspaceManager.WorkspaceEntry): String =
    if (entry.mountSystem || entry.mountLabel.isBlank()) "" else entry.mountLabel

/**
 * 工作区条目行(目录 / 文件)。
 *
 * 点击进入子目录或查看文件内容;长按弹操作菜单。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun WorkspaceEntryRow(
    entry: WorkspaceManager.WorkspaceEntry,
    dateFormat: SimpleDateFormat,
    showFileTypeIcons: Boolean,
    selected: Boolean,
    selecting: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onOpenMenu: () -> Unit,
) {
    Surface(
        color = if (selected) MaterialTheme.colorScheme.surfaceContainerHighest else MaterialTheme.colorScheme.surface,
        modifier = Modifier
            .fillMaxWidth()
            .semantics { if (selecting) this.selected = selected }
            .combinedClickable(
                onLongClickLabel = stringResource(R.string.workspace_select_entry),
                onClick = onClick,
                onLongClick = onLongClick,
            ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = MuseIconSizes.touchTarget)
                .padding(start = MuseSpacing.md, end = MuseSpacing.xs, top = MuseSpacing.xs, bottom = MuseSpacing.xs),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (showFileTypeIcons || selecting) {
                val icon = when {
                    selected -> MuseIcons.check
                    entry.isDirectory -> MuseIcons.folder
                    else -> MuseIcons.fileText
                }
                val iconTint = if (entry.isDirectory) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                }
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = iconTint,
                    modifier = Modifier.size(MuseIconSizes.iconMedium),
                )
                Spacer(Modifier.size(MusePaddings.contentGap))
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = (if (entry.isDirectory) workspaceDirectoryLabelRes(entry.name)?.let { stringResource(it) } else null)
                        ?: entry.name,
                    style = MaterialTheme.typography.titleSmallStrong,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                val details = when {
                    entry.lastModified <= 0L -> if (entry.isDirectory) mountHint(entry) else formatSize(entry.size)
                    entry.isDirectory -> listOfNotNull(
                        dateFormat.format(Date(entry.lastModified)),
                        mountHint(entry).takeIf { it.isNotBlank() },
                    ).joinToString(" · ")
                    else -> "${formatSize(entry.size)} · ${dateFormat.format(Date(entry.lastModified))}"
                }
                if (details.isNotBlank()) {
                    Text(
                        details,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (!selecting) {
                MuseTactileButton(
                    icon = MuseIcons.moreVertical,
                    onClick = onOpenMenu,
                    contentDescription = stringResource(R.string.workspace_entry_more, entry.name),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/**
 * 长按菜单中的单个操作行。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MenuActionRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    onClick: () -> Unit,
    destructive: Boolean = false,
) {
    Surface(
        shape = MuseShapes.medium,
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(MusePaddings.contentGap),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (destructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.size(MuseIconSizes.iconMedium),
            )
            Spacer(Modifier.size(MusePaddings.contentGap))
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                color = if (destructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}

/**
 * 新建弹窗内的"文件/文件夹"快捷切换胶囊。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun QuickSwitchChip(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    selected: Boolean,
    modifier: Modifier,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        shape = MuseShapes.pill,
        color = if (selected) {
            MaterialTheme.colorScheme.primary.copy(alpha = 0.15f)
        } else {
            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)
        },
        modifier = modifier.combinedClickable(enabled = enabled, onClick = onClick),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = MusePaddings.contentGap),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(MuseIconSizes.iconSmall),
            )
            Spacer(Modifier.size(MusePaddings.tightGap))
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * 字节数格式化为人类可读字符串(B/KB/MB)。
 */
private fun formatSize(bytes: Long): String = FileSizeFormatter.format(bytes)

/**
 * 内置目录的展示名跟着界面语言走（02①）。
 *
 * 条目行、下钻选择器、顶栏标题共用这一份映射，避免同一个目录在三个地方三种叫法。
 * 未知目录返回 null 保持原名——不猜用户自己建的目录该叫什么。
 */
internal fun workspaceDirectoryLabelRes(name: String): Int? = when (name.lowercase()) {
    "tool_outputs" -> R.string.workspace_tool_outputs
    "attachments" -> R.string.workspace_attachments
    "download", "downloads" -> R.string.workspace_download
    "resume" -> R.string.workspace_resume
    else -> null
}

/**
 * 内置挂载的展示名跟着界面语言走。
 *
 * 原来 "工作区 / 工具输出" 是写死在挂载表里的中文，英文界面里同一个目录出现三个名字
 * （tool_outputs、工具输出、Workspace），用户会以为是三个地方。用户自己命名的挂载仍按原样显示。
 */
internal fun mountDisplayName(mount: io.zer0.muse.workspace.WorkspaceMount, mainLabel: String, toolOutputsLabel: String): String =
    when (mount.id) {
        io.zer0.muse.workspace.WorkspaceMount.MAIN_ID -> mainLabel
        io.zer0.muse.workspace.WorkspaceMountStore.TOOL_OUTPUTS_MOUNT_ID -> toolOutputsLabel
        else -> mount.label
    }
