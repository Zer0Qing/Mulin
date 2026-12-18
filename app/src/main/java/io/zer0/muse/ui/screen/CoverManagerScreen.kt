package io.zer0.muse.ui.screen

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.cover.CoverItem
import io.zer0.muse.data.cover.CoverLibraryRepository
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.navigation.MuseTopBar
import io.zer0.muse.ui.common.navigation.MuseTopBarIconButton
import io.zer0.muse.ui.common.state.MuseEmptyState
import io.zer0.muse.ui.common.state.MuseErrorStateBox
import io.zer0.muse.ui.common.state.MuseLoadingState
import io.zer0.muse.ui.common.surface.MusePageScaffold
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.util.launchSafely
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

@Composable
fun CoverManagerScreen(onBack: () -> Unit, onPick: (suspend (CoverItem) -> Int?)? = null) {
    Ui106ReaderCoverManager(onBack = onBack, onPick = onPick)
}

@Composable
internal fun Ui106ReaderCoverManager(
    onBack: () -> Unit,
    onPick: (suspend (CoverItem) -> Int?)?,
    currentFileName: String? = null,
) {
    val repo: CoverLibraryRepository = koinInject()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val localizedResources = LocalResources.current
    var covers by remember { mutableStateOf<List<CoverItem>>(emptyList()) }
    var selectedId by rememberSaveable { mutableStateOf<String?>(null) }
    var previewId by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingDelete by remember { mutableStateOf<CoverItem?>(null) }
    var refreshTrigger by remember { mutableStateOf(0) }
    var importing by remember { mutableStateOf(false) }
    var applying by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(true) }
    var loadFailed by remember { mutableStateOf(false) }
    var pickError by rememberSaveable { mutableStateOf<Int?>(null) }
    var deleteFailed by remember { mutableStateOf(false) }
    var favoritesOnly by rememberSaveable { mutableStateOf(false) }
    var savingFavorite by remember { mutableStateOf(false) }
    val version by repo.changeVersion.collectAsStateWithLifecycle()
    val visible = if (favoritesOnly) covers.filter { it.favorite } else covers
    val selected = visible.firstOrNull { it.id == selectedId }

    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri == null || importing || applying || deleting) return@rememberLauncherForActivityResult
        importing = true
        scope.launch {
            try {
                repo.importFromUri(uri)
                    .onSuccess {
                        favoritesOnly = false
                        if (onPick != null) {
                            selectedId = it.id
                            pickError = null
                        }
                        MuseToast.show(localizedResources.getString(R.string.cover_imported))
                    }
                    .onError { _, _ -> MuseToast.show(localizedResources.getString(R.string.knowledge_cover_import_failed)) }
            } finally {
                importing = false
            }
        }
    }

    LaunchedEffect(refreshTrigger, version) {
        loading = true
        loadFailed = false
        resultOf { repo.listCovers() }
            .onSuccess {
                covers = it
            }
            .onError { _, error ->
                Logger.w("CoverManager", "Could not read the cover library", error)
                loadFailed = true
            }
        loading = false
    }

    val busy = importing || applying || deleting || savingFavorite
    val toggleFavorite: (CoverItem) -> Unit = { item ->
        if (!savingFavorite) {
            savingFavorite = true
            val generation = ProcessWriteGate.generation
            scope.launch {
                try {
                    val saved = resultOf { repo.setFavorite(item.id, !item.favorite, generation) }
                        .onError { _, error -> Logger.w("CoverManager", "Could not save a cover favorite", error) }
                        .getOrNull() == true
                    if (!saved) {
                        MuseToast.show(localizedResources.getString(R.string.common_save_failed))
                    } else if (favoritesOnly && item.favorite) {
                        if (selectedId == item.id) selectedId = null
                        if (previewId == item.id) previewId = null
                    }
                } finally {
                    savingFavorite = false
                }
            }
        }
    }
    val openImport: () -> Unit = { importLauncher.launchSafely(arrayOf("image/*"), context) }
    val requestDelete: (CoverItem) -> Unit = {
        deleteFailed = false
        pendingDelete = it
    }
    // Keep the picker mounted until the save callback can show its result.
    BackHandler(enabled = applying) {}
    MusePageScaffold(
        topBar = {
            MuseTopBar(
                title = stringResource(if (onPick == null) R.string.cover_library_title else R.string.knowledge_cover_choose),
                onBack = onBack,
                backEnabled = !applying,
                actions = {
                    if (covers.isNotEmpty() || loading || loadFailed || importing) {
                        MuseTopBarIconButton(
                            icon = MuseIcons.plus,
                            contentDescription = stringResource(R.string.cover_import),
                            enabled = !busy,
                            onClick = openImport,
                        )
                    }
                },
            )
        },
        bottomBar = {
            if (onPick != null && selected != null) {
                Surface(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        Modifier.navigationBarsPadding().padding(horizontal = MusePaddings.screen, vertical = MuseSpacing.sm),
                        verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                    ) {
                        Text(
                            selected.fileName,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        pickError?.let {
                            Text(
                                stringResource(it),
                                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                                color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        MuseCapsuleButton(
                            text = stringResource(R.string.cover_pick),
                            modifier = Modifier.align(Alignment.End),
                            fillWidth = false,
                            enabled = !busy && !loadFailed && !loading,
                            loading = applying,
                            labelMaxLines = 2,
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
    ) { paddingValues ->
        val page = Modifier.fillMaxSize().padding(paddingValues)
            .then(if (onPick == null || selected == null) Modifier.navigationBarsPadding() else Modifier)
        when {
            loadFailed -> MuseErrorStateBox(
                message = stringResource(R.string.common_load_failed),
                onRetry = { refreshTrigger++ },
                modifier = page.padding(MusePaddings.screen),
            )
            covers.isEmpty() && (loading || importing) -> Box(page, contentAlignment = Alignment.Center) {
                MuseLoadingState()
            }
            covers.isEmpty() -> Box(page, contentAlignment = Alignment.Center) {
                MuseEmptyState(
                    icon = MuseIcons.image,
                    title = stringResource(R.string.cover_empty_title),
                    actionText = stringResource(R.string.cover_import),
                    onAction = openImport,
                )
            }
            else -> LazyVerticalGrid(
                columns = GridCells.Adaptive(MusePaddings.maxInlineWidth),
                modifier = page,
                contentPadding = PaddingValues(horizontal = MusePaddings.screen, vertical = MuseSpacing.md),
                horizontalArrangement = Arrangement.spacedBy(MuseSpacing.mdTight),
                verticalArrangement = Arrangement.spacedBy(MuseSpacing.mdTight),
            ) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
                        Text(
                            stringResource(R.string.cover_count, visible.size),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        TextButton(
                            enabled = !busy,
                            onClick = {
                                favoritesOnly = !favoritesOnly
                                if (favoritesOnly && selected?.favorite != true) selectedId = null
                            },
                        ) {
                            Text(stringResource(if (favoritesOnly) R.string.ui107_library_all_covers else R.string.ui107_library_cover_favorites))
                        }
                        if (visible.isEmpty()) Text(stringResource(R.string.ui107_library_no_favorites))
                        if (importing || loading || savingFavorite) LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                }
                items(visible, key = { it.id }) { cover ->
                    Column {
                        Ui106ReaderCoverTile(
                            cover = cover,
                            repo = repo,
                            isSelected = if (onPick != null) cover.id == selectedId else null,
                            isCurrent = cover.fileName == currentFileName,
                            enabled = !busy,
                            onClick = {
                                if (onPick == null) {
                                    previewId = cover.id
                                } else {
                                    selectedId = cover.id
                                    pickError = null
                                }
                            },
                            onPreview = { previewId = cover.id },
                            onDelete = { requestDelete(cover) },
                        )
                        TextButton(enabled = !busy && !loading, onClick = { toggleFavorite(cover) }) {
                            Text(stringResource(
                                if (cover.favorite) R.string.ui107_library_unfavorite_cover else R.string.ui107_library_favorite_cover,
                            ))
                        }
                    }
                }
            }
        }
    }

    covers.firstOrNull { it.id == previewId }?.let { item ->
        MuseDialog(
            onDismissRequest = { previewId = null },
            title = item.fileName,
            content = { Ui106ReaderCoverPreview(item, repo) },
            confirmText = stringResource(R.string.common_close),
            onConfirm = { previewId = null },
            dismissText = null,
        )
    }

    pendingDelete?.let { item ->
        val dismiss = { if (!deleting) pendingDelete = null }
        MuseDialog(
            onDismissRequest = dismiss,
            title = stringResource(R.string.cover_delete_confirm),
            content = {
                Column(verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap)) {
                    Text(item.fileName, style = MaterialTheme.typography.bodyMedium)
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
