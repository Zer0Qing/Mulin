package io.zer0.muse.ui.common.media

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntSize
import androidx.lifecycle.compose.LifecycleResumeEffect
import io.zer0.muse.R
import io.zer0.muse.ui.chat.SmartImage
import io.zer0.muse.ui.common.form.MuseTextAction
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.theme.MuseAnimation
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

internal fun imagePreviewPanLimits(viewport: IntSize, intrinsic: IntSize, scale: Float): Offset {
    if (viewport.width <= 0 || viewport.height <= 0 || scale <= 1f) return Offset.Zero
    val image = intrinsic.takeIf { it.width > 0 && it.height > 0 } ?: viewport
    val fit = minOf(viewport.width.toFloat() / image.width, viewport.height.toFloat() / image.height)
    return Offset(
        ((image.width * fit * scale - viewport.width) / 2f).coerceAtLeast(0f),
        ((image.height * fit * scale - viewport.height) / 2f).coerceAtLeast(0f),
    )
}

private fun Offset.clampPan(limits: Offset) = Offset(
    x.coerceIn(-limits.x, limits.x),
    y.coerceIn(-limits.y, limits.y),
)

private fun Offset.zoomAround(anchor: Offset, scaleChange: Float) = anchor + (this - anchor) * scaleChange

@Composable
internal fun ZoomableImage(
    model: String,
    contentDescription: String,
    active: Boolean,
    onSingleTap: () -> Unit,
    onPreviewError: () -> Unit,
) {
    var attempt by remember(model) { mutableIntStateOf(0) }
    var intrinsic by remember(model, attempt) { mutableStateOf<IntSize?>(null) }
    var failed by remember(model, attempt) { mutableStateOf(false) }
    var scale by rememberSaveable(model) { mutableFloatStateOf(1f) }
    var offsetX by rememberSaveable(model) { mutableFloatStateOf(0f) }
    var offsetY by rememberSaveable(model) { mutableFloatStateOf(0f) }
    var viewport by remember { mutableStateOf(IntSize.Zero) }
    var animation by remember(model) { mutableStateOf<Job?>(null) }
    val scope = rememberCoroutineScope()
    val click by rememberUpdatedState(onSingleTap)
    val doubleTapSpec = MuseMotion.tween<Float>(durationMillis = MuseAnimation.SLOW_MS, easing = FastOutSlowInEasing)
    val zoomSpec by rememberUpdatedState(doubleTapSpec)
    val ready = intrinsic != null
    val zoomed by remember(model) { derivedStateOf { scale > 1.05f } }
    val zoomAction = stringResource(if (zoomed) R.string.image_preview_reset_zoom else R.string.image_preview_enlarge)
    LifecycleResumeEffect(model) {
        onPauseOrDispose { animation?.cancel() }
    }
    LaunchedEffect(active) { if (!active) animation?.cancel() }

    fun toggleZoom(position: Offset) {
        animation?.cancel()
        animation = scope.launch {
            val initialScale = scale
            val targetScale = if (scale > 1.05f) 1f else 2.5f
            val initialPan = Offset(offsetX, offsetY)
            val anchor = position - Offset(viewport.width / 2f, viewport.height / 2f)
            val targetPan = initialPan.zoomAround(anchor, targetScale / initialScale)
                .clampPan(imagePreviewPanLimits(viewport, intrinsic ?: viewport, targetScale))
            Animatable(0f).animateTo(1f, animationSpec = zoomSpec) {
                scale = initialScale + (targetScale - initialScale) * value
                val pan = (initialPan + (targetPan - initialPan) * value)
                    .clampPan(imagePreviewPanLimits(viewport, intrinsic ?: viewport, scale))
                offsetX = pan.x
                offsetY = pan.y
            }
        }
    }

    LaunchedEffect(viewport, intrinsic) {
        val dimensions = intrinsic ?: return@LaunchedEffect
        animation?.cancel()
        val bounded = Offset(offsetX, offsetY).clampPan(imagePreviewPanLimits(viewport, dimensions, scale))
        offsetX = bounded.x
        offsetY = bounded.y
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .clipToBounds()
            .onSizeChanged { viewport = it }
            .semantics(mergeDescendants = true) {
                if (ready && active) {
                    onClick {
                        click()
                        true
                    }
                    customActions = listOf(
                        CustomAccessibilityAction(zoomAction) {
                            toggleZoom(Offset(viewport.width / 2f, viewport.height / 2f))
                            true
                        },
                    )
                }
            }
            .pointerInput(model, ready) {
                if (!ready) return@pointerInput
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    var claimed = false
                    do {
                        val event = awaitPointerEvent()
                        val zoom = event.calculateZoom()
                        val pan = event.calculatePan()
                        val isPinching = event.changes.count { it.pressed } >= 2
                        if (!claimed && !isPinching && event.changes.any { it.isConsumed && it.previousPosition != it.position }) break
                        if (isPinching || scale > 1.01f && pan != Offset.Zero) {
                            animation?.cancel()
                            val targetScale = (scale * zoom).coerceIn(1f, 5f)
                            val anchor = event.calculateCentroid(useCurrent = false) - Offset(viewport.width / 2f, viewport.height / 2f)
                            val moved = Offset(offsetX, offsetY).zoomAround(anchor, targetScale / scale) + pan
                            val bounded = moved.clampPan(imagePreviewPanLimits(viewport, intrinsic ?: viewport, targetScale))
                            if (!claimed && !isPinching && passPanToPager(pan.x, pan.y, offsetX, bounded.x)) continue
                            claimed = true
                            scale = targetScale
                            offsetX = bounded.x
                            offsetY = bounded.y
                            event.changes.forEach { if (it.positionChanged()) it.consume() }
                        }
                    } while (event.changes.any { it.pressed })
                }
            }
            .pointerInput(model, ready) {
                if (!ready) return@pointerInput
                detectTapGestures(
                    onTap = { click() },
                    onDoubleTap = ::toggleZoom,
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        key(model, attempt) {
            SmartImage(
                model = model,
                contentDescription = contentDescription,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        alpha = if (ready) 1f else 0f
                        scaleX = scale
                        scaleY = scale
                        translationX = offsetX
                        translationY = offsetY
                    },
                contentScale = ContentScale.Fit,
                onImageReady = { intrinsic = it },
                onImageError = {
                    failed = true
                    onPreviewError()
                },
            )
        }
        if (!ready) {
            ImagePreviewStatus(
                loading = !failed,
                onRetry = if (failed) ({ attempt++ }) else null,
            )
        }
    }
}

@Composable
internal fun ImagePreviewStatus(loading: Boolean = false, onRetry: (() -> Unit)? = null) {
    Surface(
        shape = MuseShapes.large,
        modifier = Modifier.padding(MuseSpacing.lg),
    ) {
        Column(
            modifier = Modifier.padding(MuseSpacing.md),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
        ) {
            if (loading) MuseSpinner()
            Text(
                text = stringResource(if (loading) R.string.media_studio_preview_loading else R.string.image_preview_load_failed),
                textAlign = TextAlign.Center,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
            if (onRetry != null) {
                MuseTextAction(text = stringResource(R.string.common_retry), onClick = onRetry)
            }
        }
    }
}
