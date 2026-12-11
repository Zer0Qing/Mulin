package io.zer0.muse.ui.common.form

import androidx.compose.foundation.background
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import io.zer0.muse.ui.theme.MuseAlpha
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.labelLargeStrong
import io.zer0.muse.ui.theme.pill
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
    val activeInk = remember(colors.onSurface, backgroundColor) { readableTextColor(colors.onSurface, backgroundColor) }
    val typography = MaterialTheme.typography
    val density = LocalDensity.current
    val dense = tabs.size > 3
    val labelPadding = if (dense) MuseSpacing.xxs else MuseSpacing.sm
    val tabSpacing = if (dense) MuseSpacing.xxs else MuseSpacing.xs
    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        val viewportWidth = maxWidth
        Row(
            modifier = Modifier
                .selectableGroup()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(tabSpacing),
            verticalAlignment = Alignment.Bottom,
        ) {
            tabs.forEachIndexed { index, label ->
                val selected = selectedIndex == index
                val requester = remember { BringIntoViewRequester() }
                var focused by remember { mutableStateOf(false) }
                if (selected) {
                    LaunchedEffect(requester, viewportWidth, density, typography, label) {
                        // Selection and font changes can change the label width during the next layout.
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
                        .clip(MuseShapes.pill)
                        .background(if (selected) colors.surfaceContainer else Color.Transparent)
                        .bringIntoViewRequester(requester)
                        .onFocusChanged { focused = it.isFocused }
                        .then(
                            if (focused) {
                                Modifier.border(MuseBorderWidth.thin, activeInk, MuseShapes.pill)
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
                    Text(
                        text = label,
                        style = if (selected) typography.labelLargeStrong else typography.labelLarge,
                        color = when {
                            !enabled -> colors.onSurface.copy(alpha = MuseAlpha.disabledContent)
                            selected -> colors.onSurface
                            else -> colors.onSurfaceVariant
                        },
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(horizontal = labelPadding, vertical = MuseSpacing.md),
                    )

                }
            }
        }
    }
}
