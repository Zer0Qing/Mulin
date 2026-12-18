package io.zer0.muse.ui.common.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import io.zer0.muse.R
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.markdown.MoodSectionParser
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MusePaddings

/**
 * 统一的心情/腹稿折叠卡片（单聊 / Agent / 群聊共用）。
 *
 * 折叠态展示「心情 · 首行摘要」，展开态按 [MoodSectionParser] 分节展示；
 * 流式阶段自动保持折叠，避免尚未闭合的标签造成整块跳动。
 */
@Composable
internal fun MuseMoodCard(
    mood: String,
    expanded: Boolean,
    onToggle: () -> Unit,
    translucentBackground: Boolean,
    modifier: Modifier = Modifier,
    isStreaming: Boolean = false,
    allowSelection: Boolean = true,
) {
    val showExpanded = if (isStreaming) false else expanded
    val moodSections = remember(mood) { MoodSectionParser.parse(mood) }
    val moodLabel = stringResource(R.string.chat_mood_label)
    val collapsedTitle = remember(moodSections, moodLabel) {
        val summary = moodSections
            .firstOrNull { !it.title.isNullOrBlank() || it.lines.isNotEmpty() }
            ?.let { section ->
                section.lines.firstOrNull() ?: section.title.orEmpty()
            }
            ?.replace('\n', ' ')
            ?.trim()
            .orEmpty()
        if (summary.isBlank()) moodLabel else "$moodLabel · $summary"
    }

    ReplyDisclosureCard(
        translucentBackground = translucentBackground,
        modifier = modifier,
    ) { colors ->
        Column(modifier = Modifier.fillMaxWidth()) {
            ReplyDisclosureHeader(
                title = if (showExpanded) moodLabel else collapsedTitle,
                leadingIcon = { iconModifier, tint ->
                    Icon(MuseIcons.heart, null, iconModifier, tint = tint)
                },
                expanded = showExpanded,
                enabled = !isStreaming,
                actionLabel = stringResource(if (showExpanded) R.string.chat_mood_collapse_cd else R.string.chat_mood_expand_cd),
                onToggle = onToggle,
                foreground = colors.foreground,
                contentBackdrop = colors.contentBackdrop,
            )
            AnimatedVisibility(
                visible = showExpanded,
                enter = MuseMotion.expandFadeEnter(),
                exit = MuseMotion.expandFadeExit(),
            ) {
                val moodContent: @Composable () -> Unit = {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Spacer(Modifier.height(MusePaddings.tinyGap))
                        moodSections.forEachIndexed { sectionIndex, section ->
                            if (sectionIndex > 0) {
                                Spacer(Modifier.height(MusePaddings.tinyGap))
                            }
                            section.title?.let { title ->
                                ReplyBackdropText(
                                    text = title,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.foreground,
                                    backdrop = colors.contentBackdrop,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            section.lines.forEach { rawLine ->
                                if (rawLine.isBlank()) return@forEach
                                val line = MoodSectionParser.toLine(rawLine)
                                ReplyBackdropText(
                                    text = if (line.bullet) "·  ${line.text}" else line.text,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.foreground,
                                    backdrop = colors.contentBackdrop,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                        }
                    }
                }
                val bodyModifier = Modifier.fillMaxWidth()
                    .padding(horizontal = MusePaddings.inputPadding)
                    .padding(bottom = MusePaddings.tightGap)
                if (allowSelection) {
                    SelectableMessageBody(modifier = bodyModifier, content = moodContent)
                } else {
                    androidx.compose.foundation.text.selection.DisableSelection {
                        Column(modifier = bodyModifier) { moodContent() }
                    }
                }
            }
        }
    }
}
