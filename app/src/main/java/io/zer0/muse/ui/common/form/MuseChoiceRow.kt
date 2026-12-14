package io.zer0.muse.ui.common.form

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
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
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.theme.MuseAlpha
import io.zer0.muse.ui.theme.MuseAnimation
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseGlowShapeProvider
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.accentColors
import io.zer0.muse.ui.theme.bodyMediumStrong
import io.zer0.muse.ui.theme.edgeGlowIndication

@Composable
internal fun MuseChoiceRow(
    title: String,
    modifier: Modifier = Modifier,
    caption: String? = null,
    supportingText: String? = null,
    selected: Boolean? = null,
    trailingIcon: ImageVector? = null,
    singleLine: Boolean = false,
    enabled: Boolean = true,
    announceText: Boolean = true,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val accent = MaterialTheme.accentColors.accent
    var focused by remember { mutableStateOf(false) }
    val alpha = if (enabled) 1f else MuseAlpha.disabledContent
    val ink = colors.onSurface.copy(alpha = alpha)
    val secondaryInk = colors.onSurfaceVariant.copy(alpha = alpha)
    val shape = MuseShapes.medium
    val selectionTarget = if (selected == true) 1f else 0f
    val selection = if (selected != null && !MuseMotion.isReducedMotion()) {
        animateFloatAsState(
            targetValue = selectionTarget,
            animationSpec = MuseMotion.tween(MuseAnimation.FAST_MS, MuseAnimation.EaseOutCubic),
            label = "choice selection",
        )
    } else {
        null
    }
    val focusRing = if (focused) Modifier.border(MuseBorderWidth.thin, colors.onSurface, shape) else Modifier
    MuseGlowShapeProvider(shape) {
        val indication = edgeGlowIndication()
        val action = if (selected == null) {
            Modifier.clickable(
                interactionSource = null,
                indication = indication,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            )
        } else {
            Modifier.selectable(
                selected = selected,
                interactionSource = null,
                indication = indication,
                enabled = enabled,
                role = Role.RadioButton,
                onClick = onClick,
            )
        }
        Row(
            modifier = modifier
                .heightIn(min = MusePaddings.touchTarget)
                .clip(shape)
                .drawWithContent {
                    val container = if (selected == null) colors.surfaceContainer else colors.surfaceContainerHigh
                    val opacity = if (selected == null) 1f else selection?.value ?: selectionTarget
                    if (opacity > 0f) drawRect(container, alpha = opacity)
                    drawContent()
                }
                .then(focusRing)
                .onFocusChanged { focused = it.isFocused }
                .then(action)
                .padding(horizontal = MuseSpacing.md, vertical = MuseSpacing.sm),
            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val typography = MaterialTheme.typography
            val maxLines = if (singleLine) 1 else Int.MAX_VALUE
            val overflow = if (singleLine) TextOverflow.Ellipsis else TextOverflow.Clip
            val textSemantics = if (announceText) Modifier else Modifier.semantics { hideFromAccessibility() }
            if (caption != null) {
                Text(
                    caption,
                    modifier = Modifier.weight(1f, fill = !singleLine).then(textSemantics),
                    style = typography.labelMedium,
                    color = secondaryInk,
                    maxLines = maxLines,
                    overflow = overflow,
                )
            }
            Column(Modifier.weight(if (caption == null) 1f else 1.5f, fill = !singleLine)) {
                Text(
                    title,
                    style = if (caption == null) typography.bodyMedium else typography.bodyMediumStrong,
                    color = ink,
                    modifier = (if (singleLine) Modifier else Modifier.fillMaxWidth()).then(textSemantics),
                    maxLines = maxLines,
                    softWrap = !singleLine,
                    overflow = overflow,
                    textAlign = if (caption == null || singleLine) TextAlign.Start else TextAlign.End,
                )
                supportingText?.let {
                    Text(it, modifier = textSemantics, style = typography.bodySmall, color = secondaryInk)
                }
            }
            if (trailingIcon != null) {
                Icon(
                    trailingIcon,
                    contentDescription = null,
                    tint = if (selected == true) accent.copy(alpha = alpha) else secondaryInk,
                    modifier = Modifier.size(MuseIconSizes.iconMedium),
                )
            } else if (selected != null) {
                Icon(
                    MuseIcons.check,
                    contentDescription = null,
                    tint = accent.copy(alpha = alpha),
                    modifier = Modifier.size(MuseIconSizes.iconMedium)
                        .drawChoiceCheck { selection?.value ?: selectionTarget },
                )
            }
        }
    }
}
