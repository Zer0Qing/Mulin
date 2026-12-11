@file:Suppress("FunctionNaming")

package io.zer0.muse.ui.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.zer0.muse.R
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.theme.MuseElevation
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes

@Composable
internal fun MessageBubbleTranslations(
    translations: Map<String, String>,
    isTranslating: Boolean,
    isTranslationExpanded: Boolean?,
    sourceContent: String?,
    onToggleTranslationExpanded: () -> Unit,
) {
    // v2.4.6: 译文可展开块 — 与 MOOD/思考同款样式,挂在消息下方。
    // 语言名 → 译文;空串值表示该语言正在翻译中。
    if (translations.isNotEmpty()) {
        val expanded = isTranslationExpanded ?: true
        Surface(
            color = MaterialTheme.colorScheme.secondary.copy(alpha = 0.08f),
            shape = MuseShapes.medium,
            tonalElevation = MuseElevation.none,
            modifier = Modifier
                .padding(horizontal = MusePaddings.screen)
                .widthIn(max = 360.dp)
                .padding(top = 6.dp),
        ) {
            Column(modifier = Modifier.padding(MusePaddings.bubbleInner)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onToggleTranslationExpanded() }
                        .padding(vertical = MusePaddings.tinyGap),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.common_translate),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.secondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Icon(
                        imageVector = if (expanded) MuseIcons.chevronUp else MuseIcons.chevronDown,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.secondary,
                        modifier = Modifier.size(MuseIconSizes.iconTiny),
                    )
                }
                if (expanded) {
                    translations.forEach { (lang, text) ->
                        Spacer(Modifier.height(MusePaddings.tinyGap))
                        Text(
                            text = lang,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (text.isBlank()) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier.padding(top = 2.dp),
                            ) {
                                MuseSpinner(size = MusePaddings.itemGap, color = MaterialTheme.colorScheme.secondary)
                                Text(
                                    stringResource(R.string.chat_translate_in_progress),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        } else {
                            SelectionContainer {
                                Text(
                                    text = text,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(top = 2.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    // P5-F: 翻译中指示(未命中 translations 的兼容路径;新逻辑在译文块内表现)
    if (isTranslating && translations.isEmpty()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.padding(top = MusePaddings.tinyGap),
        ) {
            MuseSpinner(
                size = MusePaddings.itemGap,
                color = MaterialTheme.colorScheme.secondary,
            )
            Text(
                stringResource(R.string.chat_translate_in_progress),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }

    if (sourceContent != null && sourceContent.isNotBlank()) {
        var showSource by remember { mutableStateOf(false) }
        Column(modifier = Modifier.padding(top = MusePaddings.tinyGap)) {
            MuseCapsuleButton(
                text = stringResource(R.string.chat_translation_original),
                trailingIcon = if (showSource) MuseIcons.chevronUp else MuseIcons.chevronDown,
                onClick = { showSource = !showSource },
                fillWidth = false,
                variant = IosCapsuleButtonVariant.Text,
            )
            AnimatedVisibility(
                visible = showSource,
                enter = MuseMotion.expandFadeEnter(),
                exit = MuseMotion.expandFadeExit(),
            ) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                    shape = MuseShapes.medium,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = sourceContent,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(MusePaddings.itemGap),
                    )
                }
            }
        }
    }
}
