@file:Suppress("FunctionNaming", "MatchingDeclarationName")

package io.zer0.muse.ui.common

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import io.zer0.muse.ui.common.feedback.MuseAnimatedAnchoredPopup
import io.zer0.muse.ui.common.form.MuseAnchoredMenuPanel
import io.zer0.muse.ui.common.form.MuseMenuActionRow
import io.zer0.muse.ui.common.surface.MuseDivider
import io.zer0.muse.ui.theme.MuseFloatShadow
import io.zer0.muse.ui.theme.MuseFloatingMenuSizes
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseSpacing

/** 顶栏浮动菜单中的独立操作项。 */
internal data class MuseFloatingActionItem(
    val key: String,
    val icon: ImageVector,
    val label: String,
    val enabled: Boolean = true,
    val tint: Color? = null,
    val checked: Boolean? = null,
    val destructive: Boolean = false,
    val onClick: () -> Unit,
)

/** The popup stays anchored while its own content scrolls within the window. */
@Composable
internal fun MuseFloatingActionMenu(
    items: List<MuseFloatingActionItem>,
    onDismiss: () -> Unit,
    offset: IntOffset? = null,
    belowAnchorDp: Dp = MuseSpacing.sm,
) {
    val density = LocalDensity.current
    val height = LocalConfiguration.current.screenHeightDp.dp * MuseFloatingMenuSizes.windowHeightFraction
    val gapPx = with(density) { belowAnchorDp.roundToPx() }
    // offset 是调用方额外给的微调（历史上用来把菜单往下推），保留以兼容既有调用点。
    val shadowPx = with(density) { MuseFloatShadow.popupInset.roundToPx() }
    val extraOffset = offset ?: IntOffset.Zero
    val positionProvider = remember(gapPx, shadowPx, extraOffset) {
        object : PopupPositionProvider {
            override fun calculatePosition(
                anchorBounds: IntRect,
                windowSize: IntSize,
                layoutDirection: LayoutDirection,
                popupContentSize: IntSize,
            ): IntOffset {
                val shadowOffset = if (layoutDirection == LayoutDirection.Ltr) shadowPx else -shadowPx
                return floatingActionMenuPosition(
                    anchorBounds,
                    windowSize,
                    layoutDirection,
                    popupContentSize,
                    gapPx - shadowPx,
                    IntOffset(extraOffset.x + shadowOffset, extraOffset.y),
                )
            }
        }
    }
    MuseAnimatedAnchoredPopup(
        positionProvider = positionProvider,
        anchorPoint = { anchor, direction ->
            Offset(
                x = (if (direction == LayoutDirection.Ltr) anchor.right else anchor.left).toFloat(),
                y = anchor.center.y.toFloat(),
            )
        },
        onDismissRequest = onDismiss,
        properties = PopupProperties(focusable = true),
    ) {
        val colors = MaterialTheme.colorScheme
        val (danger, ordinary) = items.partition { it.destructive || it.tint == colors.error }
        MuseAnchoredMenuPanel(maxHeight = height.coerceAtLeast(MuseIconSizes.touchTarget)) {
            ordinary.forEach { item ->
                key(item.key) { MenuRow(item, colors.onSurface) }
            }
            if (ordinary.isNotEmpty() && danger.isNotEmpty()) {
                MuseDivider(startIndent = MuseSpacing.md)
            }
            danger.forEach { item ->
                key(item.key) { MenuRow(item, colors.error) }
            }
        }
    }
}

internal fun floatingActionMenuPosition(
    anchor: IntRect,
    window: IntSize,
    direction: LayoutDirection,
    content: IntSize,
    gap: Int,
    offset: IntOffset,
): IntOffset {
    val edge = if (direction == LayoutDirection.Ltr) anchor.right - content.width else anchor.left
    val x = (edge + offset.x).coerceIn(0, (window.width - content.width).coerceAtLeast(0))
    val below = anchor.bottom + gap + offset.y
    val above = anchor.top - gap - content.height + offset.y
    val maxY = (window.height - content.height).coerceAtLeast(0)
    val y = when {
        below in 0..maxY -> below
        above in 0..maxY -> above
        window.height - below >= above + content.height -> below.coerceIn(0, maxY)
        else -> above.coerceIn(0, maxY)
    }
    return IntOffset(x, y)
}

@Composable
private fun MenuRow(item: MuseFloatingActionItem, contentColor: Color) {
    MuseMenuActionRow(
        text = item.label,
        icon = item.icon,
        enabled = item.enabled,
        contentColor = contentColor,
        checked = item.checked,
        onClick = item.onClick,
    )
}
