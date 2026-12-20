package io.zer0.memory.pin

import io.zer0.memory.pin.PinnedMemoryStore.PinnedEntry
import io.zer0.memory.runtime.checkMemoryExecution
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.jsonArray
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption

/** One scoped change under PinnedMemoryStore's lock. Each file retains its own unrelated records. */
internal class ScopedPinFiles(
    private val jsonFile: File,
    private val markdownFile: File,
    private val json: Json,
    private val parseMarkdown: (List<String>) -> List<PinnedEntry>,
    private val render: (PinnedEntry) -> String,
) {
    private val originalJson = jsonFile.textOrMissing()
    private val originalMarkdown = markdownFile.textOrMissing()
    private val elements = originalJson?.let { json.parseToJsonElement(it).jsonArray }.orEmpty()
    private val primary = elements.map { json.decodeFromJsonElement(PinnedEntry.serializer(), it) }
    private val secondary = originalMarkdown?.let { parseMarkdown(it.lines()) }.orEmpty()
    val entries = (primary + secondary).distinct()

    private fun File.textOrMissing(): String? = if (exists()) readText() else null

    private fun consistent(target: PinnedEntry): Boolean {
        val left = primary.filter { it.id == target.id }
        val right = secondary.filter { it.id == target.id }
        if (left.size > 1 || right.size > 1 || (left + right).any { it != target }) return false
        val raw = originalMarkdown.orEmpty()
        val markers = raw.lineSequence().count { it.trimStart().startsWith("<!-- id: ${target.id} ") }
        // Editing the displayed text without changing the encoded body is also a conflict.
        return markers == right.size && (right.isEmpty() || raw.replace("\r\n", "\n").contains(render(target)))
    }

    private fun jsonAfter(target: PinnedEntry, add: Boolean): String {
        val index = primary.indexOf(target)
        if (originalJson != null && (index >= 0) == add) return originalJson
        val updated = elements.toMutableList()
        if (add) updated.add(json.encodeToJsonElement(PinnedEntry.serializer(), target))
        if (!add && index >= 0) updated.removeAt(index)
        return json.encodeToString(JsonArray.serializer(), JsonArray(updated))
    }

    private fun markdownAfter(target: PinnedEntry, add: Boolean): String {
        val raw = originalMarkdown ?: "# Pinned Memories\n\n"
        if (secondary.contains(target) == add) return raw
        val block = render(target)
        if (add) return raw + (if (raw.endsWith('\n')) "" else "\n") + block + "\n\n"
        val exact = if (block in raw) block else block.replace("\n", "\r\n")
        check(exact in raw)
        return raw.replaceFirst(exact, "")
    }

    private suspend fun replace(file: File, expected: String?, text: String, authorized: () -> Boolean): Boolean {
        if (expected == text) return true
        checkMemoryExecution()
        if (!authorized() || file.textOrMissing() != expected) return false
        val tmp = File(file.parentFile, file.name + ".tmp").toPath()
        Files.createFile(tmp)
        try {
            Files.write(tmp, text.toByteArray(), StandardOpenOption.WRITE)
            checkMemoryExecution()
            if (!authorized() || file.textOrMissing() != expected) return false
            Files.move(tmp, file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            return true
        } finally {
            Files.deleteIfExists(tmp)
        }
    }

    suspend fun apply(target: PinnedEntry, add: Boolean, authorized: () -> Boolean): Boolean {
        if (!consistent(target)) return false
        val nextJson = jsonAfter(target, add)
        val nextMarkdown = markdownAfter(target, add)
        val partial = primary.contains(target) != secondary.contains(target)
        // A previous attempt reached just one file. Do not claim success while repair is still blocked.
        if (partial && blockedRepair(nextJson, nextMarkdown)) return false
        val written = replace(jsonFile, originalJson, nextJson, authorized) &&
            replace(markdownFile, originalMarkdown, nextMarkdown, authorized)
        checkMemoryExecution()
        return written && authorized() && verify(target, add, nextJson, nextMarkdown)
    }

    private fun verify(target: PinnedEntry, add: Boolean, nextJson: String, nextMarkdown: String): Boolean {
        val actualJson = jsonFile.readText()
        val actualMarkdown = markdownFile.readText()
        if (actualJson != nextJson || actualMarkdown != nextMarkdown) return false
        val rows = json.decodeFromString<List<PinnedEntry>>(actualJson)
        val pins = parseMarkdown(actualMarkdown.lines())
        val expected = if (add) listOf(target) else emptyList()
        return rows.filter { it.id == target.id } == expected && pins.filter { it.id == target.id } == expected
    }

    private fun blockedRepair(nextJson: String, nextMarkdown: String): Boolean {
        fun busy(file: File) = File(file.parentFile, file.name + ".tmp").exists()
        return (originalJson != nextJson && busy(jsonFile)) || (originalMarkdown != nextMarkdown && busy(markdownFile))
    }
}
