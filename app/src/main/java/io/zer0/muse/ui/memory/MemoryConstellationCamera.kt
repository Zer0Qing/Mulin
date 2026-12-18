package io.zer0.muse.ui.memory

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import io.zer0.muse.ui.theme.MuseAnimation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

internal data class ConstellationFrame(
    val pose: ConstellationPose = ConstellationPose(),
    val ring: Float = 1f,
    val relations: Float = 1f,
)

internal class ConstellationBackPreview(
    val origin: ConstellationFrame,
    val resumeAt: ConstellationPose,
)

internal class ConstellationCamera(private val scope: CoroutineScope) {
    var frame by mutableStateOf(ConstellationFrame())
        private set

    private var movement: Job? = null
    private var destination: ConstellationPose? = null
    private var backPreview: ConstellationBackPreview? = null

    fun moveTo(target: ConstellationPose, durationMillis: Int, revealRelations: Boolean = false) {
        val origin = frame
        val settled = ConstellationFrame(target)
        stop()
        if (durationMillis <= 0 || (origin == settled && !revealRelations)) {
            frame = settled
            return
        }
        if (revealRelations) frame = ConstellationFrame(origin.pose, ring = 0f, relations = 0f)
        destination = target
        movement = scope.launch {
            val start = withFrameNanos { it }
            var fraction = 0f
            while (fraction < 1f) {
                fraction = withFrameNanos { now -> ((now - start) / (durationMillis * 1_000_000f)).coerceIn(0f, 1f) }
                frame = if (revealRelations) {
                    val progress = constellationFocusProgress(fraction)
                    ConstellationFrame(origin.pose.interpolate(target, progress.camera), progress.ring, progress.relations)
                } else {
                    val progress = MuseAnimation.Standard.transform(fraction)
                    ConstellationFrame(
                        origin.pose.interpolate(target, progress),
                        ring = origin.ring + (1f - origin.ring) * progress,
                        relations = origin.relations + (1f - origin.relations) * progress,
                    )
                }
            }
            frame = settled
            destination = null
            movement = null
        }
    }

    fun snapTo(pose: ConstellationPose) {
        stop()
        frame = ConstellationFrame(pose)
    }

    fun finish() = snapTo(destination ?: backPreview?.resumeAt ?: frame.pose)

    fun beginBack(): ConstellationBackPreview {
        val preview = ConstellationBackPreview(frame, destination ?: frame.pose)
        stop()
        backPreview = preview
        return preview
    }

    fun seekBack(preview: ConstellationBackPreview, bookmark: ConstellationBookmark, progress: Float) {
        if (backPreview !== preview) return
        val fraction = progress.coerceIn(0f, 1f)
        frame = ConstellationFrame(
            preview.origin.pose.interpolate(bookmark.pose, fraction),
            ring = if (bookmark.nodeId == null) preview.origin.ring * (1f - fraction) else preview.origin.ring,
            relations = preview.origin.relations * (1f - fraction),
        )
    }

    fun isBackActive(preview: ConstellationBackPreview): Boolean = backPreview === preview

    fun cancelBack(preview: ConstellationBackPreview, durationMillis: Int) {
        if (isBackActive(preview)) moveTo(preview.resumeAt, durationMillis)
    }

    private fun stop() {
        movement?.cancel()
        movement = null
        destination = null
        backPreview = null
    }
}
