package io.zer0.muse.ui.common.form

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.theme.MuseAlpha
import io.zer0.muse.ui.theme.MuseAnimation
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseButtonSize
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpringTier

@Composable
fun MuseTextAction(
    text: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    destructive: Boolean = false,
    modifier: Modifier = Modifier,
    labelMaxLines: Int = 1,
) {
    MuseCapsuleButton(
        text = text,
        modifier = modifier,
        labelMaxLines = labelMaxLines,
        onClick = onClick,
        enabled = enabled,
        destructive = destructive,
        variant = IosCapsuleButtonVariant.Text,
        fillWidth = false,
        size = MuseButtonSize.Compact,
    )
}

@Composable
fun MuseCheckbox(checked: Boolean, onCheckedChange: ((Boolean) -> Unit)?, enabled: Boolean = true) {
    val colors = MaterialTheme.colorScheme
    val accentTarget = if (checked) colors.primary else colors.onSurfaceVariant.copy(alpha = 0.45f)
    val accent by animateColorAsState(
        targetValue = if (enabled) accentTarget else accentTarget.copy(alpha = MuseAlpha.disabledContent),
        animationSpec = MuseMotion.tween(MuseAnimation.FAST_MS),
        label = "museCheckboxBorder",
    )
    val fill by animateColorAsState(
        targetValue = if (checked) accent else Color.Transparent,
        animationSpec = MuseMotion.tween(MuseAnimation.FAST_MS),
        label = "museCheckboxFill",
    )
    val checkScale by animateFloatAsState(
        targetValue = if (checked) 1f else 0f,
        animationSpec = MuseMotion.spring(MuseSpringTier.RESPONSIVE),
        label = "museCheckboxScale",
    )
    val target = if (onCheckedChange == null) {
        Modifier
    } else {
        Modifier.size(MuseIconSizes.touchTarget)
            .toggleable(value = checked, enabled = enabled, role = Role.Checkbox, onValueChange = onCheckedChange)
    }
    Box(modifier = target, contentAlignment = Alignment.Center) {
        Box(
            modifier = Modifier
                .size(MuseIconSizes.iconMedium)
                .clip(MuseShapes.small)
                .background(fill)
                .border(MuseBorderWidth.medium, accent, MuseShapes.small),
            contentAlignment = Alignment.Center,
        ) {
            if (checkScale > 0.05f) {
                Icon(
                    imageVector = MuseIcons.check,
                    contentDescription = null,
                    tint = colors.onPrimary,
                    modifier = Modifier
                        .size(MuseIconSizes.iconTiny)
                        .graphicsLayer {
                            scaleX = checkScale
                            scaleY = checkScale
                        },
                )
            }
        }
    }
}

/** The selectable row owns the action and touch target. */
@Composable
fun MuseRadioIndicator(selected: Boolean) {
    val target = if (selected) 1f else 0f
    val selection = if (MuseMotion.isReducedMotion()) {
        null
    } else {
        animateFloatAsState(
            targetValue = target,
            animationSpec = MuseMotion.tween(MuseAnimation.FAST_MS, MuseAnimation.EaseOutCubic),
            label = "radio selection",
        )
    }
    Icon(
        MuseIcons.check,
        contentDescription = null,
        tint = MaterialTheme.colorScheme.primary,
        modifier = Modifier.size(MuseIconSizes.iconMedium)
            .drawChoiceCheck { selection?.value ?: target },
    )
}

internal fun Modifier.drawChoiceCheck(progress: () -> Float): Modifier = drawWithContent {
    val fraction = progress()
    if (fraction > 0f) scale(fraction) { this@drawWithContent.drawContent() }
}
