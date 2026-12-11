package io.zer0.muse.data.artifact

import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

class FlowchartLayoutTest {
    private val source = """flowchart TD
        |  %% Keep this comment in the source export.
        |  A[开始] --> B{接受?} -->|Yes & done| C(结束)
        |  B --- D[Review]; D --> A
        |""".trimMargin()

    @Test
    fun movesNodesAndRestoresCoordinatesAndOriginalSourceFromPortableCopy() {
        val original = requireNotNull(FlowchartLayout.parse(source))
        val moved = original.positions + ("B" to FlowchartPoint(280, 100))
        val encoded = original.encode(moved)
        val restored = requireNotNull(FlowchartLayout.parse(encoded))

        assertFalse(original.hasSavedPositions)
        assertTrue(restored.hasSavedPositions)
        assertTrue(encoded.startsWith(source))
        assertEquals(source, restored.source)
        assertEquals(moved, restored.positions)
        assertEquals(original.nodes, restored.nodes)
        assertEquals(original.edges, restored.edges)
        assertEquals(encoded, restored.encode(moved))
        assertEquals(FlowchartShape.Decision, restored.nodes.first { it.id == "B" }.shape)
        assertEquals("Yes & done", restored.edges[1].label)
        assertFalse(restored.edges[2].arrow)
    }

    @Test
    fun honorsReversedDirectionAndLeavesUnsupportedMermaidToTheSourceRenderer() {
        val reverse = requireNotNull(FlowchartLayout.parse("graph RL;\nA-->B-->C"))
        assertTrue(reverse.positions.getValue("A").x > reverse.positions.getValue("C").x)
        assertNull(FlowchartLayout.parse("sequenceDiagram\nA->>B: OK"))
        assertNull(FlowchartLayout.parse("flowchart TD\nsubgraph X\nA-->B\nend"))
        assertNull(FlowchartLayout.parse("flowchart TD\nA-->B\nstyle A fill:#f00"))
        assertNull(FlowchartLayout.parse("%%{init: {}}%%\ngraph TD\nA-->B"))
        assertNull(FlowchartLayout.parse("flowchart TD\nA:::highlight-->B"))
        assertNull(FlowchartLayout.parse("flowchart TD\nA-->A"))
        assertNull(FlowchartLayout.parse((0..40).joinToString("\n", prefix = "flowchart TD\n") { "N$it" }))
    }

    @Test
    fun dropsStaleAndInvalidCoordinatesWithoutHidingGraph() {
        val old = requireNotNull(FlowchartLayout.parse(source))
        val recovered = requireNotNull(
            FlowchartLayout.parse("$source\n%% muse-layout-v1 {\"A\":{\"x\":-5,\"y\":100},\"B\":{\"x\":200,\"y\":300},\"Z\":{\"x\":10,\"y\":20}}"),
        )
        assertTrue(recovered.hasSavedPositions)
        assertEquals(old.positions.keys, recovered.positions.keys)
        assertEquals(old.positions.getValue("A"), recovered.positions.getValue("A"))
        assertEquals(FlowchartPoint(200, 300), recovered.positions.getValue("B"))
        assertEquals(old, FlowchartLayout.parse("$source\n%% muse-layout-v1 {broken}"))
    }

    @Test
    fun exportsStandaloneSvgWithMovedCoordinatesAndEscapedVisibleLabels() {
        val original = requireNotNull(FlowchartLayout.parse(source))
        val updated = original.copy(positions = original.positions + ("C" to FlowchartPoint(350, 240)))
        val body = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(updated.svg().byteInputStream()).documentElement
        val rectangles = body.getElementsByTagName("rect")
        assertEquals("svg", body.tagName)
        assertTrue((0 until rectangles.length).any { index ->
            val rectangle = rectangles.item(index) as? Element
            rectangle?.getAttribute("x") == "350" && rectangle.getAttribute("y") == "240"
        })
        assertTrue(body.textContent.contains("Yes & done"))
        assertEquals(0, body.getElementsByTagName("script").length)
        assertEquals(0, body.getElementsByTagName("image").length)
    }
}
