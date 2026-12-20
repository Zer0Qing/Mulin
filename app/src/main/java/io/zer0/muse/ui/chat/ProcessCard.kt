package io.zer0.muse.ui.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import io.zer0.muse.ui.common.animation.MuseInkGlyph
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing

@Composable
internal fun ProcessCard(progressText: String, modifier: Modifier = Modifier) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = MuseShapes.medium,
        modifier = modifier.padding(horizontal = MusePaddings.screen, vertical = MuseSpacing.xxs),
    ) {
        Row(
            modifier = Modifier.padding(MusePaddings.inputPadding),
            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MuseInkGlyph(
                modifier = Modifier.size(MuseIconSizes.iconSmall),
                animate = !io.zer0.muse.ui.theme.MuseMotion.isReducedMotion(),
            )
            Text(progressText, style = MaterialTheme.typography.bodySmall)
        }
    }
}
