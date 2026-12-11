package io.zer0.muse.ui.common.form

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.MuseSpringTier

@Composable
internal fun MuseTwoPageTabs(
    first: String,
    second: String,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    pagePosition: Float? = null,
) {
    val colors = MaterialTheme.colorScheme
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val indicatorWidth = MuseSpacing.xxxl
        val tabWidth = maxWidth / 2
        val target = selectedIndex.coerceIn(0, 1).toFloat()
        val animatedPosition by animateFloatAsState(
            targetValue = target,
            animationSpec = MuseMotion.spring(MuseSpringTier.STEADY),
            label = "page tab indicator",
        )
        val position = if (MuseMotion.isReducedMotion()) target else pagePosition ?: animatedPosition
        val offset = tabWidth * position.coerceIn(0f, 1f) + (tabWidth - indicatorWidth) / 2
        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min).selectableGroup()) {
            listOf(first, second).forEachIndexed { index, label ->
                val selected = selectedIndex == index
                var focused by remember { mutableStateOf(false) }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .heightIn(min = MusePaddings.touchTarget)
                        .clip(MuseShapes.small)
                        .border(MuseBorderWidth.hairline, if (focused) colors.primary else Color.Transparent, MuseShapes.small)
                        .onFocusChanged { focused = it.isFocused }
                        .selectable(selected, role = Role.Tab) { onSelect(index) },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        label,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(horizontal = MuseSpacing.sm, vertical = MuseSpacing.md),
                        style = MaterialTheme.typography.labelLarge,
                        color = if (selected) colors.primary else colors.onSurfaceVariant,
                    )
                }
            }
        }
        Box(
            Modifier.align(Alignment.BottomStart)
                .offset(x = offset)
                .size(width = indicatorWidth, height = MuseSpacing.xxs)
                .background(colors.primary, MuseShapes.small),
        )
    }
}
