package io.zer0.muse.ui.common.form

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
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
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.theme.MuseAlpha
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseGlowShapeProvider
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.accentColors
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
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val accent = MaterialTheme.accentColors.accent
    var focused by remember { mutableStateOf(false) }
    val ink = colors.onSurface.copy(alpha = if (enabled) 1f else MuseAlpha.disabledContent)
    MuseGlowShapeProvider(MuseShapes.small) {
        val indication = edgeGlowIndication()
        val action = if (selected == null) {
            Modifier.clickable(
                interactionSource = null, indication = indication, enabled = enabled,
                role = Role.Button, onClick = onClick,
            )
        } else {
            Modifier.selectable(
                selected = selected, interactionSource = null, indication = indication,
                enabled = enabled, role = Role.RadioButton, onClick = onClick,
            )
        }
        Row(
            modifier = modifier
                .heightIn(min = MusePaddings.touchTarget)
                .clip(MuseShapes.small)
                .background(if (selected == true) colors.surfaceContainerHigh else colors.surfaceContainerLow)
                .border(
                    if (focused || selected == true) MuseBorderWidth.thin else MuseBorderWidth.hairline,
                    when {
                        focused -> colors.onSurface
                        selected == true -> accent
                        else -> colors.outline
                    },
                    MuseShapes.small,
                )
                .onFocusChanged { focused = it.isFocused }
                .then(action)
                .padding(horizontal = MuseSpacing.md, vertical = MuseSpacing.sm),
            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (caption != null && singleLine) {
                Text(
                    caption,
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                )
            }
            Column(Modifier.weight(1f, fill = !singleLine)) {
                if (caption != null && !singleLine) {
                    Text(caption, style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
                }
                Text(
                    title,
                    style = MaterialTheme.typography.bodyMedium,
                    color = ink,
                    maxLines = if (singleLine) 1 else Int.MAX_VALUE,
                    overflow = TextOverflow.Ellipsis,
                )
                supportingText?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                }
            }
            val icon = trailingIcon ?: MuseIcons.check.takeIf { selected == true }
            if (icon != null) {
                Icon(
                    icon,
                    contentDescription = null,
                    tint = if (selected == true && enabled) accent else ink,
                    modifier = Modifier.size(MuseIconSizes.iconMedium),
                )
            }
        }
    }
}
