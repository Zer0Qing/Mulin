package io.zer0.muse.data.plugin

import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.PriorityQueue

internal class ToolPkgContextSearch(private val limit: Int) {
    private data class Match(val path: String, val line: Int, val score: Int, val text: String, val context: String)
    private val bestFirst = compareByDescending<Match> { it.score }.thenBy { it.path }.thenBy { it.line }
    private val selected = PriorityQueue(bestFirst.reversed())
    val size get() = selected.size

    fun add(path: String, lines: List<String>, terms: Set<String>, context: Int, checkActive: () -> Unit) {
        val pathTerms = words(path)
        for ((index, line) in lines.withIndex()) {
            if (index % 256 == 0) checkActive()
            val matches = words(line).count { it in terms }
            if (matches == 0) continue
            val score = matches * 3 + pathTerms.count { it in terms }
            if (selected.size == limit && score < requireNotNull(selected.peek()).score) continue
            val start = (index - context).coerceAtLeast(0)
            val end = (index + context + 1).coerceAtMost(lines.size)
            val item = Match(path, index + 1, score, line.take(512), lines.subList(start, end).joinToString("\n") { it.take(128) })
            if (selected.size == limit) {
                if (bestFirst.compare(item, requireNotNull(selected.peek())) >= 0) continue
                selected.remove()
            }
            selected.add(item)
        }
    }

    fun matches() = buildJsonArray {
        selected.sortedWith(bestFirst).groupBy { it.path }.forEach { (path, lines) ->
            add(
                buildJsonObject {
                    put("filePath", path)
                    put(
                        "lineMatches",
                        buildJsonArray {
                            lines.forEach { line ->
                                add(
                                    buildJsonObject {
                                        put("lineNumber", line.line)
                                        put("lineContent", line.text)
                                        put("matchContext", line.context)
                                    },
                                )
                            }
                        },
                    )
                },
            )
        }
    }

    companion object {
        private val tokens = Regex("[\\p{L}\\p{N}]+")
        private fun words(value: String) = tokens.findAll(value.lowercase()).map { it.value }.toSet()
        fun terms(intent: String): Set<String> = words(intent).take(24).toSet().also { require(it.isNotEmpty()) }
    }
}
