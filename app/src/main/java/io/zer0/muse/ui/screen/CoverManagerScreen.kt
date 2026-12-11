package io.zer0.muse.ui.screen

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import coil.compose.AsyncImage
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.cover.CoverItem
import io.zer0.muse.data.cover.CoverLibraryRepository
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseFloatingButton
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.navigation.MuseTopBar
import io.zer0.muse.ui.common.surface.MusePageScaffold
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.pill
import io.zer0.muse.ui.theme.semiLarge
import io.zer0.muse.util.launchSafely
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

/**
 * v1.0.53: 封面库管理页(封面工作流)。
 *
 * 功能:
 *  - 网格展示全部封面(3 列)
 *  - 点击选中(高亮边框),底部"使用此封面"回调 [onPick]
 *  - 长按删除(确认对话框)
 *  - FAB 从相册导入(SAF)
 *
 * @param onBack 返回回调
 * @param onPick 保存所选封面，返回需要显示的错误文案。
 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun CoverManagerScreen(onBack: () -> Unit, onPick: (suspend (CoverItem) -> Int?)? = null) {
    val repo: CoverLibraryRepository = koinInject()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val localizedResources = LocalResources.current
    var covers by remember { mutableStateOf<List<CoverItem>>(emptyList()) }
    var selectedId by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingDelete by remember { mutableStateOf<CoverItem?>(null) }
    var refreshTrigger by remember { mutableStateOf(0) }
    var importing by remember { mutableStateOf(false) }
    var applying by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(true) }
    var loadFailed by remember { mutableStateOf(false) }
    var pickError by rememberSaveable { mutableStateOf<Int?>(null) }
    var deleteFailed by remember { mutableStateOf(false) }
    val selected = covers.firstOrNull { it.id == selectedId }

    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri == null || importing || applying) return@rememberLauncherForActivityResult
        importing = true
        scope.launch {
            try {
                repo.importFromUri(uri)
                    .onSuccess {
                        if (onPick != null) {
                            selectedId = it.id
                            pickError = null
                        }
                        MuseToast.show(localizedResources.getString(R.string.cover_imported))
                        refreshTrigger++
                    }
                    .onError { _, _ -> MuseToast.show(localizedResources.getString(R.string.knowledge_cover_import_failed)) }
            } finally {
                importing = false
            }
        }
    }

    LaunchedEffect(refreshTrigger) {
        loading = true
        resultOf { repo.listCovers() }
            .onSuccess {
                covers = it
                loadFailed = false
            }
            .onError { _, error ->
                Logger.w("CoverManager", "Could not read the cover library", error)
                loadFailed = true
            }
        loading = false
    }

    MusePageScaffold(
        topBar = {
            MuseTopBar(
                title = stringResource(R.string.cover_library_title),
                onBack = onBack,
                actions = {
                    Text(
                        text = stringResource(R.string.cover_count, covers.size),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(end = MuseSpacing.sm),
                    )
                },
            )
        },
        bottomBar = {
            if (onPick != null && selected != null) {
                Surface(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        Modifier.navigationBarsPadding().padding(MusePaddings.screen),
                        verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
                    ) {
                        pickError?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
                        MuseCapsuleButton(
                            text = stringResource(R.string.cover_pick),
                            enabled = !applying && !deleting && !importing,
                            loading = applying,
                            onClick = {
                                if (!applying) {
                                    applying = true
                                    pickError = null
                                    scope.launch {
                                        try {
                                            pickError = onPick(selected)
                                        } finally {
                                            applying = false
                                        }
                                    }
                                }
                            },
                        )
                    }
                }
            }
        },
        floatingActionButton = {
            if (!importing && !applying && !deleting && (covers.isNotEmpty() || loading || loadFailed)) MuseFloatingButton(
                icon = MuseIcons.plus,
                onClick = {
                    importLauncher.launchSafely(arrayOf("image/*"), context)
                },
                contentDescription = stringResource(R.string.cover_import),
            )
        },
    ) { paddingValues ->
        if (loadFailed) {
            Box(Modifier.fillMaxSize().padding(paddingValues), contentAlignment = Alignment.Center) {
                io.zer0.muse.ui.common.state.MuseErrorStateBox(
                    message = stringResource(R.string.common_load_failed),
                    onRetry = { refreshTrigger++ },
                )
            }
        } else if (covers.isEmpty() && (loading || importing)) {
            Box(Modifier.fillMaxSize().padding(paddingValues), contentAlignment = Alignment.Center) {
                io.zer0.muse.ui.common.state.MuseLoadingState()
            }
        } else if (covers.isEmpty()) {
            // 空态
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(paddingValues)
                    .padding(MusePaddings.emptyStateGap),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Icon(
                    imageVector = MuseIcons.image,
                    contentDescription = null,
                    modifier = Modifier.size(MuseIconSizes.iconEmpty),
                    tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.4f),
                )
                Spacer(Modifier.height(MuseSpacing.lg))
                Text(
                    text = stringResource(R.string.cover_empty_title),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                )
                Spacer(Modifier.height(MuseSpacing.lg))
                MuseCapsuleButton(
                    text = stringResource(R.string.cover_import),
                    onClick = {
                        importLauncher.launchSafely(arrayOf("image/*"), context)
                    },
                    variant = IosCapsuleButtonVariant.Text,
                    fillWidth = false,
                )
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(MusePaddings.maxInlineWidth),
                modifier = Modifier
                    .fillMaxSize()
                    .padding(paddingValues)
                    .padding(horizontal = MusePaddings.screen),
                contentPadding = PaddingValues(vertical = MuseSpacing.md),
                horizontalArrangement = Arrangement.spacedBy(MuseSpacing.mdTight),
                verticalArrangement = Arrangement.spacedBy(MuseSpacing.mdTight),
            ) {
                items(covers, key = { it.id }) { cover ->
                    CoverGridItem(
                        cover = cover,
                        repo = repo,
                        isSelected = cover.id == selectedId,
                        onClick = {
                            if (onPick != null && !applying && !deleting) {
                                selectedId = cover.id
                                pickError = null
                            }
                        },
                        onLongClick = {
                            if (!applying && !deleting) {
                                deleteFailed = false
                                pendingDelete = cover
                            }
                        },
                    )
                }
                item {
                    Spacer(Modifier.height(MusePaddings.previewThumb))
                }
            }
        }
    }

    pendingDelete?.let { item ->
        val dismiss = { if (!deleting) pendingDelete = null }
        MuseDialog(
            onDismissRequest = dismiss,
            title = stringResource(R.string.cover_delete_confirm),
            content = {
                Column(verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap)) {
                    Text(stringResource(R.string.knowledge_cover_delete_detail))
                    if (deleteFailed) Text(stringResource(R.string.kb_manage_delete_failed), color = MaterialTheme.colorScheme.error)
                }
            },
            confirmText = stringResource(if (deleting) R.string.knowledge_folder_deleting else R.string.common_delete),
            confirmEnabled = !deleting,
            onConfirm = {
                if (!deleting) {
                    deleting = true
                    scope.launch {
                        try {
                            val deleted = resultOf { repo.deleteCover(item.id) }
                                .onError { _, error -> Logger.w("CoverManager", "Could not delete a cover", error) }
                                .getOrNull() == true
                            if (deleted) {
                                if (item.id == selectedId) selectedId = null
                                pendingDelete = null
                                refreshTrigger++
                            } else {
                                deleteFailed = true
                            }
                        } finally {
                            deleting = false
                        }
                    }
                }
            },
            dismissText = if (deleting) null else stringResource(R.string.common_cancel),
            onDismiss = dismiss,
            destructive = true,
        )
    }
}

/**
 * 封面网格项 — 16:5 横幅裁切 + 选中高亮边框 + 删除角标。
 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun CoverGridItem(
    cover: CoverItem,
    repo: CoverLibraryRepository,
    isSelected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MuseShapes.semiLarge)
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f))
            .then(
                if (isSelected) {
                    Modifier.border(
                        width = MuseBorderWidth.thick,
                        color = MaterialTheme.colorScheme.primary,
                        shape = MuseShapes.semiLarge,
                    )
                } else {
                    Modifier
                },
            )
            .combinedClickable(
                role = Role.Button,
                onClick = onClick,
                onLongClick = onLongClick,
            )
            .semantics { selected = isSelected },
    ) {
        AsyncImage(
            model = repo.getCoverFile(cover),
            contentDescription = cover.fileName,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 5f),
        )
        if (isSelected) {
            Icon(
                imageVector = MuseIcons.trash,
                contentDescription = stringResource(R.string.cover_delete),
                tint = MaterialTheme.colorScheme.onPrimary,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(MuseSpacing.smTight)
                    .clip(MuseShapes.pill)
                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.85f))
                    .clickable { onLongClick() }
                    .padding(MuseSpacing.xs)
                    .size(MuseIconSizes.iconSmall),
            )
        }
    }
}
