@file:Suppress("FunctionNaming", "LongParameterList")

package io.zer0.muse.ui.common.form

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.geometry.Offset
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
import io.zer0.muse.ui.common.surface.LocalMuseCompactList
import io.zer0.muse.ui.theme.LocalIsDarkTheme
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseElevation
import io.zer0.muse.ui.theme.MuseFloatShadow
import io.zer0.muse.ui.theme.MuseFloatingMenuSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.anchoredMenu
import io.zer0.muse.ui.theme.menuOutline

/**
 * 锚定菜单 — 替代 Material3 `DropdownMenu`。
 *
 * 与 `DropdownMenu` 的区别：外壳走项目令牌（圆角/底色/阴影），条目由调用方传
 * [io.zer0.muse.ui.common.surface.MuseListItem]，所以整块菜单和页面其他部分同一套视觉。
 *
 * 定位机制与 `DropdownMenu` 相同：读取**锚点容器**（调用点所在的可组合项）的边界，
 * 默认向下展开、左对齐锚点；下方空间不足时向上翻转；水平越界时收敛到窗口内。
 * 因此调用方式与 `DropdownMenu` 一致 —— 放在触发控件所在的同一容器里即可。
 *
 * 用法:
 * ```
 * Box {
 *     MuseTactileButton(icon = ..., onClick = { expanded = true }, contentDescription = "更多")
 *     MuseAnchoredMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
 *         MuseListItem(onClick = { ... }) { Text("重命名") }
 *     }
 * }
 * ```
 *
 * @param expanded 是否展开
 * @param onDismissRequest 点击外部或返回键时回调
 * @param modifier 修饰符
 * @param gap 菜单与锚点之间的间距
 * @param alignEnd true 时右对齐锚点（"更多"类触发控件更自然），默认左对齐
 * @param minWidth 菜单最小宽度
 * @param maxWidth 菜单最大宽度
 * @param maxHeight 菜单最大高度（超出滚动）
 * @param focusable 是否抢占窗口焦点。操作型菜单用 true（点外部可关闭）；
 *   输入框自动补全（如 @mention）必须用 false —— 抢焦点会把键盘与输入框焦点带走，
 *   表现为“刚输入 @ 键盘就消失、补全不出来”。
 * @param content 菜单内容（通常是一列 [io.zer0.muse.ui.common.surface.MuseListItem]）
 */
@Composable
fun MuseAnchoredMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    gap: Dp = MusePaddings.contentGap,
    alignEnd: Boolean = false,
    minWidth: Dp = MuseFloatingMenuSizes.minWidth,
    maxWidth: Dp = MuseFloatingMenuSizes.maxWidth,
    maxHeight: Dp = LocalConfiguration.current.screenHeightDp.dp * MuseFloatingMenuSizes.windowHeightFraction,
    focusable: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    val density = LocalDensity.current
    val gapPx = with(density) { gap.roundToPx() }
    val shadowPx = with(density) { MuseFloatShadow.popupInset.roundToPx() }
    val properties = remember(focusable) { PopupProperties(focusable = focusable) }
    val positionProvider = remember(gapPx, shadowPx, alignEnd) {
        object : PopupPositionProvider {
            override fun calculatePosition(
                anchorBounds: IntRect,
                windowSize: IntSize,
                layoutDirection: LayoutDirection,
                popupContentSize: IntSize,
            ): IntOffset {
                val maxX = (windowSize.width - popupContentSize.width).coerceAtLeast(0)
                val rawX = if (alignEnd == (layoutDirection == LayoutDirection.Ltr)) {
                    anchorBounds.right - popupContentSize.width + shadowPx
                } else {
                    anchorBounds.left - shadowPx
                }
                val x = rawX.coerceIn(0, maxX)
                val below = anchorBounds.bottom + gapPx - shadowPx
                val above = anchorBounds.top - gapPx - popupContentSize.height + shadowPx
                val maxY = (windowSize.height - popupContentSize.height).coerceAtLeast(0)
                val y = if (below <= maxY) below.coerceAtLeast(0) else above.coerceIn(0, maxY)
                return IntOffset(x, y)
            }
        }
    }

    MuseAnimatedAnchoredPopup(
        positionProvider = positionProvider,
        anchorPoint = { anchor, direction ->
            Offset(
                x = (if (alignEnd == (direction == LayoutDirection.Ltr)) anchor.right else anchor.left).toFloat(),
                y = anchor.center.y.toFloat(),
            )
        },
        expanded = expanded,
        onDismissRequest = onDismissRequest,
        properties = properties,
    ) {
        MuseAnchoredMenuPanel(maxHeight, modifier, minWidth, maxWidth, actionRows = focusable, content = content)
    }
}

internal val LocalMuseActionMenu = staticCompositionLocalOf { false }

@Composable
internal fun MuseAnchoredMenuPanel(
    maxHeight: Dp,
    modifier: Modifier = Modifier,
    minWidth: Dp = MuseFloatingMenuSizes.minWidth,
    maxWidth: Dp = MuseFloatingMenuSizes.maxWidth,
    actionRows: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val shape = MuseShapes.anchoredMenu
    val dark = LocalIsDarkTheme.current
    val mainShadow = if (dark) MuseFloatShadow.darkMain else MuseFloatShadow.lightMain
    val edgeShadow = if (dark) MuseFloatShadow.darkEdge else MuseFloatShadow.lightEdge
    Surface(
        modifier = modifier.padding(MuseFloatShadow.popupInset)
            .widthIn(min = minWidth, max = maxWidth)
            .heightIn(max = maxHeight)
            .dropShadow(shape, mainShadow)
            .dropShadow(shape, edgeShadow),
        shape = shape,
        color = colors.surface,
        contentColor = colors.onSurface,
        tonalElevation = MuseElevation.none,
        border = BorderStroke(MuseBorderWidth.hairline, colors.menuOutline),
    ) {
        CompositionLocalProvider(LocalMuseActionMenu provides actionRows, LocalMuseCompactList provides true) {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()).padding(MuseFloatingMenuSizes.contentPadding),
                content = content,
            )
        }
    }
}
