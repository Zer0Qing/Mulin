package io.zer0.muse.ui.common.form

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.rememberTextMeasurer
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.MuseTabSizes

@Composable
internal fun MusePropertyOptions(
    title: String,
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val textMeasurer = rememberTextMeasurer()
    val style = MaterialTheme.typography.bodyMedium
    val longestLabel = options.maxOfOrNull { textMeasurer.measure(AnnotatedString(it), style, maxLines = 1).size.width } ?: 0
    val selectedOptionWidth = with(density) { longestLabel.toDp() } +
        MuseSpacing.md * 2 + MuseSpacing.sm + MuseIconSizes.iconMedium
    val minWidth = maxOf(MuseTabSizes.minSegmentWidth, selectedOptionWidth)
    BoxWithConstraints(modifier.fillMaxWidth()) {
        if (maxWidth >= minWidth * options.size + MusePaddings.tightGap * (options.size - 1)) {
            Row(
                modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min).selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
            ) {
                options.forEachIndexed { index, option ->
                    MuseChoiceRow(
                        title = option,
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                        selected = index == selectedIndex,
                        onClick = { onSelect(index) },
                    )
                }
            }
        } else {
            MuseDropdown(
                label = title,
                value = selectedIndex.toString(),
                options = options.mapIndexed { index, option -> index.toString() to option },
                onValueChange = { onSelect(it.toInt()) },
                showLabel = false,
            )
        }
    }
}
