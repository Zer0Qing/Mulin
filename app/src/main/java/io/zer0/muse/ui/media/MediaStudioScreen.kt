package io.zer0.muse.ui.media

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.media.MediaAssetStorage
import io.zer0.muse.data.media.MediaGenTaskEntity
import io.zer0.muse.data.media.MediaGenerationManager
import io.zer0.muse.data.media.StudioImageRequest
import io.zer0.muse.data.media.StudioVideoRequest
import io.zer0.muse.ui.common.form.MusePageTabs
import io.zer0.muse.ui.common.form.MusePropertyOptions
import io.zer0.muse.ui.common.form.MuseTextAction
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.navigation.MuseCompactTitleHeader
import io.zer0.muse.ui.common.navigation.MuseTopBarIconButton
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.common.surface.MusePageScaffold
import io.zer0.muse.ui.common.surface.museSafeTopInsetPadding
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSpacing
import java.io.File
import org.koin.compose.koinInject

/** Top-level tab inside [MediaStudioScreen]. */
enum class MediaStudioTab { IMAGE, VIDEO, GALLERY }

@Composable
fun MediaStudioScreen(
    onBack: () -> Unit,
    onOpenMediaSettings: () -> Unit = {},
    initialTab: MediaStudioTab = MediaStudioTab.IMAGE,
    manager: MediaGenerationManager = koinInject(),
    storage: MediaAssetStorage = koinInject(),
    settings: SettingsRepository = koinInject(),
    onOpenProviders: () -> Unit = onOpenMediaSettings,
) {
    var showingWorks by rememberSaveable { mutableStateOf(initialTab == MediaStudioTab.GALLERY) }
    var createVideo by rememberSaveable { mutableStateOf(initialTab == MediaStudioTab.VIDEO) }
    var showingQueue by rememberSaveable { mutableStateOf(false) }
    var newQueueEntry by rememberSaveable { mutableIntStateOf(0) }
    val focus = LocalFocusManager.current
    val selectedTab = when {
        showingQueue -> MediaStudioTab.GALLERY
        showingWorks -> MediaStudioTab.GALLERY
        createVideo -> MediaStudioTab.VIDEO
        else -> MediaStudioTab.IMAGE
    }
    val tabState = rememberSaveableStateHolder()
    val imageSubmission = remember { mutableStateOf(false) }
    val videoSubmission = remember { mutableStateOf(false) }
    val context = androidx.compose.ui.platform.LocalContext.current
    var imageDraft by rememberSaveable { mutableStateOf("") }
    var videoDraft by rememberSaveable { mutableStateOf("") }
    androidx.compose.runtime.LaunchedEffect(context) {
        val retained = setOf(imageDraft, videoDraft)
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { cleanReferenceDrafts(context, retained = retained) }
    }

    fun showCreate(video: Boolean) {
        focus.clearFocus()
        showingQueue = false
        createVideo = video
        showingWorks = false
    }

    // Cross-tab prefill state (e.g. from Gallery asset -> Video ref image, or reuse Image parameters)
    var videoPrefillRefUri by rememberSaveable { mutableStateOf<String?>(null) }
    var imagePrefillRequest by remember { mutableStateOf<StudioImageRequest?>(null) }
    var videoPrefillRequest by remember { mutableStateOf<StudioVideoRequest?>(null) }

    val tasks by remember(manager) { manager.observeActiveTasks() }.collectAsStateWithLifecycle(initialValue = emptyList())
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

    fun showNewQueueEntry(fromVideo: Boolean) {
        if (!showingWorks && createVideo == fromVideo) {
            newQueueEntry++
            showingQueue = true
        }
    }

    fun closeQueue() {
        focus.clearFocus()
        showingQueue = false
    }
    BackHandler(enabled = showingQueue) { closeQueue() }

    MusePageScaffold(
        topBar = {
            MuseCompactTitleHeader(
                modifier = Modifier.museSafeTopInsetPadding(),
                title = stringResource(if (showingQueue) R.string.ui106_media_queue else R.string.media_studio_title),
                onBack = { if (showingQueue) closeQueue() else onBack() },
                actions = {
                    if (!showingQueue && (showingWorks || activeCount == 0)) {
                        MuseTopBarIconButton(
                            icon = MuseIcons.history,
                            contentDescription = if (activeCount > 0) {
                                stringResource(R.string.media_studio_view_active, activeCount)
                            } else {
                                stringResource(R.string.ui106_media_queue)
                            },
                            onClick = {
                                focus.clearFocus()
                                showingQueue = true
                            },
                        )
                    }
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
            if (!showingQueue) {
                MusePageTabs(
                    tabs = tabLabels,
                    selectedIndex = if (showingWorks) 1 else 0,
                    onSelect = {
                        focus.clearFocus()
                        showingWorks = it == 1
                    },
                )
                if (!showingWorks) {
                    MusePropertyOptions(
                        title = stringResource(R.string.media_studio_tab_create),
                        options = listOf(
                            stringResource(R.string.media_studio_type_image),
                            stringResource(R.string.media_studio_filter_videos),
                        ),
                        selectedIndex = if (createVideo) 1 else 0,
                        onSelect = { showCreate(video = it == 1) },
                    )
                    if (activeCount > 0) {
                        MuseTextAction(
                            text = stringResource(R.string.media_studio_view_active, activeCount),
                            onClick = {
                                focus.clearFocus()
                                showingQueue = true
                            },
                        )
                    }
                }
            }
            tabState.SaveableStateProvider(selectedTab.name) {
                when (selectedTab) {
                    MediaStudioTab.IMAGE -> {
                        val defaults = imageDefaults
                        if (defaults == null) {
                            MuseSpinner()
                        } else {
                            MediaStudioImageTab(
                                providers = providers,
                                defaults = defaults,
                                activeProviderId = activeProviderId,
                                activeTasks = emptyList(),
                                prefillRequest = imagePrefillRequest,
                                onReferenceChanged = { imageDraft = it },
                                onConsumePrefill = { imagePrefillRequest = null },
                                submissionState = imageSubmission,
                                onOpenMediaSettings = onOpenProviders,
                                onSubmit = { req ->
                                    manager.submitImageTask(req)
                                },
                                onCancelTask = manager::cancelTask,
                                scope = scope,
                                onTaskQueued = { showNewQueueEntry(fromVideo = false) },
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
                                activeTasks = emptyList(),
                                prefillRefUri = videoPrefillRefUri,
                                onConsumePrefillRef = { videoPrefillRefUri = null },
                                prefillRequest = videoPrefillRequest,
                                onReferenceChanged = { videoDraft = it },
                                onConsumePrefill = { videoPrefillRequest = null },
                                submissionState = videoSubmission,
                                onOpenMediaSettings = onOpenProviders,
                                onSubmit = { req ->
                                    manager.submitVideoTask(req)
                                },
                                onCancelTask = manager::cancelTask,
                                scope = scope,
                                onTaskQueued = { showNewQueueEntry(fromVideo = true) },
                            )
                        }
                    }
                    MediaStudioTab.GALLERY -> {
                        MediaStudioGalleryTab(
                            tasks = tasks,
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
                            taskQueue = showingQueue,
                            onOpenTaskQueue = { showingQueue = true },
                            newQueueEntry = newQueueEntry,
                            // H69：创建页当前图像/视频草稿里的参考图属于在用文件，清缓存不得删除。
                            retainedDraftUris = setOf(imageDraft, videoDraft).filter { it.isNotBlank() }.toSet(),
                        )
                    }
                }
            }
        }
    }
}
