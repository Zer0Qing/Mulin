package io.zer0.muse.data.plugin

import io.zer0.common.AppJson
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** A bounded reader for package metadata. No expression or script is evaluated during import. */
internal class ToolPkgDocument private constructor(private val text: String) {
    private var index = 0
    private var nodes = 0

    private fun current() = text.getOrNull(index)

    private fun take(ch: Char): Boolean {
        if (current() != ch) return false
        index++
        return true
    }

    private fun space(): Boolean {
        val start = index
        while (index < text.length) {
            when {
                text[index].isWhitespace() -> index++
                text.startsWith("//", index) || text[index] == '#' -> {
                    while (current() != null && current() != '\n') index++
                }
                text.startsWith("/*", index) -> {
                    val end = text.indexOf("*/", index + 2)
                    require(end >= 0) { "Unclosed metadata comment" }
                    index = end + 2
                }
                else -> break
            }
        }
        return (start until index).any { text[it] == '\n' || text[it] == '\r' }
    }

    private fun string(): String {
        val quote = text[index++]
        if (quote == '\'' && text.startsWith("''", index)) {
            index += 2
            val end = text.indexOf("'''", index)
            require(end >= 0) { "Unclosed multiline field" }
            val value = text.substring(index, end).trimIndent()
            index = end + 3
            return value
        }
        val field = StringBuilder()
        while (index < text.length) {
            val ch = text[index++]
            if (ch == quote) return field.toString()
            if (ch != '\\') {
                require(ch >= ' ')
                field.append(ch)
                continue
            }
            val next = text.getOrNull(index++) ?: error("Unclosed string")
            field.append(
                when (next) {
                    '\\', '\'', '"', '/' -> next
                    'b' -> '\b'
                    'f' -> '\u000c'
                    'n' -> '\n'
                    'r' -> '\r'
                    't' -> '\t'
                    'u' -> text.substring(index, index + 4).toInt(16).toChar().also { index += 4 }
                    else -> error("Invalid escape")
                },
            )
        }
        error("Unclosed metadata field")
    }

    private fun bare(key: Boolean): String {
        val start = index
        while (index < text.length) {
            val ch = text[index]
            if (ch in ",\r\n}]" || (key && (ch == ':' || ch.isWhitespace()))) break
            if (index > start && text[index - 1].isWhitespace() && (ch == '#' || text.startsWith("//", index))) break
            index++
        }
        return text.substring(start, index).trim().also { require(it.isNotBlank()) }
    }

    private fun obj(depth: Int, root: Boolean = false): JsonObject {
        val fields = linkedMapOf<String, JsonElement>()
        space()
        while (if (root) current() != null else !take('}')) {
            val name = if (current() == '"' || current() == '\'') string() else bare(true)
            require(name.length in 1..256 && name !in fields) { "Duplicate or invalid package field" }
            space()
            require(take(':')) { "Expected field separator" }
            fields[name] = value(depth + 1)
            val newLine = space()
            if (take(',')) space() else require(newLine || current() == '}' || root && current() == null)
        }
        return JsonObject(fields)
    }

    private fun value(depth: Int): JsonElement {
        require(depth <= 48 && ++nodes <= 32_768) { "Package metadata exceeds limits" }
        space()
        if (take('{')) return obj(depth)
        if (take('[')) {
            space()
            val items = mutableListOf<JsonElement>()
            while (!take(']')) {
                items.add(value(depth + 1))
                val newLine = space()
                if (take(',')) space() else require(newLine || current() == ']')
            }
            return JsonArray(items)
        }
        if (current() == '"' || current() == '\'') return JsonPrimitive(string())
        val raw = bare(false)
        return when {
            raw == "null" -> JsonNull
            raw == "true" || raw == "false" -> JsonPrimitive(raw == "true")
            number.matches(raw) && raw.length <= 128 -> AppJson.parseToJsonElement(raw)
            else -> JsonPrimitive(raw)
        }
    }

    companion object {
        private val number = Regex("""-?(?:0|[1-9]\d*)(?:\.\d+)?(?:[eE][+-]?\d+)?""")

        fun parse(input: String): JsonObject {
            require(input.length <= 512 * 1024) { "Metadata exceeds limits" }
            val reader = ToolPkgDocument(input.removePrefix("\uFEFF"))
            reader.space()
            val obj = reader.obj(0, root = !reader.take('{'))
            reader.space()
            require(reader.index == reader.text.length) { "Trailing metadata" }
            return obj
        }
    }
}
