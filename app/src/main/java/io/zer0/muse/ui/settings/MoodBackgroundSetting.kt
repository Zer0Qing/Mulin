package io.zer0.muse.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.muse.R
import io.zer0.muse.data.ChatGradient
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.ui.chat.SmartImage
import io.zer0.muse.ui.common.chat.LocalMoodCardHasCustomBackdrop
import io.zer0.muse.ui.common.chat.MuseMoodCard
import io.zer0.muse.ui.common.chat.MuseThinkingPanel
import io.zer0.muse.ui.common.surface.CardGroupScope
import io.zer0.muse.ui.common.surface.switchItem
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.brush
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

@Composable
// The card group rebuilds its rows when the persisted or pending value changes.
@Suppress("NOTHING_TO_INLINE")
internal inline fun CardGroupScope.moodBackgroundItem(
    settings: SettingsRepository,
    scope: CoroutineScope,
    wallpaper: String?,
    gradient: ChatGradient?,
    loadedValue: Boolean? = null,
) {
    val persisted = loadedValue ?: remember(settings) {
        settings.chatPreferencesFlow.map { it.translucentMoodBackground }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = null).value
    var pending by remember { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(persisted, pending) {
        if (pending == persisted) pending = null
    }
    val checked = pending ?: persisted ?: false
    val saveFailure = stringResource(R.string.settings_appearance_save_failed)
    switchItem(
        key = "mood_background",
        modifier = Modifier.settingsSearchTarget(SettingsSearchFocus.MoodBackground, ready = persisted != null),
        title = stringResource(R.string.settings_chat_mood_background),
        checked = checked,
        enabled = persisted != null && pending == null,
        titleMaxLines = SETTINGS_DIRECTORY_TITLE_LINES,
        onCheckedChange = { selected ->
            pending = selected
            var saved = false
            persistAppearanceChoice(scope, saveFailure, onSettled = {
                if (!saved) pending = null
            }) {
                settings.updateChatPreferences { it.copy(translucentMoodBackground = selected) }
                saved = true
            }
        },
    )
    continuation(key = "mood_background_preview") {
        Column {
            Ui106SearchModelFootnote(stringResource(R.string.settings141_chat_mood_style))
            MoodBackgroundPreview(wallpaper, gradient, checked)
        }
    }
}

@Composable
private fun MoodBackgroundPreview(wallpaper: String?, gradient: ChatGradient?, translucent: Boolean) {
    var moodExpanded by rememberSaveable { mutableStateOf(false) }
    var reasoningExpanded by rememberSaveable { mutableStateOf(false) }
    Box(
        Modifier.fillMaxWidth().padding(MusePaddings.cardInner)
            .clip(MuseShapes.medium)
            .background(MaterialTheme.colorScheme.background),
    ) {
        if (wallpaper != null) {
            SmartImage(model = wallpaper, modifier = Modifier.matchParentSize(), contentScale = ContentScale.Crop)
        } else if (gradient != null) {
            Box(Modifier.matchParentSize().background(gradient.brush()))
        }
        CompositionLocalProvider(LocalMoodCardHasCustomBackdrop provides (wallpaper != null || gradient != null)) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(MusePaddings.cardInner),
                verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
            ) {
                MuseMoodCard(
                    mood = stringResource(R.string.settings_chat_mood_background_sample),
                    expanded = moodExpanded,
                    onToggle = { moodExpanded = !moodExpanded },
                    translucentBackground = translucent,
                )
                MuseThinkingPanel(
                    reasoning = stringResource(R.string.settings_chat_reasoning_background_sample),
                    expanded = reasoningExpanded,
                    onToggle = { reasoningExpanded = !reasoningExpanded },
                    translucentBackground = translucent,
                )
            }
        }
    }
}
