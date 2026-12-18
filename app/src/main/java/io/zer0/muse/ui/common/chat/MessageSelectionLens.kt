package io.zer0.muse.ui.common.chat

import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.Window
import android.view.WindowManager
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import io.zer0.muse.ui.common.findActivity
import io.zer0.muse.ui.theme.AccentSlateDark
import io.zer0.muse.ui.theme.AccentSlateLight
import io.zer0.muse.ui.theme.LocalIsDarkTheme
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseElevation
import kotlinx.coroutines.flow.conflate
import kotlin.math.roundToInt
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine

/** SelectionContainer 和 BasicTextField 在 Android 9 起自行跟踪选区及两个手柄。 */
@Composable
internal fun MessageSelectionLens(content: @Composable (Modifier) -> Unit) {
    val dark = LocalIsDarkTheme.current
    val colors = remember(dark) {
        val handle = if (dark) AccentSlateDark else AccentSlateLight
        TextSelectionColors(handle, handle.copy(alpha = if (dark) 0.46f else 0.38f))
    }
    CompositionLocalProvider(LocalTextSelectionColors provides colors) {
        MessageSelectionToolbar {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) content(Modifier)
            else LegacySelectionLens(content)
        }
    }
}

internal fun selectionLensPosition(point: IntOffset, window: IntSize, lens: IntSize, gap: Int): IntOffset {
    val above = point.y - lens.height - gap
    val top = if (above >= 0) above else point.y + gap
    return IntOffset(
        (point.x - lens.width / 2).coerceIn(0, (window.width - lens.width).coerceAtLeast(0)),
        top.coerceIn(0, (window.height - lens.height).coerceAtLeast(0)),
    )
}

/** 仅在旧系统长按时提取手指下的一小块画面，独立窗口不会被下一帧采样。 */
@Composable
private fun LegacySelectionLens(content: @Composable (Modifier) -> Unit) {
    val view = LocalView.current
    val window = (view.parent as? DialogWindowProvider)?.window ?: view.context.findActivity()?.window
    var origin by remember { mutableStateOf(Offset.Zero) }
    var touch by remember { mutableStateOf<Offset?>(null) }
    val track = Modifier.onGloballyPositioned { origin = it.positionInWindow() }
        .pointerInput(window) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Final)
                if (down.isConsumed || (down.type != PointerType.Touch && down.type != PointerType.Stylus)) return@awaitEachGesture
                val start = awaitLongPressOrCancellation(down.id) ?: return@awaitEachGesture
                try {
                    touch = start.position
                    while (true) {
                        val next = awaitPointerEvent(PointerEventPass.Final).changes.singleOrNull() ?: break
                        if (!next.pressed || next.id != down.id) break
                        touch = next.position
                    }
                } finally {
                    touch = null
                }
            }
        }
    content(track)
    val point = touch ?: return
    if (window == null || !view.hasWindowFocus() || window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0) return
    SelectionLensPopup(window, point + origin)
}

private class LensPosition(private val position: IntOffset) : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ): IntOffset = position
}

private val lensWidth = 100.dp
private val lensHeight = 64.dp

@Composable
private fun SelectionLensPopup(window: Window, point: Offset) {
    val bounds = IntSize(window.decorView.width, window.decorView.height)
    val density = LocalDensity.current
    val size = with(density) { IntSize(lensWidth.roundToPx(), lensHeight.roundToPx()) }
    val center = IntOffset(point.x.roundToInt(), point.y.roundToInt())
    if (bounds.width < size.width || bounds.height < size.height ||
        center.x !in 0 until bounds.width || center.y !in 0 until bounds.height) return
    val position = selectionLensPosition(center, bounds, size, with(density) { 28.dp.roundToPx() })
    var bitmap by remember(window) { mutableStateOf<Bitmap?>(null) }
    val latest = rememberUpdatedState(center)
    LaunchedEffect(window, bounds, size) {
        snapshotFlow { latest.value }.conflate().collect { target ->
            withFrameNanos { }
            bitmap = sampleText(window, bounds, target, size)
        }
    }
    val image = bitmap ?: return
    Popup(
        popupPositionProvider = remember(position) { LensPosition(position) },
        properties = PopupProperties(focusable = false, dismissOnClickOutside = false),
    ) {
        Image(
            bitmap = image.asImageBitmap(),
            contentDescription = null,
            modifier = Modifier.size(lensWidth, lensHeight).shadow(MuseElevation.high, CircleShape).clip(CircleShape)
                .border(MuseBorderWidth.medium, androidx.compose.material3.MaterialTheme.colorScheme.surface, CircleShape),
        )
    }
}

private suspend fun sampleText(window: Window, bounds: IntSize, center: IntOffset, size: IntSize): Bitmap? {
    if (!window.decorView.hasWindowFocus() || window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0) return null
    val w = (size.width / 1.55f).roundToInt()
    val h = (size.height / 1.55f).roundToInt()
    val x = (center.x - w / 2).coerceIn(0, bounds.width - w)
    val y = (center.y - h / 2).coerceIn(0, bounds.height - h)
    val image = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    return suspendCancellableCoroutine { continuation ->
        try {
            PixelCopy.request(window, Rect(x, y, x + w, y + h), image, { result ->
                continuation.resume(image.takeIf { result == PixelCopy.SUCCESS })
            }, Handler(Looper.getMainLooper()))
        } catch (error: IllegalArgumentException) {
            io.zer0.common.Logger.w("SelectionLens", "Window surface unavailable", error)
            continuation.resume(null)
        }
    }
}
