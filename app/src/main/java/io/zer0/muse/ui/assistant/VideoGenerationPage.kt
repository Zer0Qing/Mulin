package io.zer0.muse.ui.assistant

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import io.zer0.ai.video.VideoGenerationService
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.ui.media.MediaStudioScreen
import io.zer0.muse.ui.media.MediaStudioTab
import io.zer0.muse.ui.settings.SettingsMediaGenPage
import org.koin.compose.koinInject

/**
 * 创作工坊视频入口壳：保留兼容函数签名并委托给统一 [io.zer0.muse.ui.media.MediaStudioScreen]。
 */
@Composable
fun VideoGenerationPage(
    onBack: () -> Unit,
    @Suppress("UNUSED_PARAMETER") videoService: VideoGenerationService = koinInject(),
    settingsRepo: SettingsRepository = koinInject(),
) {
    var showingSettings by rememberSaveable { mutableStateOf(false) }
    val studioState = rememberSaveableStateHolder()
    BackHandler(enabled = showingSettings) { showingSettings = false }
    if (showingSettings) {
        SettingsMediaGenPage(onBack = { showingSettings = false })
    } else {
        studioState.SaveableStateProvider(MediaStudioTab.VIDEO.name) {
            MediaStudioScreen(
                onBack = onBack,
                onOpenMediaSettings = { showingSettings = true },
                initialTab = MediaStudioTab.VIDEO,
                settings = settingsRepo,
            )
        }
    }
}
