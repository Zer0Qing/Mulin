package io.zer0.muse.data.artifact

import io.zer0.common.AppJson
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlin.math.abs
import kotlin.math.min

private const val LAYOUT_COMMENT = "\n%% muse-layout-v1 "
private const val MAX_NODES = 40
private const val MAX_EDGES = 80
internal const val FLOW_NODE_WIDTH = 144
internal const val FLOW_NODE_HEIGHT = 64
internal const val FLOW_CANVAS_MARGIN = 24
internal const val FLOW_POSITION_LIMIT = 10_000

@Serializable
internal data class FlowchartPoint(val x: Int, val y: Int) {
    fun isValid(): Boolean = x in 0..FLOW_POSITION_LIMIT && y in 0..FLOW_POSITION_LIMIT
}

internal enum class FlowchartShape { Rectangle, Rounded, Decision }

internal data class FlowchartNode(val id: String, val label: String, val shape: FlowchartShape)

internal data class FlowchartEdge(val from: String, val to: String, val arrow: Boolean, val label: String?)

internal data class FlowchartLayout(
    val source: String,
    val nodes: List<FlowchartNode>,
    val edges: List<FlowchartEdge>,
    val positions: Map<String, FlowchartPoint>,
    val hasSavedPositions: Boolean,
) {
    fun encode(positions: Map<String, FlowchartPoint>): String {
        require(positions.keys == this.positions.keys && positions.values.all(FlowchartPoint::isValid))
        return source + LAYOUT_COMMENT + AppJson.encodeToString<Map<String, FlowchartPoint>>(positions.toSortedMap())
    }

    fun svg(): String {
        val width = positions.values.maxOf { it.x } + FLOW_NODE_WIDTH + FLOW_CANVAS_MARGIN
        val height = positions.values.maxOf { it.y } + FLOW_NODE_HEIGHT + FLOW_CANVAS_MARGIN
        return buildString {
            appendLine("<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 $width $height\" width=\"$width\" height=\"$height\">")
            appendLine(
                "<defs><marker id=\"arrow\" viewBox=\"0 0 10 10\" refX=\"10\" refY=\"5\" markerWidth=\"6\" markerHeight=\"6\" orient=\"auto\"><path d=\"M0 0L10 5L0 10z\" fill=\"#475569\"/></marker></defs>",
            )
            appendLine("<rect width=\"100%\" height=\"100%\" fill=\"white\"/>")
            edges.forEach { edge ->
                val (startX, startY) = attachment(edge.from, edge.to)
                val (endX, endY) = attachment(edge.to, edge.from)
                val marker = if (edge.arrow) " marker-end=\"url(#arrow)\"" else ""
                appendLine("<path d=\"M$startX $startY L$endX $endY\" fill=\"none\" stroke=\"#475569\" stroke-width=\"2\"$marker/>")
                edge.label?.let { label ->
                    appendSvgLabel(label, (startX + endX) / 2, (startY + endY) / 2, edge = true)
                }
            }
            nodes.forEach { node ->
                val (x, y) = positions.getValue(node.id)
                val centerX = x + FLOW_NODE_WIDTH / 2
                val centerY = y + FLOW_NODE_HEIGHT / 2
                val colors = "fill=\"#eef2ff\" stroke=\"#4338ca\""
                if (node.shape == FlowchartShape.Decision) {
                    appendLine(
                        "<path d=\"M$centerX $y L${x + FLOW_NODE_WIDTH} $centerY L$centerX ${y + FLOW_NODE_HEIGHT} L$x $centerY Z\" $colors/>",
                    )
                } else {
                    val radius = if (node.shape == FlowchartShape.Rounded) FLOW_NODE_HEIGHT / 2 else 4
                    appendLine("<rect x=\"$x\" y=\"$y\" width=\"$FLOW_NODE_WIDTH\" height=\"$FLOW_NODE_HEIGHT\" rx=\"$radius\" $colors/>")
                }
                appendSvgLabel(node.label, centerX, centerY, edge = false)
            }
            appendLine("</svg>")
        }
    }

    fun attachment(from: String, to: String): FlowchartPoint {
        val origin = positions.getValue(from)
        val target = positions.getValue(to)
        val dx = target.x - origin.x
        val dy = target.y - origin.y
        val halfWidth = FLOW_NODE_WIDTH / 2f
        val halfHeight = FLOW_NODE_HEIGHT / 2f
        val fraction = if (dx == 0 && dy == 0) {
            0f
        } else if (nodes.first { it.id == from }.shape == FlowchartShape.Decision) {
            1f / (abs(dx) / halfWidth + abs(dy) / halfHeight)
        } else {
            min(halfWidth / abs(dx), halfHeight / abs(dy))
        }
        return FlowchartPoint((origin.x + halfWidth + dx * fraction).toInt(), (origin.y + halfHeight + dy * fraction).toInt())
    }

    companion object {
        fun parse(content: String): FlowchartLayout? {
            if (content.length > MERMAID_SOURCE_LIMIT) return null
            val marker = content.lastIndexOf(LAYOUT_COMMENT)
            val hasPositionLine = marker >= 0 && '\n' !in content.substring(marker + 1).trimEnd()
            val source = if (hasPositionLine) content.substring(0, marker) else content
            val graph = CanvasFlowchartParser().parse(source) ?: return null
            val saved = if (hasPositionLine) decodePositions(content.substring(marker + LAYOUT_COMMENT.length)) else emptyMap()
            val positions = graph.positions.mapValues { (id, position) -> saved[id] ?: position }
            return graph.copy(positions = positions, hasSavedPositions = positions.keys.any(saved::containsKey))
        }

        fun decodePositions(value: String): Map<String, FlowchartPoint> = try {
            AppJson.decodeFromString<Map<String, FlowchartPoint>>(value).filterValues(FlowchartPoint::isValid)
        } catch (_: SerializationException) {
            // Layout comments may come from other editors. The diagram source remains usable.
            emptyMap()
        } catch (_: IllegalArgumentException) {
            // Ignore invalid coordinate values without hiding the source graph.
            emptyMap()
        }
    }
}

private fun StringBuilder.appendSvgLabel(label: String, x: Int, y: Int, edge: Boolean) {
    val count = label.codePointCount(0, label.length)
    val limit = if (edge) 24 else 10
    val short = if (count > limit) label.substring(0, label.offsetByCodePoints(0, limit)) + "…" else label
    val outline = if (edge) " stroke=\"white\" stroke-width=\"4\" paint-order=\"stroke\"" else ""
    appendLine(
        "<text x=\"$x\" y=\"$y\" text-anchor=\"middle\" dominant-baseline=\"central\" font-family=\"sans-serif\" font-size=\"12\" fill=\"#0f172a\"$outline><title>${label.xmlText()}</title>${short.xmlText()}</text>",
    )
}

private fun String.xmlText(): String = replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

private class CanvasFlowchartParser {
    private val nodes = linkedMapOf<String, FlowchartNode>()
    private val edges = mutableListOf<FlowchartEdge>()

    fun parse(source: String): FlowchartLayout? {
        val lines = source.lineSequence().map(String::trim)
            .filter { it.isNotEmpty() && (!it.startsWith("%%") || it.startsWith("%%{")) }.iterator()
        if (!lines.hasNext()) return null
        val header = HEADER.matchEntire(lines.next()) ?: return null
        while (lines.hasNext()) {
            if (!parseLine(lines.next()) || nodes.size > MAX_NODES || edges.size > MAX_EDGES) return null
        }
        if (nodes.isEmpty()) return null
        return FlowchartLayout(source, nodes.values.toList(), edges.toList(), arrange(header.groupValues[1]), false)
    }

    private fun parseLine(text: String): Boolean {
        var end = 0
        while (end < text.length) {
            val first = readNode(text, end) ?: return false
            var from = first.first
            end = first.second
            while (true) {
                val link = LINK.matchAt(text, end) ?: break
                val next = readNode(text, link.range.last + 1) ?: return false
                if (from == next.first) return false
                edges += FlowchartEdge(from, next.first, link.groupValues[1] == "-->", link.groups[2]?.value)
                from = next.first
                end = next.second
            }
            while (text.getOrNull(end)?.isWhitespace() == true) end++
            if (end < text.length && text[end++] != ';') return false
            while (text.getOrNull(end)?.isWhitespace() == true) end++
        }
        return true
    }

    private fun readNode(text: String, start: Int): Pair<String, Int>? {
        val token = NODE.matchAt(text, start) ?: return null
        val id = token.groupValues[1]
        if (id in RESERVED) return null
        val label = token.groups.drop(2).filterNotNull().singleOrNull()?.value?.removeSurrounding("\"")
        val shape = when {
            token.groups[3] != null -> FlowchartShape.Rounded
            token.groups[4] != null -> FlowchartShape.Decision
            else -> FlowchartShape.Rectangle
        }
        if (label != null || id !in nodes) nodes[id] = FlowchartNode(id, label ?: id, shape)
        return id to token.range.last + 1
    }

    private fun arrange(direction: String): Map<String, FlowchartPoint> {
        val remaining = nodes.keys.toMutableSet()
        val ranks = mutableListOf<List<String>>()
        while (remaining.isNotEmpty()) {
            val blocked = edges.filter { it.from in remaining }.mapTo(mutableSetOf()) { it.to }
            val rank = remaining.filterNot(blocked::contains).ifEmpty { listOf(remaining.first()) }
            ranks.add(rank)
            remaining.removeAll(rank.toSet())
        }
        val horizontal = direction == "LR" || direction == "RL"
        val reversed = direction == "RL" || direction == "BT"
        val largestRank = ranks.maxOf { it.size }
        return buildMap {
            ranks.forEachIndexed { i, rank ->
                val depth = if (reversed) ranks.lastIndex - i else i
                rank.forEachIndexed { j, id ->
                    val column = if (horizontal) depth.toFloat() else j + (largestRank - rank.size) / 2f
                    val row = if (horizontal) j + (largestRank - rank.size) / 2f else depth.toFloat()
                    put(id, FlowchartPoint(FLOW_CANVAS_MARGIN + (column * 192).toInt(), FLOW_CANVAS_MARGIN + (row * 120).toInt()))
                }
            }
        }
    }

    companion object {
        private val HEADER = Regex("(?:flowchart|graph)(?:\\s+(TD|TB|BT|LR|RL))?\\s*;?")
        private val NODE =
            Regex("""\s*([A-Za-z_][A-Za-z0-9_]{0,63})(?:\[([^\[\]<>`\p{Cntrl}]+)\]|\(([^()<>`\p{Cntrl}]+)\)|\{([^{}<>`\p{Cntrl}]+)\})?""")
        private val LINK = Regex("""\s*(-->|---)(?:\s*\|([^|<>`\p{Cntrl}]+)\|)?""")
        private val RESERVED = setOf("end", "subgraph", "click", "style", "class", "classDef", "linkStyle", "direction")
    }
}
