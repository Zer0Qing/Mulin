package io.zer0.muse.ui.common.media

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.util.lerp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.zer0.muse.perf.DataUriImageCache
import io.zer0.muse.ui.theme.MuseAnimation
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MuseShapes
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.lang.ref.WeakReference
import kotlin.math.abs
import kotlin.math.roundToInt

internal val LocalPhotoSendHandoff = compositionLocalOf<PhotoSendHandoff?> { null }

@Composable
internal fun rememberPhotoSendHandoff(conversation: String?, enabled: Boolean = true): PhotoSendHandoff? {
    val reduced = MuseMotion.isReducedMotion()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val ime = WindowInsets.ime
    val duration = MuseMotion.duration(PHOTO_HANDOFF_DURATION_MS)
    val handoff = remember(conversation, enabled, reduced, lifecycle, density, ime, duration) {
        if (conversation == null || !enabled || reduced) return@remember null
        PhotoSendHandoff(scope, duration, lifecycle) { ime.getBottom(density) }
    }
    LifecycleResumeEffect(handoff) {
        onPauseOrDispose { handoff?.cancel() }
    }
    return handoff
}

@Composable
internal fun PhotoSendHandoffHost(
    handoff: PhotoSendHandoff?,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    val hostModifier = if (handoff == null) modifier else modifier.photoHandoffInput(handoff)
    CompositionLocalProvider(LocalPhotoSendHandoff provides handoff) {
        Box(hostModifier) {
            content()
            if (handoff != null) {
                val clip = remember { Path() }
                Canvas(Modifier.matchParentSize()) { handoff.draw(this, clip) }
            }
        }
    }
}

private fun Modifier.photoHandoffInput(handoff: PhotoSendHandoff): Modifier =
    onGloballyPositioned { handoff.host = it }.pointerInput(handoff) {
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                if (event.type == PointerEventType.Press || event.type == PointerEventType.Scroll) handoff.cancel()
            }
        }
    }

internal class PhotoSendHandoff(
    private val scope: CoroutineScope,
    private val durationMillis: Int,
    private val lifecycle: Lifecycle,
    private val imeBottom: () -> Int,
) {
    var host: LayoutCoordinates? = null
    val sources = mutableMapOf<Int, PhotoSendSource>()
    var current by mutableStateOf<PhotoSendTicket?>(null)
        private set
    private var job: Job? = null

    fun capture(images: List<String>): ((String, Deferred<Boolean>?) -> Unit)? {
        cancel()
        if (images.isEmpty() || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return null
        val viewport = host?.takeIf { it.isAttached }?.boundsInWindow() ?: return null
        val captured = (0 until minOf(images.size, PHOTO_HANDOFF_LIMIT)).mapNotNull { index ->
            val source = sources[index]?.takeIf { it.image === images[index] } ?: return@mapNotNull null
            val bounds = boundsOf(source.coordinates) ?: return@mapNotNull null
            val cacheKey = source.cacheKey ?: return@mapNotNull null
            val bitmap = DataUriImageCache.get(cacheKey) ?: return@mapNotNull null
            index to FlyingPhoto(bitmap.asImageBitmap(), bounds, source)
        }.toMap()
        if (captured.isEmpty()) return null
        val ticket = PhotoSendTicket(this, captured, images.size, viewport, imeBottom())
        current = ticket
        job = scope.launch {
            try {
                val committed = withTimeoutOrNull(MuseAnimation.NORMAL_MS.toLong()) {
                    val receipt = ticket.receipt.await()
                    if (receipt != null && !receipt.await()) return@withTimeoutOrNull false
                    ticket.destinationPlaced.await()
                    true
                }
                if (committed != true || !viewportMatches(ticket)) return@launch
                // Leave time for the existing list anchor and visible thumbnail placements to settle.
                withFrameNanos {}
                val start = withFrameNanos { it }
                val destinations = ticket.targets.filterValues { it.ready && !it.rejected && boundsOf(it.coordinates) != null }
                val flying = ticket.photos.keys.intersect(destinations.keys)
                ticket.flying = flying
                if (flying.isNotEmpty()) runFlight(ticket, start)
            } finally {
                if (current === ticket) {
                    current = null
                    job = null
                }
            }
        }
        val attempt = WeakReference(ticket)
        return { id, persisted -> attempt.get()?.accept(id, persisted) }
    }

    private suspend fun runFlight(ticket: PhotoSendTicket, start: Long) {
        val durationNanos = durationMillis * 1_000_000L
        while (ticket.progress < 1f) {
            val elapsed = withFrameNanos { it - start }
            if (!viewportMatches(ticket)) return
            ticket.progress = (elapsed.toFloat() / durationNanos).coerceIn(0f, 1f)
        }
    }

    fun cancel() {
        current = null
        job?.cancel()
        job = null
    }

    fun viewportMatches(ticket: PhotoSendTicket): Boolean {
        val coordinates = host ?: return false
        return coordinates.isAttached && ticket.imeBottom == imeBottom() &&
            ticket.viewport == coordinates.boundsInWindow()
    }

    fun boundsOf(tile: LayoutCoordinates?): Rect? {
        val parent = host ?: return null
        if (!parent.isAttached || tile == null || !tile.isAttached ||
            parent.findRootCoordinates() !== tile.findRootCoordinates()
        ) return null
        val visible = tile.boundsInWindow()
        val width = tile.size.width
        val height = tile.size.height
        if (visible.isEmpty || abs(visible.width - width) > 1f || abs(visible.height - height) > 1f) return null
        val bounds = parent.localBoundingBoxOf(tile, clipBounds = false)
        return bounds.takeIf {
            abs(it.width - width) <= 1f && abs(it.height - height) <= 1f &&
                it.left >= 0f && it.top >= 0f && it.right <= parent.size.width && it.bottom <= parent.size.height
        }
    }

    fun draw(scope: DrawScope, clip: Path) = with(scope) {
        val ticket = current ?: return@with
        if (ticket.messageId == null || !viewportMatches(ticket)) return@with
        // Paint the back cards first so their final insets match the collapsed gallery.
        for (index in PHOTO_HANDOFF_LIMIT - 1 downTo 0) {
            val photo = ticket.photos[index] ?: continue
            val flying = ticket.flying
            val destination = ticket.targets[index]
            if (destination?.rejected == true) continue
            if (flying == null) {
                if (photo.source.coordinates?.isAttached != true) {
                    drawPhoto(photo, photo.bounds, null, 0f, clip)
                }
                continue
            }
            if (index !in flying || destination == null) continue
            val destinationBounds = boundsOf(destination.coordinates) ?: continue
            val progress = ticket.fraction(index)
            if (progress < 1f) drawPhoto(photo, destinationBounds, destination, progress, clip)
        }
    }
}

internal class PhotoSendSource(val image: String, model: String) {
    val cacheKey = embeddedChatImageModel(model)?.let(DataUriImageCache::keyOf)
    var coordinates by mutableStateOf<LayoutCoordinates?>(null)
}

internal class PhotoSendTarget(val fitsFrame: Boolean, val shape: CornerBasedShape) {
    var coordinates: LayoutCoordinates? = null
    var ready = false
    var rejected by mutableStateOf(false)
}

internal class PhotoSendTicket(
    val owner: PhotoSendHandoff,
    val photos: Map<Int, FlyingPhoto>,
    val count: Int,
    val viewport: Rect,
    val imeBottom: Int,
) {
    var messageId by mutableStateOf<String?>(null)
        private set
    val receipt = CompletableDeferred<Deferred<Boolean>?>()
    val destinationPlaced = CompletableDeferred<Unit>()
    val targets = mutableStateMapOf<Int, PhotoSendTarget>()
    var progress by mutableFloatStateOf(0f)
    var flying by mutableStateOf<Set<Int>?>(null)

    fun accept(id: String, persisted: Deferred<Boolean>? = null) {
        if (owner.current !== this || messageId != null) return
        messageId = id
        receipt.complete(persisted)
    }

    fun placeTarget(target: PhotoSendTarget, coordinates: LayoutCoordinates) {
        target.coordinates = coordinates
        // A visible edge tile must stay with its message when it is later scrolled fully into view.
        if (owner.boundsOf(coordinates) == null) target.rejected = true
        targetReady(target)
    }

    fun targetReady(target: PhotoSendTarget) {
        if (target.ready && !target.rejected && owner.boundsOf(target.coordinates) != null) {
            destinationPlaced.complete(Unit)
        }
    }

    fun fraction(index: Int): Float = photoHandoffFraction(progress, index)

    fun showTarget(index: Int, target: PhotoSendTarget): Boolean {
        if (index !in photos || target.rejected || !owner.viewportMatches(this) ||
            owner.boundsOf(target.coordinates) == null
        ) return true
        val measured = flying ?: return false
        return index !in measured || fraction(index) >= 1f
    }
}

internal class FlyingPhoto(val bitmap: ImageBitmap, val bounds: Rect, val source: PhotoSendSource)

private fun DrawScope.drawPhoto(
    photo: FlyingPhoto,
    destinationBounds: Rect,
    target: PhotoSendTarget?,
    progress: Float,
    clip: Path,
) {
    val bounds = lerp(photo.bounds, destinationBounds, progress)
    val sourceRadius = MuseShapes.medium.topStart.toPx(bounds.size, this)
    val targetRadius = target?.shape?.topStart?.toPx(bounds.size, this) ?: sourceRadius
    clip.reset()
    clip.addRoundRect(RoundRect(bounds, CornerRadius(lerp(sourceRadius, targetRadius, progress))))
    val x = bounds.width / photo.bitmap.width
    val y = bounds.height / photo.bitmap.height
    val crop = maxOf(x, y)
    val scale = if (target?.fitsFrame == true) lerp(crop, minOf(x, y), progress) else crop
    val width = (photo.bitmap.width * scale).roundToInt().coerceAtLeast(1)
    val height = (photo.bitmap.height * scale).roundToInt().coerceAtLeast(1)
    val offset = bounds.center - Offset(width / 2f, height / 2f)
    clipPath(clip) {
        drawImage(
            image = photo.bitmap,
            dstOffset = IntOffset(offset.x.roundToInt(), offset.y.roundToInt()),
            dstSize = IntSize(width, height),
        )
    }
}
