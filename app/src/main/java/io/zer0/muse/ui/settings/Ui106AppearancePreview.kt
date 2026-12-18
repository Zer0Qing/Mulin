package io.zer0.muse.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.muse.R
import io.zer0.muse.data.ChatPreferences
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.theme.BubbleSkinLibrary
import io.zer0.muse.ui.theme.BubbleSkinStore
import io.zer0.muse.ui.theme.LocalIsDarkTheme
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseBubbleStyles
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.PluginSkinSource
import io.zer0.muse.ui.theme.scaledBy
import org.koin.compose.koinInject

@Composable
internal fun Ui106AppearancePreview(settings: SettingsRepository) {
    CardGroup(title = { Text(stringResource(R.string.ui106_looks_chat_preview)) }) {
        content(key = "ui106_looks_preview") { Ui106LiveAppearanceSample(settings, modifier = Modifier.themePreviewFeedback()) }
    }
}

@Composable
internal fun Ui106LiveAppearanceSample(
    settings: SettingsRepository,
    typographyScale: Float = 1f,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val source: PluginSkinSource = koinInject()
    val skinStore = remember(context, source) { BubbleSkinStore(context, source) }
    val library by skinStore.libraryFlow.collectAsStateWithLifecycle(BubbleSkinLibrary())
    val prefs by settings.chatPreferencesFlow.collectAsStateWithLifecycle(null)
    val wallpaper by settings.chatBackgroundFlow.collectAsStateWithLifecycle(null)
    val darkWallpaper by settings.chatBackgroundDarkFlow.collectAsStateWithLifecycle(null)
    val gradient by settings.chatGradientFlow.collectAsStateWithLifecycle(null)
    val dark = LocalIsDarkTheme.current
    val visibleWallpaper = darkWallpaper?.takeIf { dark && it.isNotBlank() } ?: wallpaper?.takeIf(String::isNotBlank)
    CompositionLocalProvider(
        LocalBubblePreviewEnvironment provides BubblePreviewEnvironment(library.selectedSkin, visibleWallpaper, gradient),
    ) {
        if (typographyScale == 1f) {
            BubblePreviewPanel(prefs ?: ChatPreferences(), modifier = modifier)
        } else {
            MaterialTheme(typography = MaterialTheme.typography.scaledBy(typographyScale)) {
                BubblePreviewPanel(prefs ?: ChatPreferences(), modifier = modifier)
            }
        }
    }
}

@Composable
internal fun Ui106BubbleShapeSample(radius: Float, bubbleless: Boolean) {
    val colors = MaterialTheme.colorScheme
    Column(
        modifier = Modifier.width(MusePaddings.touchTarget),
        verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
    ) {
        Box(
            Modifier
                .align(Alignment.End)
                .fillMaxWidth(0.72f)
                .height(MuseSpacing.sm)
                .background(MuseBubbleStyles.userSurfaceColor(), MuseBubbleStyles.userBubbleShape(radius)),
        )
        if (bubbleless) {
            Box(
                Modifier
                    .fillMaxWidth(0.62f)
                    .height(MuseBorderWidth.thin)
                    .background(colors.onSurfaceVariant),
            )
        } else {
            Box(
                Modifier
                    .fillMaxWidth(0.8f)
                    .height(MuseSpacing.sm)
                    .background(colors.surfaceContainerHighest, MuseBubbleStyles.assistantBubbleShape(radius)),
            )
        }
    }
}
