package io.zer0.muse.ui.common.chat

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.contextmenu.data.TextContextMenuItem
import androidx.compose.foundation.text.contextmenu.data.TextContextMenuSession
import androidx.compose.foundation.text.contextmenu.provider.LocalTextContextMenuToolbarProvider
import androidx.compose.foundation.text.contextmenu.provider.TextContextMenuDataProvider
import androidx.compose.foundation.text.contextmenu.provider.TextContextMenuProvider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import io.zer0.muse.ui.common.form.MuseTextAction
import io.zer0.muse.ui.theme.MuseElevation
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.pill
import kotlinx.coroutines.CompletableDeferred
import kotlin.math.roundToInt

/** 跟随选区会话取消立即移除菜单，避免系统浮动工具栏的退出动画遮住手柄放大镜。 */
private class SelectionMenu : TextContextMenuProvider {
    class Session(val data: TextContextMenuDataProvider) : TextContextMenuSession {
        val closed = CompletableDeferred<Unit>()
        override fun close() { closed.complete(Unit) }
    }

    var current by mutableStateOf<Session?>(null)
        private set

    override suspend fun showTextContextMenu(dataProvider: TextContextMenuDataProvider) {
        current?.close()
        val session = Session(dataProvider)
        current = session
        try {
            session.closed.await()
        } finally {
            if (current === session) current = null
        }
    }
}

private class SelectionMenuPosition(
    private val center: Int,
    private val top: Int,
    private val bottom: Int,
    private val gap: Int,
) : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ): IntOffset {
        val above = top - gap - popupContentSize.height
        val below = bottom + gap
        val maxY = (windowSize.height - popupContentSize.height).coerceAtLeast(0)
        return IntOffset(
            (center - popupContentSize.width / 2).coerceIn(0, (windowSize.width - popupContentSize.width).coerceAtLeast(0)),
            (if (above >= 0 || below > maxY) above else below).coerceIn(0, maxY),
        )
    }
}

@Composable
internal fun MessageSelectionToolbar(content: @Composable () -> Unit) {
    if (LocalTextContextMenuToolbarProvider.current != null) {
        content()
        return
    }
    val menu = remember { SelectionMenu() }
    var coordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    CompositionLocalProvider(LocalTextContextMenuToolbarProvider provides menu) {
        Box(Modifier.onGloballyPositioned { coordinates = it }, propagateMinConstraints = true) {
            content()
            val session = menu.current ?: return@Box
            val anchor = coordinates?.takeIf { it.isAttached } ?: return@Box
            val items = session.data.data().components.filterIsInstance<TextContextMenuItem>()
            if (items.isEmpty()) return@Box
            val bounds = session.data.contentBounds(anchor).translate(anchor.positionInWindow())
            val position = SelectionMenuPosition(
                bounds.center.x.roundToInt(), bounds.top.roundToInt(), bounds.bottom.roundToInt(),
                with(LocalDensity.current) { MuseSpacing.sm.roundToPx() },
            )
            Popup(
                popupPositionProvider = position,
                properties = PopupProperties(focusable = false, dismissOnClickOutside = false),
            ) {
                Surface(
                    modifier = Modifier.testTag("message-selection-menu"),
                    shape = MuseShapes.pill,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    shadowElevation = MuseElevation.high,
                ) {
                    Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = MuseSpacing.sm)) {
                        items.forEach { action ->
                            MuseTextAction(text = action.label, onClick = { action.onClick(session) })
                        }
                    }
                }
            }
        }
    }
}
