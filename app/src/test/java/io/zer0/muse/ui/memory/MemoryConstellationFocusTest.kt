package io.zer0.muse.ui.memory

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MemoryConstellationFocusTest {
    @Test
    fun neighborhoodContainsOnlyExistingIncidentEdgesWithVisibleEndpoints() {
        val outgoing = edge(1, 10, 20)
        val incoming = edge(2, 30, 10)
        val neighborsOnly = edge(3, 20, 30)
        val missingEndpoint = edge(4, 10, 99)
        val unrelated = edge(5, 30, 40)
        val self = edge(6, 10, 10)

        val focus = constellationNeighborhood(
            nodeId = 10,
            visibleNodes = setOf(10, 20, 30, 40),
            edges = listOf(outgoing, incoming, neighborsOnly, missingEndpoint, unrelated, self),
        )

        assertEquals(setOf(10L, 20L, 30L), focus.nodeIds)
        assertEquals(listOf(outgoing, incoming), focus.edges)
        val isolated = constellationNeighborhood(40, setOf(10, 40), listOf(outgoing, unrelated))
        assertEquals(setOf(40L), isolated.nodeIds)
        assertTrue(isolated.edges.isEmpty())
    }

    @Test
    fun denseNeighborhoodRetainsRelationsAndSkipsTracingEachCurve() {
        val edges = (2L..21L).map { edge(it, 1L, it) }
        val focus = constellationNeighborhood(1L, (1L..21L).toSet(), edges)

        assertEquals(edges, focus.edges)
        assertFalse(focus.traceEdges)
    }

    @Test
    fun backRestoresPanZoomAndEarlierFocusAndSkipsRemovedNodes() {
        val trail = ConstellationFocusTrail()
        val overview = ConstellationPose(0.6f, Offset(-105f, 20f))
        val first = ConstellationPose(1.1f, Offset(-325f, 160f))
        val second = ConstellationPose(0.9f, Offset(-227f, 240f))
        trail.select(10, overview)
        trail.select(20, first)
        trail.select(30, second)

        val visible = setOf(10L, 30L)
        assertEquals(ConstellationBookmark(10L, first), trail.previous(visible))
        assertEquals(30L, trail.nodeId)
        assertEquals(ConstellationBookmark(10L, first), trail.back(visible))
        assertEquals(10L, trail.nodeId)
        assertEquals(ConstellationBookmark(null, overview), trail.back(visible))
        assertNull(trail.nodeId)
        assertNull(trail.back(visible))
    }

    @Test
    fun repeatedSelectionsKeepOriginalOverviewAndCanClearHistory() {
        val trail = ConstellationFocusTrail()
        val overview = ConstellationPose(0.74f, Offset(10f, 20f))
        trail.select(1L, overview)
        repeat(40) { count -> trail.select(count + 2L, ConstellationPose()) }
        assertEquals(ConstellationBookmark(null, overview), trail.back(emptySet()))

        trail.select(1L, overview)
        trail.clear()
        assertNull(trail.nodeId)
        assertNull(trail.back(setOf(1L)))
    }

    @Test
    fun focusCentersSelectedPointAndFitsNearbyNeighbors() {
        val selected = Offset(110f, 170f)
        val nearby = Offset(210f, 270f)
        val viewport = Size(300f, 200f)
        val pose = constellationFocusPose(selected, listOf(nearby), viewport, currentZoom = 2f)

        assertEquals(Offset.Zero, selected * pose.zoom + pose.pan)
        val relativeNeighbor = nearby * pose.zoom + pose.pan
        assertTrue(relativeNeighbor.x < viewport.width / 2f)
        assertTrue(relativeNeighbor.y < viewport.height / 2f)
        val extremelyRemote = constellationFocusPose(selected, listOf(Offset(2000f, 170f)), viewport, currentZoom = 1f)
        assertEquals(CONSTELLATION_MIN_ZOOM, extremelyRemote.zoom, 0f)
    }

    @Test
    fun takingOverCameraWorksFromAnInterruptedPoseAndReversesAtThePinchAnchor() {
        val from = ConstellationPose(0.5f, Offset(-80f, 45f))
        val to = ConstellationPose(1.5f, Offset(-260f, 145f))
        val interrupted = from.interpolate(to, 0.5f)
        val pivot = Offset(21f, 42f)
        val drag = Offset(-5f, 10f)
        val moved = interrupted.transform(pivot, drag, 2f)
        val reversed = moved.transform(pivot + drag, -drag, 0.5f)

        assertEquals(ConstellationPose(1f, Offset(-170f, 95f)), interrupted)
        assertEquals(interrupted, reversed)
        assertEquals(to, from.interpolate(to, 1f))
    }

    @Test
    fun firstFrameStartsFocusBeforeRelationsAndFinalFrameFinishesBoth() {
        val start = constellationFocusProgress(0f)
        val early = constellationFocusProgress(0.15f)
        val midway = constellationFocusProgress(0.5f)
        val end = constellationFocusProgress(1f)

        assertEquals(ConstellationProgress(0f, 0f, 0f), start)
        assertTrue(early.ring > 0f)
        assertEquals(0f, early.relations, 0f)
        assertEquals(1f, midway.ring, 0f)
        assertTrue(midway.relations > early.relations && midway.relations < end.relations)
        assertEquals(ConstellationProgress(1f, 1f, 1f), end)
    }

    @Test
    fun zeroMotionSettlesImmediatelyAndCancelledBackRestoresFocusPose() = runBlocking {
        val camera = ConstellationCamera(this)
        val overview = ConstellationPose(0.5f, Offset(10f, 20f))
        val focused = ConstellationPose(1.5f, Offset(-150f, -260f))
        camera.moveTo(focused, durationMillis = 0, revealRelations = true)
        assertEquals(ConstellationFrame(focused), camera.frame)

        val preview = camera.beginBack()
        val bookmark = ConstellationBookmark(null, overview)
        camera.seekBack(preview, bookmark, 0.75f)
        assertEquals(focused.interpolate(overview, 0.75f), camera.frame.pose)
        camera.seekBack(preview, bookmark, 0.25f)
        assertEquals(focused.interpolate(overview, 0.25f), camera.frame.pose)
        camera.cancelBack(preview, durationMillis = 0)
        assertEquals(ConstellationFrame(focused), camera.frame)

        camera.seekBack(preview, bookmark, 1f)
        assertEquals(ConstellationFrame(focused), camera.frame)
    }

    @Test
    fun arcRevealsTheOriginalCurveFromEitherEndpoint() {
        val arc = ConstellationArc(Offset.Zero, Offset(50f, 40f), Offset(100f, 0f))
        val forward = arc.reveal(0.5f, fromTarget = false)
        val reverse = arc.reveal(0.5f, fromTarget = true)

        assertEquals(arc.start, forward.start)
        assertEquals(arc.end, reverse.start)
        assertEquals(Offset(50f, 20f), forward.end)
        assertEquals(forward.end, reverse.end)
        assertEquals(arc.end, arc.reveal(1f, fromTarget = false).end)
        assertEquals(arc.start, arc.reveal(1f, fromTarget = true).end)
    }

    @Test
    fun onlyDrawnEligibleLabelsAndStarsHandleTaps() {
        val hits = ConstellationHits()
        hits.labels.add(ScreenLabelBox(1, 0f, 0f, 50f, 50f))
        hits.stars[2L] = Offset(25f, 30f)
        val touch = Offset(25f, 25f)

        assertEquals(1L, hits.nodeAt(touch, 10f, allowed = null))
        assertEquals(2L, hits.nodeAt(touch, 10f, allowed = setOf(2L)))
        assertNull(hits.nodeAt(touch, 10f, allowed = setOf(3L)))
        hits.clear()
        assertNull(hits.nodeAt(touch, 10f, allowed = null))
    }

    private fun edge(id: Long, source: Long, target: Long) = MemoryGraphEdge(id, source, target, "related_to", 1f, "Source", "Target")
}
