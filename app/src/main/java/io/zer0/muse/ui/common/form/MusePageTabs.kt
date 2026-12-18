package io.zer0.muse.ui.common.form

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import io.zer0.muse.ui.theme.MuseAlpha
import io.zer0.muse.ui.theme.MuseAnimation
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.readableTextColor

@Composable
fun MusePageTabs(
    tabs: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    backgroundColor: Color = MaterialTheme.colorScheme.background,
) {
    val colors = MaterialTheme.colorScheme
    val activeInk = remember(colors.primary, backgroundColor) {
        readableTextColor(colors.primary, backgroundColor)
    }
    val inactiveInk = remember(colors.onSurfaceVariant, backgroundColor) {
        readableTextColor(colors.onSurfaceVariant, backgroundColor)
    }
    val typography = MaterialTheme.typography
    val density = LocalDensity.current
    val dense = tabs.size > 3
    val labelPadding = if (dense) MuseSpacing.xxs else MuseSpacing.sm
    val tabSpacing = if (dense) MuseSpacing.xxs else MuseSpacing.xs
    val hasSelection = selectedIndex in tabs.indices
    val indicatorPosition = if (hasSelection && !MuseMotion.isReducedMotion()) {
        animateFloatAsState(
            targetValue = selectedIndex.toFloat(),
            animationSpec = MuseMotion.tween(MuseAnimation.NORMAL_MS),
            label = "page tab indicator",
        )
    } else {
        null
    }
    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        val viewportWidth = maxWidth
        val tabCenters = remember(tabs) { mutableStateMapOf<Int, Float>() }
        val indicatorInk = if (enabled) activeInk else activeInk.copy(alpha = MuseAlpha.disabledContent)
        Row(
            modifier = Modifier
                .selectableGroup()
                .horizontalScroll(rememberScrollState())
                .drawWithContent {
                    drawContent()
                    if (hasSelection) {
                        val position = (indicatorPosition?.value ?: selectedIndex.toFloat())
                            .coerceIn(0f, tabs.lastIndex.toFloat())
                        val index = position.toInt()
                        val start = tabCenters[index]
                        val end = tabCenters[index + 1] ?: start
                        if (start != null && end != null) {
                            val center = start + (end - start) * (position - index)
                            drawPageTabIndicator(center, indicatorInk, bottomGap = MuseSpacing.xs)
                        }
                    }
                },
            horizontalArrangement = Arrangement.spacedBy(tabSpacing),
            verticalAlignment = Alignment.Bottom,
        ) {
            tabs.forEachIndexed { index, label ->
                val selected = selectedIndex == index
                val requester = remember { BringIntoViewRequester() }
                var focused by remember { mutableStateOf(false) }
                if (selected) {
                    LaunchedEffect(requester, viewportWidth, density, typography, tabs) {
                        // Any label can change the selected tab's position during the next layout.
                        withFrameNanos { }
                        requester.bringIntoView()
                    }
                }
                Box(
                    modifier = Modifier
                        .sizeIn(
                            minWidth = MusePaddings.touchTarget,
                            minHeight = MusePaddings.touchTarget,
                            maxWidth = viewportWidth,
                        )
                        .onPlaced { coordinates ->
                            // Use the scroll content coordinates so scrolling and the line share one offset.
                            tabCenters[index] = coordinates.positionInParent().x + coordinates.size.width / 2f
                        }
                        .clip(MuseShapes.small)
                        .bringIntoViewRequester(requester)
                        .onFocusChanged { focused = it.isFocused }
                        .then(
                            if (focused) {
                                Modifier.border(MuseBorderWidth.thin, activeInk, MuseShapes.small)
                            } else {
                                Modifier
                            },
                        )
                        .selectable(
                            selected = selected,
                            enabled = enabled,
                            role = Role.Tab,
                            onClick = { onSelect(index) },
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    val ink = if (selected) activeInk else inactiveInk
                    val contentColor = if (enabled) ink else ink.copy(alpha = MuseAlpha.disabledContent)
                    Text(
                        text = label,
                        style = typography.labelLarge,
                        color = contentColor,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(horizontal = labelPadding, vertical = MuseSpacing.md),
                    )
                }
            }
        }
    }
}

internal fun DrawScope.drawPageTabIndicator(center: Float, ink: Color, bottomGap: Dp = Dp.Hairline) {
    val lineWidth = MuseSpacing.xxxl.roundToPx().toFloat()
    val lineHeight = MuseSpacing.xxs.roundToPx().toFloat()
    drawRoundRect(
        color = ink,
        topLeft = Offset(center - lineWidth / 2, size.height - lineHeight - bottomGap.roundToPx()),
        size = Size(lineWidth, lineHeight),
        cornerRadius = CornerRadius(lineHeight / 2),
    )
}
