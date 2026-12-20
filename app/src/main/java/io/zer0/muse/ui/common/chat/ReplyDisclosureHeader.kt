package io.zer0.muse.ui.common.chat

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.theme.MuseAnimation
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing

@Composable
internal fun ReplyDisclosureHeader(
    title: String,
    leadingIcon: @Composable (Modifier, Color) -> Unit,
    expanded: Boolean,
    actionLabel: String,
    onToggle: () -> Unit,
    enabled: Boolean = true,
    summary: String? = null,
    stateLabel: String? = null,
    foreground: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    contentBackdrop: Color = Color.Unspecified,
    stackSummary: Boolean = false,
) {
    val iconInset = if (contentBackdrop.isSpecified) {
        Modifier.background(contentBackdrop, CircleShape).padding(MuseSpacing.xxs)
    } else {
        Modifier
    }
    val iconModifier = iconInset.size(MuseIconSizes.iconSmall)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = MuseIconSizes.touchTarget)
            .clickable(enabled = enabled, onClickLabel = actionLabel, role = Role.Button, onClick = onToggle)
            .semantics { if (stateLabel != null) stateDescription = stateLabel }
            .padding(horizontal = MusePaddings.inputPadding, vertical = MuseSpacing.xs),
        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        leadingIcon(iconModifier, foreground)
        Column(modifier = Modifier.weight(1f)) {
            ReplyBackdropText(
                text = title,
                style = MaterialTheme.typography.labelMedium,
                color = foreground,
                backdrop = contentBackdrop,
                maxLines = if (stackSummary) Int.MAX_VALUE else 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (stackSummary && summary != null) {
                ReplyBackdropText(
                    text = summary,
                    modifier = if (stateLabel != null) Modifier.clearAndSetSemantics {} else Modifier,
                    style = MaterialTheme.typography.labelSmall,
                    color = foreground,
                    backdrop = contentBackdrop,
                )
            }
        }
        if (!stackSummary && summary != null) {
            ReplyBackdropText(
                text = summary,
                modifier = if (stateLabel != null) Modifier.clearAndSetSemantics {} else Modifier,
                style = MaterialTheme.typography.labelSmall,
                color = foreground,
                backdrop = contentBackdrop,
                maxLines = 1,
            )
        }
        Icon(
            if (expanded) MuseIcons.chevronUp else MuseIcons.chevronDown,
            contentDescription = null,
            modifier = iconModifier,
            tint = foreground,
        )
    }
}

/**
 * L0 轻声单行摘要条：左侧思考墨形、可换行的摘要、右侧耗时与细箭头。
 *
 * 摘要允许在大字号下自然换行，不截断失败计数；触摸热区保持 48dp。
 */
@Composable
internal fun ReplyDisclosureSummaryHeader(
    summary: AnnotatedString,
    expanded: Boolean,
    actionLabel: String,
    onToggle: () -> Unit,
    leading: @Composable () -> Unit,
    meta: String? = null,
    stateLabel: String? = null,
    primary: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    secondary: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    contentBackdrop: Color = Color.Unspecified,
    modifier: Modifier = Modifier,
) {
    val chevronRotation by animateFloatAsState(
        targetValue = if (expanded) 90f else 0f,
        animationSpec = MuseMotion.tween(MuseAnimation.FAST_NORMAL_MS),
        label = "process-summary-chevron",
    )
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = MuseIconSizes.touchTarget)
            .clip(MuseShapes.small)
            .clickable(role = Role.Button, onClickLabel = actionLabel, onClick = onToggle)
            .semantics { if (stateLabel != null) stateDescription = stateLabel }
            .padding(horizontal = MuseSpacing.xs, vertical = MuseSpacing.xs),
        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.smTight),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        leading()
        ReplyBackdropText(
            text = summary,
            style = MaterialTheme.typography.labelMedium,
            color = primary,
            backdrop = contentBackdrop,
            modifier = Modifier.weight(1f),
        )
        if (!meta.isNullOrEmpty()) {
            ReplyBackdropText(
                text = meta,
                style = MaterialTheme.typography.labelSmall,
                color = secondary,
                backdrop = contentBackdrop,
                maxLines = 1,
                modifier = Modifier.clearAndSetSemantics {},
            )
        }
        Icon(
            imageVector = MuseIcons.chevronRight,
            contentDescription = null,
            tint = secondary,
            modifier = Modifier
                .size(MuseIconSizes.iconTiny)
                .rotate(chevronRotation),
        )
    }
}

@Composable
internal fun ReplyBackdropText(
    text: String,
    style: TextStyle,
    color: Color,
    backdrop: Color,
    modifier: Modifier = Modifier,
    maxLines: Int = Int.MAX_VALUE,
    overflow: TextOverflow = TextOverflow.Clip,
) {
    ReplyBackdropText(
        text = AnnotatedString(text),
        style = style,
        color = color,
        backdrop = backdrop,
        modifier = modifier,
        maxLines = maxLines,
        overflow = overflow,
    )
}

@Composable
internal fun ReplyBackdropText(
    text: AnnotatedString,
    style: TextStyle,
    color: Color,
    backdrop: Color,
    modifier: Modifier = Modifier,
    maxLines: Int = Int.MAX_VALUE,
    overflow: TextOverflow = TextOverflow.Clip,
) {
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    val backing = if (backdrop.isSpecified) {
        Modifier.padding(horizontal = MuseSpacing.xxs, vertical = MusePaddings.tinyGap)
            .drawBehind {
                val lines = layout ?: return@drawBehind
                val inset = MuseSpacing.xxs.toPx()
                for (line in 0 until lines.lineCount) {
                    val left = lines.getLineLeft(line)
                    val width = lines.getLineRight(line) - left
                    if (width <= 0f) continue
                    val top = lines.getLineTop(line)
                    val bottom = lines.getLineBottom(line)
                    drawRoundRect(
                        color = backdrop,
                        topLeft = Offset(left - inset, top - inset / 2),
                        size = Size(width + inset * 2, bottom - top + inset),
                        cornerRadius = CornerRadius(MuseSpacing.xs.toPx()),
                    )
                }
            }
    } else {
        Modifier
    }
    Text(
        text = text,
        modifier = modifier.then(backing),
        style = style,
        color = color,
        maxLines = maxLines,
        overflow = overflow,
        onTextLayout = { if (backdrop.isSpecified) layout = it },
    )
}
