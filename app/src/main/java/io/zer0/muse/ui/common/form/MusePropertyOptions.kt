package io.zer0.muse.ui.common.form

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.rememberTextMeasurer
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.MuseTabSizes
import io.zer0.muse.ui.theme.semiLarge

@Composable
internal fun MusePropertyOptions(
    title: String,
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    showDropdownLabel: Boolean = false,
) {
    if (options.isEmpty()) return
    val density = LocalDensity.current
    val textMeasurer = rememberTextMeasurer()
    val style = MaterialTheme.typography.bodyMedium
    val longestLabel = options.maxOf { textMeasurer.measure(AnnotatedString(it), style, maxLines = 1).size.width }
    val selectedOptionWidth = with(density) { longestLabel.toDp() } +
        MuseSpacing.md * 2 + MuseSpacing.sm + MuseIconSizes.iconMedium
    val minWidth = maxOf(MuseTabSizes.minSegmentWidth, selectedOptionWidth)
    val inset = MuseSpacing.xxs
    val totalWidth = minWidth * options.size + MusePaddings.tightGap * (options.size - 1) + inset * 2
    BoxWithConstraints(modifier.fillMaxWidth()) {
        if (maxWidth >= totalWidth) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(MuseShapes.semiLarge)
                    .background(MaterialTheme.colorScheme.surfaceContainerLow)
                    .padding(inset)
                    .height(IntrinsicSize.Min)
                    .selectableGroup()
                    .semantics(mergeDescendants = true) {
                        if (title.isNotBlank()) contentDescription = title
                    },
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
                value = selectedIndex.takeIf { it in options.indices }?.toString().orEmpty(),
                options = options.mapIndexed { index, option -> index.toString() to option },
                onValueChange = { onSelect(it.toInt()) },
                showLabel = showDropdownLabel,
                useSelectionSemantics = true,
            )
        }
    }
}
