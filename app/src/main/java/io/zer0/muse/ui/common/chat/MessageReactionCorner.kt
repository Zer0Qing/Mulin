package io.zer0.muse.ui.common.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import io.zer0.muse.R
import io.zer0.muse.data.agentbot.BotAnnotationEntity
import io.zer0.muse.ui.theme.MuseAlpha
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseElevation
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.pill

@Composable
internal fun ReactionCornerSurface(content: @Composable () -> Unit) {
    val shape = MuseShapes.pill
    // The paint layer has no hit target so the overlapping strip remains part of the bubble's touch area.
    Box(
        modifier = Modifier
            .shadow(MuseElevation.medium, shape, clip = false)
            .background(MaterialTheme.colorScheme.surface, shape)
            .border(
                MuseBorderWidth.thin,
                MaterialTheme.colorScheme.outlineVariant.copy(alpha = MuseAlpha.subtleBorder),
                shape,
            ),
    ) {
        CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface, content = content)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AssistantReactionBubbleCorner(
    reactions: List<BotAnnotationEntity>,
    assistantNames: Map<String, String>,
    showNames: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Layout(
        modifier = modifier,
        content = {
            Box { content() }
            Box {
                if (reactions.isNotEmpty()) {
                    ReactionCornerSurface {
                        FlowRow(
                            modifier = Modifier.padding(
                                horizontal = MusePaddings.contentGap,
                                vertical = MusePaddings.tinyGap,
                            ),
                            horizontalArrangement = Arrangement.spacedBy(MusePaddings.tightGap, Alignment.End),
                        ) {
                            reactions.forEach { reaction ->
                                val name = assistantNames[reaction.botId]?.takeIf(String::isNotBlank)
                                    ?: stringResource(R.string.chat_reaction_assistant)
                                val description = stringResource(R.string.chat_reaction_by_assistant, name, reaction.assetRef)
                                Row(
                                    modifier = Modifier.clearAndSetSemantics { contentDescription = description },
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(MusePaddings.tinyGap),
                                ) {
                                    Text(text = reaction.assetRef, style = MaterialTheme.typography.labelMedium)
                                    if (showNames) {
                                        Text(
                                            text = name,
                                            style = MaterialTheme.typography.labelSmall,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
    ) { (bubble, corner), constraints ->
        val childConstraints = constraints.copy(minWidth = 0, minHeight = 0)
        val body = bubble.measure(childConstraints)
        val badge = corner.measure(childConstraints)
        // Leave space below the bubble for the measured badge, including wrapped rows and large fonts.
        val overlap = minOf(body.height, badge.height, MusePaddings.tinyGap.roundToPx())
        val width = constraints.constrainWidth(maxOf(body.width, badge.width))
        val height = constraints.constrainHeight(body.height + badge.height - overlap)
        layout(width, height) {
            body.place(width - body.width, 0)
            badge.place(width - badge.width, body.height - overlap)
        }
    }
}
