package io.zer0.muse.ui.media

import android.net.Uri
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.io.File
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.media.MediaAssetStorage
import io.zer0.muse.data.media.MediaGenTaskEntity
import io.zer0.muse.data.media.MediaGenerationManager
import io.zer0.muse.data.media.StudioImageRequest
import io.zer0.muse.data.media.StudioVideoRequest
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.common.form.MuseChip
import io.zer0.muse.ui.common.form.MusePageTabs
import io.zer0.muse.ui.common.form.MuseTextAction
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.navigation.MuseCompactTitleHeader
import io.zer0.muse.ui.common.navigation.MuseTopBarIconButton
import io.zer0.muse.ui.common.surface.MusePageScaffold
import io.zer0.muse.ui.common.surface.museSafeTopInsetPadding
import io.zer0.muse.ui.theme.MuseAnimation
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSpacing
import org.koin.compose.koinInject

/** Top-level tab inside [MediaStudioScreen]. */
enum class MediaStudioTab { IMAGE, VIDEO, GALLERY }

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MediaStudioScreen(
    onBack: () -> Unit,
    onOpenMediaSettings: () -> Unit = {},
    initialTab: MediaStudioTab = MediaStudioTab.IMAGE,
    manager: MediaGenerationManager = koinInject(),
    storage: MediaAssetStorage = koinInject(),
    settings: SettingsRepository = koinInject(),
) {
    var showingWorks by rememberSaveable { mutableStateOf(initialTab == MediaStudioTab.GALLERY) }
    var createVideo by rememberSaveable { mutableStateOf(initialTab == MediaStudioTab.VIDEO) }
    val selectedTab = when {
        showingWorks -> MediaStudioTab.GALLERY
        createVideo -> MediaStudioTab.VIDEO
        else -> MediaStudioTab.IMAGE
    }
    val tabState = rememberSaveableStateHolder()

    fun showCreate(video: Boolean) {
        createVideo = video
        showingWorks = false
    }

    // Cross-tab prefill state (e.g. from Gallery asset -> Video ref image, or reuse Image parameters)
    var videoPrefillRefUri by rememberSaveable { mutableStateOf<String?>(null) }
    var imagePrefillRequest by remember { mutableStateOf<StudioImageRequest?>(null) }
    var videoPrefillRequest by remember { mutableStateOf<StudioVideoRequest?>(null) }

    val tasks by manager.observeTasks().collectAsStateWithLifecycle(initialValue = emptyList())
    val assets by manager.observeAssets().collectAsStateWithLifecycle(initialValue = emptyList())
    val providers by settings.providersFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val providerNames = remember(providers) { providers.associate { it.id to it.displayName } }
    val activeProviderId by settings.activeProviderIdFlow.collectAsStateWithLifecycle(initialValue = null)
    val imageDefaults by settings.imageGenConfigFlow.collectAsStateWithLifecycle(initialValue = null)
    val videoDefaults by settings.videoGenConfigFlow.collectAsStateWithLifecycle(initialValue = null)
    val scope = rememberCoroutineScope()

    val activeCount = tasks.count {
        it.status == MediaGenTaskEntity.STATUS_RUNNING || it.status == MediaGenTaskEntity.STATUS_QUEUED
    }
    val tabLabels = listOf(
        stringResource(R.string.media_studio_tab_create),
        stringResource(R.string.media_studio_tab_works),
    )

    MusePageScaffold(
        topBar = {
            MuseCompactTitleHeader(
                modifier = Modifier.museSafeTopInsetPadding(),
                title = stringResource(R.string.media_studio_title),
                onBack = onBack,
                actions = {
                    MuseTopBarIconButton(
                        icon = MuseIcons.sliders,
                        contentDescription = stringResource(R.string.media_studio_settings_cd),
                        onClick = onOpenMediaSettings,
                        solid = true,
                    )
                },
            )
        },
        containerColor = MaterialTheme.colorScheme.background,
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = MusePaddings.screen),
            verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
        ) {
            MusePageTabs(
                tabs = tabLabels,
                selectedIndex = if (showingWorks) 1 else 0,
                onSelect = { showingWorks = it == 1 },
            )
            if (!showingWorks) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                    verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                ) {
                    MuseChip(
                        selected = !createVideo,
                        onClick = { showCreate(video = false) },
                        label = stringResource(R.string.media_studio_type_image),
                    )
                    MuseChip(
                        selected = createVideo,
                        onClick = { showCreate(video = true) },
                        label = stringResource(R.string.media_studio_filter_videos),
                    )
                }
                if (activeCount > 0) {
                    MuseTextAction(
                        text = stringResource(R.string.media_studio_view_active, activeCount),
                        onClick = { showingWorks = true },
                    )
                }
            }
            Crossfade(
                targetState = selectedTab,
                animationSpec = MuseMotion.tween(MuseAnimation.FAST_NORMAL_MS),
                label = "studio-page",
            ) { page ->
                tabState.SaveableStateProvider(page.name) {
                    when (page) {
                        MediaStudioTab.IMAGE -> {
                            val defaults = imageDefaults
                            if (defaults == null) {
                                MuseSpinner()
                            } else {
                                MediaStudioImageTab(
                                    providers = providers,
                                    defaults = defaults,
                                    activeProviderId = activeProviderId,
                                    activeTasks = tasks.filter {
                                        it.kind == MediaGenTaskEntity.KIND_IMAGE &&
                                            (it.status == MediaGenTaskEntity.STATUS_RUNNING || it.status == MediaGenTaskEntity.STATUS_QUEUED)
                                    },
                                    prefillRequest = imagePrefillRequest,
                                    onConsumePrefill = { imagePrefillRequest = null },
                                    onOpenMediaSettings = onOpenMediaSettings,
                                    onSubmit = { req ->
                                        manager.submitImageTask(req)
                                    },
                                    onCancelTask = manager::cancelTask,
                                    scope = scope,
                                )
                            }
                        }
                        MediaStudioTab.VIDEO -> {
                            val defaults = videoDefaults
                            if (defaults == null) {
                                MuseSpinner()
                            } else {
                                MediaStudioVideoTab(
                                    providers = providers,
                                    defaults = defaults,
                                    activeTasks = tasks.filter {
                                        it.kind == MediaGenTaskEntity.KIND_VIDEO &&
                                            (it.status == MediaGenTaskEntity.STATUS_RUNNING || it.status == MediaGenTaskEntity.STATUS_QUEUED)
                                    },
                                    prefillRefUri = videoPrefillRefUri,
                                    onConsumePrefillRef = { videoPrefillRefUri = null },
                                    prefillRequest = videoPrefillRequest,
                                    onConsumePrefill = { videoPrefillRequest = null },
                                    onOpenMediaSettings = onOpenMediaSettings,
                                    onSubmit = { req ->
                                        manager.submitVideoTask(req)
                                    },
                                    onCancelTask = manager::cancelTask,
                                    scope = scope,
                                )
                            }
                        }
                        MediaStudioTab.GALLERY -> {
                            MediaStudioGalleryTab(
                                tasks = tasks,
                                assets = assets,
                                storage = storage,
                                manager = manager,
                                scope = scope,
                                onGoCreateImage = { showCreate(video = false) },
                                onGoCreateVideo = { showCreate(video = true) },
                                onReuseImageParams = { req ->
                                    imagePrefillRequest = req
                                    showCreate(video = false)
                                },
                                onReuseVideoParams = { request ->
                                    videoPrefillRequest = request
                                    showCreate(video = true)
                                },
                                onUseImageForVideo = { localPath ->
                                    videoPrefillRefUri = Uri.fromFile(File(localPath)).toString()
                                    showCreate(video = true)
                                },
                                providerNames = providerNames,
                            )
                        }
                    }
                }
            }
        }
    }
}
