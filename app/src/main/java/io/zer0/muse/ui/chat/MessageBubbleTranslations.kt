package io.zer0.muse.ui.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import io.zer0.muse.R
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSpacing

@Composable
internal fun MessageBubbleTranslations(
    translations: Map<String, String>,
    isTranslating: Boolean,
    isTranslationExpanded: Boolean?,
    sourceContent: String?,
    onToggleTranslationExpanded: () -> Unit,
) {
    val original = sourceContent?.takeIf(String::isNotBlank)
    if (translations.isEmpty() && !isTranslating && original == null) return

    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = MusePaddings.screen),
    ) {
        if (translations.isNotEmpty()) {
            val expanded = isTranslationExpanded ?: true
            Ui106TranslationSection(
                heading = stringResource(R.string.common_translate),
                expanded = expanded,
                onToggle = onToggleTranslationExpanded,
            ) {
                translations.forEach { (language, text) ->
                    Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
                        ChatWallpaperLabel(
                            text = language,
                            style = MaterialTheme.typography.labelMedium,
                        )
                        if (text.isBlank()) {
                            Ui106TranslationProgress()
                        } else {
                            SelectionContainer {
                                ChatWallpaperLabel(text = text, style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                    }
                }
            }
        } else if (isTranslating) {
            Ui106TranslationProgress()
        }

        if (original != null) {
            var showSource by remember(original) { mutableStateOf(false) }
            Ui106TranslationSection(
                heading = stringResource(R.string.chat_translation_original),
                expanded = showSource,
                onToggle = { showSource = !showSource },
            ) {
                SelectionContainer {
                    ChatWallpaperLabel(text = original, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }
}

@Composable
private fun Ui106TranslationSection(
    heading: String,
    expanded: Boolean,
    onToggle: () -> Unit,
    content: @Composable () -> Unit,
) {
    val toggleLabel = stringResource(
        if (expanded) R.string.ui106_conversation_collapse else R.string.ui106_conversation_expand,
    )
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = MuseIconSizes.touchTarget)
            .clickable(role = Role.Button, onClickLabel = toggleLabel, onClick = onToggle),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
    ) {
        Icon(
            imageVector = MuseIcons.languages,
            contentDescription = null,
            modifier = Modifier.size(MuseIconSizes.iconSmall),
            tint = chatWallpaperActionColor(),
        )
        ChatWallpaperLabel(
            text = heading,
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.weight(1f),
        )
        Icon(
            imageVector = if (expanded) MuseIcons.chevronUp else MuseIcons.chevronDown,
            contentDescription = null,
            modifier = Modifier.size(MuseIconSizes.iconSmall),
            tint = chatWallpaperActionColor(),
        )
    }
    AnimatedVisibility(
        visible = expanded,
        enter = MuseMotion.expandFadeEnter(),
        exit = MuseMotion.expandFadeExit(),
    ) {
        Column(
            modifier = Modifier.padding(bottom = MuseSpacing.sm),
            verticalArrangement = Arrangement.spacedBy(MuseSpacing.md),
        ) {
            content()
        }
    }
}

@Composable
private fun Ui106TranslationProgress() {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.smTight),
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
    ) {
        MuseSpinner(size = MusePaddings.itemGap, color = chatWallpaperActionColor())
        ChatWallpaperLabel(
            text = stringResource(R.string.chat_translate_in_progress),
            style = MaterialTheme.typography.labelSmall,
        )
    }
}
