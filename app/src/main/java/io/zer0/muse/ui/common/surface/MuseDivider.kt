package io.zer0.muse.ui.common.surface

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseSettingsSizes

/** 对齐设置列表的正文起点，让分隔线在有无前缀时都保留相同的视觉层级。 */
fun museDividerStartIndent(hasLeading: Boolean): Dp = if (hasLeading) {
    MuseSettingsSizes.dividerIndentWithIcon
} else {
    MuseSettingsSizes.dividerIndentNoIcon
}

@Composable
fun MuseDivider(
    modifier: Modifier = Modifier,
    startIndent: Dp = museDividerStartIndent(hasLeading = true),
    thickness: Dp = MuseBorderWidth.hairline,
    color: Color = MaterialTheme.colorScheme.outlineVariant,
) {
    HorizontalDivider(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = startIndent),
        thickness = thickness,
        color = color,
    )
}
