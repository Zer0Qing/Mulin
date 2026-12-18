package io.zer0.muse.ui.memory

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import io.zer0.muse.ui.theme.MuseAnimation
import kotlin.math.abs

internal const val CONSTELLATION_MIN_ZOOM = 0.35f
internal const val CONSTELLATION_MAX_ZOOM = 3.2f
private const val FOCUS_ZOOM = 1.25f
private const val FOCUS_VIEWPORT_FRACTION = 0.42f
private const val MAX_FOCUS_BOOKMARKS = 24
private const val RELATION_START_MS = 80
private const val MAX_TRACED_EDGES = 12

// 平移以视口中心为原点，调整窗口大小后仍能恢复同一处画布坐标。
internal data class ConstellationPose(
    val zoom: Float = 1f,
    val pan: Offset = Offset.Zero,
) {
    fun transform(pivot: Offset, drag: Offset, zoomChange: Float): ConstellationPose {
        val nextZoom = (zoom * zoomChange).coerceIn(CONSTELLATION_MIN_ZOOM, CONSTELLATION_MAX_ZOOM)
        return ConstellationPose(nextZoom, pivot + (pan - pivot) * (nextZoom / zoom) + drag)
    }

    fun interpolate(target: ConstellationPose, progress: Float): ConstellationPose =
        ConstellationPose(zoom + (target.zoom - zoom) * progress, interpolateOffset(pan, target.pan, progress))
}

internal data class ConstellationBookmark(val nodeId: Long?, val pose: ConstellationPose)

internal class ConstellationFocusTrail {
    private val bookmarks = ArrayDeque<ConstellationBookmark>()
    var nodeId: Long? = null
        private set

    fun select(id: Long, pose: ConstellationPose) {
        if (id == nodeId) return
        if (bookmarks.size == MAX_FOCUS_BOOKMARKS) bookmarks.removeAt(1)
        bookmarks.addLast(ConstellationBookmark(nodeId, pose))
        nodeId = id
    }

    fun previous(visibleNodes: Set<Long>): ConstellationBookmark? = bookmarks.getOrNull(previousIndex(visibleNodes))

    fun back(visibleNodes: Set<Long>): ConstellationBookmark? {
        val index = previousIndex(visibleNodes)
        val restore = bookmarks.getOrNull(index) ?: return null
        repeat(bookmarks.size - index) { bookmarks.removeLast() }
        nodeId = restore.nodeId
        return restore
    }

    private fun previousIndex(visibleNodes: Set<Long>): Int = bookmarks.indexOfLast { it.nodeId == null || it.nodeId in visibleNodes }

    fun clear() {
        bookmarks.clear()
        nodeId = null
    }
}

internal data class ConstellationNeighborhood(
    val nodeIds: Set<Long>,
    val edges: List<MemoryGraphEdge>,
) {
    val traceEdges: Boolean get() = edges.size <= MAX_TRACED_EDGES
}

internal fun constellationNeighborhood(nodeId: Long, visibleNodes: Set<Long>, edges: List<MemoryGraphEdge>): ConstellationNeighborhood {
    val nodeIds = mutableSetOf(nodeId)
    val incident = edges.filter { edge ->
        val neighbor = when (nodeId) {
            edge.sourceFactId -> edge.targetFactId
            edge.targetFactId -> edge.sourceFactId
            else -> nodeId
        }
        (neighbor != nodeId && neighbor in visibleNodes).also { include ->
            if (include) nodeIds.add(neighbor)
        }
    }
    return ConstellationNeighborhood(nodeIds, incident)
}

internal fun constellationFocusPose(selected: Offset, neighbors: Iterable<Offset>, viewport: Size, currentZoom: Float): ConstellationPose {
    var farthestX = 1f
    var farthestY = 1f
    for (neighbor in neighbors) {
        farthestX = maxOf(farthestX, abs(neighbor.x - selected.x))
        farthestY = maxOf(farthestY, abs(neighbor.y - selected.y))
    }
    val zoom = minOf(
        maxOf(currentZoom, FOCUS_ZOOM),
        viewport.width * FOCUS_VIEWPORT_FRACTION / farthestX,
        viewport.height * FOCUS_VIEWPORT_FRACTION / farthestY,
    ).coerceIn(CONSTELLATION_MIN_ZOOM, CONSTELLATION_MAX_ZOOM)
    return ConstellationPose(zoom, selected * -zoom)
}

internal data class ConstellationProgress(val camera: Float, val ring: Float, val relations: Float)

internal fun constellationFocusProgress(fraction: Float): ConstellationProgress {
    val elapsed = fraction * MuseAnimation.ENTER_MS
    val ring = (elapsed / MuseAnimation.FAST_MS).coerceIn(0f, 1f)
    val relations = ((elapsed - RELATION_START_MS) / (MuseAnimation.ENTER_MS - RELATION_START_MS)).coerceIn(0f, 1f)
    return ConstellationProgress(
        camera = MuseAnimation.Emphasized.transform(fraction),
        ring = MuseAnimation.EaseOutCubic.transform(ring),
        relations = MuseAnimation.Standard.transform(relations),
    )
}

internal data class ConstellationArc(val start: Offset, val control: Offset, val end: Offset) {
    fun intersects(viewport: Size, margin: Float): Boolean =
        maxOf(start.x, control.x, end.x) >= -margin && minOf(start.x, control.x, end.x) <= viewport.width + margin &&
            maxOf(start.y, control.y, end.y) >= -margin && minOf(start.y, control.y, end.y) <= viewport.height + margin

    fun reveal(progress: Float, fromTarget: Boolean): ConstellationArc {
        val from = if (fromTarget) end else start
        val to = if (fromTarget) start else end
        val first = interpolateOffset(from, control, progress)
        val second = interpolateOffset(control, to, progress)
        return ConstellationArc(from, first, interpolateOffset(first, second, progress))
    }
}

private fun interpolateOffset(start: Offset, end: Offset, progress: Float): Offset = start + (end - start) * progress

internal class ConstellationHits {
    val labels = mutableListOf<ScreenLabelBox>()
    val stars = mutableMapOf<Long, Offset>()

    fun clear() {
        labels.clear()
        stars.clear()
    }

    fun nodeAt(point: Offset, radius: Float, allowed: Set<Long>?): Long? {
        val label = labels.lastOrNull { box ->
            (allowed == null || box.id in allowed) && point.x in box.left..box.right && point.y in box.top..box.bottom
        }
        if (label != null) return label.id

        var distanceSquared = radius * radius
        var closest: Long? = null
        for ((id, position) in stars) {
            if (allowed != null && id !in allowed) continue
            val delta = point - position
            val squared = delta.x * delta.x + delta.y * delta.y
            if (squared <= distanceSquared) {
                distanceSquared = squared
                closest = id
            }
        }
        return closest
    }
}
