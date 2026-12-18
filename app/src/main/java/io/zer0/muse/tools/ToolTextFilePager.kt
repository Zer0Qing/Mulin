package io.zer0.muse.tools

import java.io.File
import java.io.PushbackReader
import java.io.Reader
import java.nio.charset.Charset

data class TextFilePage(val content: String, val offsetChars: Int, val nextOffsetChars: Int?)

/** Reads bounded character pages from app-accessible UTF text files without loading the whole file. */
internal object ToolTextFilePager {

    fun readPage(
        file: File,
        path: String,
        charset: Charset,
        requestedOffset: Int,
        requestedLength: Int,
        continuationTool: String = "read_file",
    ): String {
        val pageLength = pageLength(requestedLength)
        val page = file.reader(charset).buffered().use { reader ->
            readTextPage(reader, requestedOffset, pageLength)
        }
        return buildString(page.content.length + 180) {
            append(page.content)
            val nextOffset = page.nextOffsetChars
            if (nextOffset != null) {
                append("\n\n[文件还有后续内容；继续调用 ").append(continuationTool).append(": path=\"")
                append(path)
                append("\", offset_chars=")
                append(nextOffset)
                append(", length_chars=")
                append(pageLength)
                append(']')
            }
        }
    }

    fun readTextPage(source: Reader, requestedOffset: Int, requestedLength: Int, checkActive: () -> Unit = {}): TextFilePage {
        val reader = PushbackReader(source, 2)
        val limit = pageLength(requestedLength)
        val start = seekPageStart(reader, requestedOffset.coerceAtLeast(0), checkActive)
        val content = StringBuilder(limit)
        val buffer = CharArray(minOf(8_192, limit))
        while (content.length < limit) {
            checkActive()
            val count = reader.read(buffer, 0, minOf(buffer.size, limit - content.length))
            if (count < 0) return TextFilePage(content.toString(), start, null)
            content.append(buffer, 0, count)
        }
        val next = reader.read()
        if (next >= 0 && joinsTextUnit(content.last(), next.toChar())) {
            // Even a one-unit request must advance over a complete character or line break.
            if (limit == 1) {
                content.append(next.toChar())
                return TextFilePage(content.toString(), start, (start + content.length).takeIf { reader.read() >= 0 })
            }
            content.setLength(content.length - 1)
        }
        return TextFilePage(content.toString(), start, (start + content.length).takeIf { next >= 0 })
    }

    private fun pageLength(requested: Int): Int =
        requested.takeIf { it > 0 }?.coerceAtMost(TOOL_OUTPUT_READ_PAGE_CHARS) ?: TOOL_OUTPUT_READ_PAGE_CHARS

    private fun seekPageStart(reader: PushbackReader, offset: Int, checkActive: () -> Unit): Int {
        if (offset == 0) return 0
        var skipped = 0
        while (skipped < offset - 1) {
            checkActive()
            val count = reader.skip(minOf(8_192, offset - 1 - skipped).toLong()).toInt()
            if (count == 0 && reader.read() < 0) return skipped
            skipped += maxOf(1, count)
        }
        val before = reader.read()
        if (before < 0) return skipped
        val at = reader.read()
        if (at >= 0) reader.unread(at)
        if (at >= 0 && joinsTextUnit(before.toChar(), at.toChar())) {
            reader.unread(before)
            return skipped
        }
        return offset
    }

    private fun joinsTextUnit(before: Char, after: Char): Boolean =
        (Character.isHighSurrogate(before) && Character.isLowSurrogate(after)) || (before == '\r' && after == '\n')
}
