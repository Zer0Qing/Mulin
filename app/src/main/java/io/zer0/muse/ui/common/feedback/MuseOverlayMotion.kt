package io.zer0.muse.ui.common.feedback

import android.view.View
import android.view.WindowManager
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import io.zer0.muse.ui.theme.MuseAnimation
import io.zer0.muse.ui.theme.MuseMotion
import kotlinx.coroutines.launch

private const val MENU_CLOSED_SCALE = 0.94f

private val exitingPopupProperties = PopupProperties(
    flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
    inheritSecurePolicy = true,
    dismissOnBackPress = false,
    dismissOnClickOutside = false,
    excludeFromSystemGesture = false,
)

internal fun popupTransformOrigin(popupOffset: IntOffset, popupSize: IntSize, anchor: Offset): TransformOrigin = TransformOrigin(
    pivotFractionX = ((anchor.x - popupOffset.x) / popupSize.width.coerceAtLeast(1)).coerceIn(0f, 1f),
    pivotFractionY = ((anchor.y - popupOffset.y) / popupSize.height.coerceAtLeast(1)).coerceIn(0f, 1f),
)

@Composable
internal fun MuseAnimatedAnchoredPopup(
    positionProvider: PopupPositionProvider,
    anchorPoint: (IntRect, LayoutDirection) -> Offset,
    onDismissRequest: () -> Unit,
    properties: PopupProperties,
    expanded: Boolean? = null,
    content: @Composable () -> Unit,
) {
    val open = expanded ?: true
    val reduced = MuseMotion.isReducedMotion()
    val latestExpanded = rememberUpdatedState(open)
    val progress = remember { Animatable(0f) }
    val shown by remember(progress) { derivedStateOf { progress.value > 0f } }
    val enter = MuseMotion.tween<Float>(MuseAnimation.FAST_NORMAL_MS, easing = MuseAnimation.EaseOutCubic)
    val exit = MuseMotion.tween<Float>(MuseAnimation.FAST_MS, easing = MuseAnimation.EaseInCubic)
    val present = open || properties.focusable && !reduced && shown
    LaunchedEffect(open, reduced, properties.focusable) {
        val target = if (open) 1f else 0f
        if (reduced || !open && !properties.focusable) {
            progress.snapTo(target)
        } else if (progress.value != target) {
            progress.animateTo(target, if (open) enter else exit)
        }
    }
    if (!present) return

    val origin = remember { mutableStateOf(TransformOrigin.Center) }
    val latestAnchor = rememberUpdatedState(anchorPoint)
    val positioned = remember(positionProvider) {
        object : PopupPositionProvider {
            override fun calculatePosition(
                anchorBounds: IntRect,
                windowSize: IntSize,
                layoutDirection: LayoutDirection,
                popupContentSize: IntSize,
            ): IntOffset {
                val position = positionProvider.calculatePosition(anchorBounds, windowSize, layoutDirection, popupContentSize)
                origin.value = popupTransformOrigin(position, popupContentSize, latestAnchor.value(anchorBounds, layoutDirection))
                return position
            }
        }
    }
    Popup(
        popupPositionProvider = positioned,
        onDismissRequest = if (open) onDismissRequest else null,
        properties = if (open) properties else exitingPopupProperties,
    ) {
        MuseOverlayWindowExit(animate = expanded == null)
        val view = LocalView.current
        val originalAccessibility = remember(view) { view.importantForAccessibility }
        SideEffect {
            view.importantForAccessibility = if (open) originalAccessibility else View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }
        Box(
            modifier = Modifier
                .then(if (open) Modifier else Modifier.clearAndSetSemantics {})
                .ignoreExitingPopupInput(latestExpanded)
                .graphicsLayer {
                    val value = if (reduced) 1f else progress.value
                    alpha = value
                    scaleX = MENU_CLOSED_SCALE + (1f - MENU_CLOSED_SCALE) * value
                    scaleY = scaleX
                    transformOrigin = origin.value
                },
        ) { content() }
    }
}

// 退场时停止接收新事件，已命中的指针也不能继续触发操作。
private fun Modifier.ignoreExitingPopupInput(expanded: State<Boolean>): Modifier = onPreviewKeyEvent { !expanded.value }
    .pointerInput(expanded) {
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                if (!expanded.value) event.changes.forEach { it.consume() }
            }
        }
    }

/** 手势只预览关闭。提交手势立即调用宿主，取消手势从当前进度恢复。 */
@Composable
internal fun rememberMuseModalOpenness(
    enterDuration: Int,
    backEnabled: Boolean,
    onBack: () -> Unit,
    canPreviewBack: () -> Boolean = { true },
    animate: Boolean = true,
): State<Float> {
    val reduced = MuseMotion.isReducedMotion() || !animate
    val latestReduced by rememberUpdatedState(reduced)
    val openness = remember { Animatable(if (reduced) 1f else 0f) }
    val latestBack by rememberUpdatedState(onBack)
    val latestPreview by rememberUpdatedState(canPreviewBack)
    val scope = rememberCoroutineScope()
    val enter = MuseMotion.tween<Float>(enterDuration, easing = MuseAnimation.EaseOutCubic)
    val restore = MuseMotion.tween<Float>(MuseAnimation.FAST_NORMAL_MS, easing = MuseAnimation.EaseOutCubic)
    LaunchedEffect(reduced) {
        if (reduced) openness.snapTo(1f) else if (openness.value != 1f) openness.animateTo(1f, enter)
    }
    PredictiveBackHandler(enabled = backEnabled) { events ->
        var start: Float? = null
        try {
            events.collect { event ->
                if (!latestReduced && latestPreview()) {
                    val from = start ?: openness.value.also { start = it }
                    openness.snapTo(from * (1f - event.progress.coerceIn(0f, 1f)))
                } else if (start != null) {
                    start = null
                    openness.snapTo(1f)
                }
            }
            latestBack()
        } finally {
            if (start != null && !latestReduced) {
                scope.launch { openness.animateTo(1f, restore) }
            }
        }
    }
    return openness.asState()
}
