package io.zer0.muse.ui.knowledge

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.LayoutDirection
import io.zer0.muse.ui.theme.MuseQuoteTokens
import io.zer0.muse.ui.theme.MuseShapes

@Composable
internal fun Ui106StudyEvidence(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val ink = MaterialTheme.colorScheme.outline
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MuseShapes.small,
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth()
                .drawBehind {
                    val stroke = MuseQuoteTokens.barWidth.toPx()
                    val x = if (layoutDirection == LayoutDirection.Ltr) stroke / 2 else size.width - stroke / 2
                    drawLine(ink, Offset(x, 0f), Offset(x, size.height), strokeWidth = stroke)
                }
                .padding(
                    start = MuseQuoteTokens.barWidth + MuseQuoteTokens.barGap,
                    end = MuseQuoteTokens.paddingEnd,
                    top = MuseQuoteTokens.paddingVertical,
                    bottom = MuseQuoteTokens.paddingVertical,
                ),
            content = content,
        )
    }
}
