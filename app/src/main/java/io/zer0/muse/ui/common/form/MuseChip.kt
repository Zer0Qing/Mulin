package io.zer0.muse.ui.common.form

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import io.zer0.muse.ui.theme.MuseActionColors
import io.zer0.muse.ui.theme.MuseAlpha
import io.zer0.muse.ui.theme.MuseAnimation
import io.zer0.muse.ui.theme.MuseChipSizes
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.labelMediumStrong
import io.zer0.muse.ui.theme.pill

enum class MuseChipRole { Checkbox, RadioButton, Button }

/** [selected] controls the fill and text weight independently of the chip's action. */
@Composable
fun MuseChip(
    selected: Boolean,
    onClick: () -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    leadingIcon: @Composable (() -> Unit)? = null,
    trailingIcon: @Composable (() -> Unit)? = null,
    enabled: Boolean = true,
    chipRole: MuseChipRole = MuseChipRole.Checkbox,
    labelContent: (@Composable () -> Unit)? = null,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val pressScale by animateFloatAsState(
        targetValue = if (pressed) MuseChipSizes.pressScale else 1f,
        animationSpec = MuseMotion.tween(MuseAnimation.FAST_MS),
        label = "chipPress",
    )
    val bgColor by animateColorAsState(
        targetValue = if (selected) MuseActionColors.container else MuseActionColors.neutralContainer,
        animationSpec = MuseMotion.tween(MuseAnimation.TACTILE_MS),
        label = "chipBg",
    )
    val contentColor by animateColorAsState(
        targetValue = if (selected) MuseActionColors.content else MuseActionColors.neutralContent,
        animationSpec = MuseMotion.tween(MuseAnimation.TACTILE_MS),
        label = "chipContent",
    )
    val interaction = when (chipRole) {
        MuseChipRole.Checkbox -> Modifier.toggleable(
            value = selected,
            interactionSource = interactionSource,
            indication = null,
            enabled = enabled,
            role = Role.Checkbox,
            onValueChange = { onClick() },
        )
        MuseChipRole.RadioButton -> Modifier.selectable(
            selected = selected,
            interactionSource = interactionSource,
            indication = null,
            enabled = enabled,
            role = Role.RadioButton,
            onClick = onClick,
        )
        MuseChipRole.Button -> Modifier.clickable(
            interactionSource = interactionSource,
            indication = null,
            enabled = enabled,
            role = Role.Button,
            onClick = onClick,
        )
    }
    Surface(
        shape = MuseShapes.pill,
        color = bgColor,
        contentColor = contentColor,
        modifier = modifier
            .graphicsLayer {
                scaleX = pressScale
                scaleY = pressScale
            }
            .alpha(if (enabled) 1f else MuseAlpha.disabled)
            .heightIn(min = MuseChipSizes.visualHeight)
            .then(interaction),
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(
                horizontal = MuseChipSizes.paddingH,
                vertical = MuseChipSizes.paddingV,
            ),
        ) {
            if (leadingIcon != null) leadingIcon()
            if (labelContent != null) {
                labelContent()
            } else {
                Text(
                    text = label,
                    style = if (selected) MaterialTheme.typography.labelMediumStrong else MaterialTheme.typography.labelMedium,
                )
            }
            if (trailingIcon != null) trailingIcon()
        }
    }
}
