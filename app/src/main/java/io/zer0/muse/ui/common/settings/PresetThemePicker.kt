package io.zer0.muse.ui.common.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.rememberTextMeasurer
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.settings.LocalThemePreviewSelection
import io.zer0.muse.ui.theme.LocalIsDarkTheme
import io.zer0.muse.ui.theme.MuseAccentColors
import io.zer0.muse.ui.theme.MuseAlpha
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseGlowShapeProvider
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSettingsSizes
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.PresetThemes
import io.zer0.muse.ui.theme.edgeGlowIndication

@Composable
internal fun PresetThemePicker(
    selectedThemeId: String?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onSelect: (String) -> Unit,
) {
    val isDark = LocalIsDarkTheme.current
    val previewSelection = LocalThemePreviewSelection.current
    val labels = PresetThemes.map { stringResource(it.nameResId) }
    val labelStyle = MaterialTheme.typography.labelMedium
    val textMeasurer = rememberTextMeasurer()
    val maxLabelWidth = labels.maxOf { textMeasurer.measure(AnnotatedString(it), labelStyle, maxLines = 1).size.width }
    val labelWidth = with(LocalDensity.current) { maxLabelWidth.toDp() }
    val minWidth = maxOf(MuseSettingsSizes.paletteOptionMinWidth, labelWidth + MuseIconSizes.iconMedium + MuseSpacing.xs * 3)
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val columns = listOf(PresetThemes.size, 3, 2).firstOrNull { count ->
            maxWidth >= minWidth * count + MuseSpacing.xs * (count - 1)
        } ?: 1
        Column(
            modifier = Modifier.fillMaxWidth().selectableGroup(),
            verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
        ) {
            PresetThemes.zip(labels).chunked(columns).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
                    row.forEach { (theme, label) ->
                        ThemePaletteCard(
                            label = label,
                            accent = if (isDark) theme.darkAccent else theme.lightAccent,
                            selected = theme.id == selectedThemeId,
                            enabled = enabled,
                            modifier = Modifier.weight(1f),
                            onClick = { origin ->
                                previewSelection?.select(theme.id, origin)
                                onSelect(theme.id)
                            },
                        )
                    }
                    repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

@Composable
private fun ThemePaletteCard(
    label: String,
    accent: MuseAccentColors,
    selected: Boolean,
    enabled: Boolean,
    modifier: Modifier,
    onClick: (Offset?) -> Unit,
) {
    val origin = remember { PaletteCardOrigin() }
    val colors = MaterialTheme.colorScheme
    var focused by remember { mutableStateOf(false) }
    MuseGlowShapeProvider(MuseShapes.small) {
        val indication = edgeGlowIndication()
        Surface(
            modifier = modifier
                .heightIn(min = MusePaddings.touchTarget)
                .onGloballyPositioned { origin.coordinates = it }
                .pointerInput(enabled) {
                    if (!enabled) return@pointerInput
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                        origin.press = down.position
                        try {
                            do {
                                val event = awaitPointerEvent(PointerEventPass.Final)
                            } while (event.changes.any { it.id == down.id && it.pressed })
                        } finally {
                            origin.press = null
                        }
                    }
                }
                .onFocusChanged { focused = it.isFocused }
                .selectable(
                    selected = selected,
                    interactionSource = null,
                    indication = indication,
                    enabled = enabled,
                    role = Role.RadioButton,
                ) { onClick(origin.inWindow()) },
            shape = MuseShapes.small,
            color = if (selected) colors.surfaceContainer else colors.surface,
            contentColor = colors.onSurface.copy(alpha = if (enabled) 1f else MuseAlpha.disabledContent),
            border = BorderStroke(
                if (selected || focused) MuseBorderWidth.thin else MuseBorderWidth.hairline,
                when {
                    focused -> colors.onSurface
                    selected -> accent.accent
                    else -> colors.outline
                },
            ),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = MuseSpacing.xs, vertical = MuseSpacing.sm),
                horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier.size(MuseIconSizes.iconMedium),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        Modifier
                            .size(if (selected) MuseIconSizes.iconMedium else MuseSpacing.sm)
                            .clip(CircleShape)
                            .background(accent.accent),
                    )
                    if (selected) {
                        Icon(MuseIcons.check, null, Modifier.size(MuseIconSizes.iconSmallTiny), tint = accent.onAccent)
                    }
                }
                Text(
                    label,
                    style = MaterialTheme.typography.labelMedium,
                )
            }
        }
    }
}

private class PaletteCardOrigin {
    var press: Offset? = null
    var coordinates: LayoutCoordinates? = null

    fun inWindow(): Offset? = coordinates?.takeIf { it.isAttached }?.let { bounds ->
        val center = Offset(bounds.size.width / 2f, bounds.size.height / 2f)
        bounds.localToWindow(press ?: center)
    }
}
