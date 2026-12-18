package io.zer0.muse.data.quicknote

import io.zer0.common.Logger
import io.zer0.muse.ui.markdown.MARKDOWN_LINE_SPLIT
import io.zer0.muse.ui.markdown.MarkdownBlock
import io.zer0.muse.ui.markdown.parseMarkdownPass
import java.security.MessageDigest
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

internal object Ui107NoteTaskSource {
    const val ACTION_TYPE = "ui107_note_task"

    @Serializable
    data class Reference(
        val noteId: String,
        val createdAt: Long,
        val version: String,
        val lines: List<Int>,
        val assistantCreatedAt: Long,
    )

    fun reference(note: QuickNoteEntity, lines: Set<Int>, assistantCreatedAt: Long): Reference? {
        if (!isShareable(note)) return null
        val reference = Reference(note.id, note.createdAt, version(note), lines.sorted(), assistantCreatedAt)
        return reference.takeIf { materialize(note, it) != null }
    }

    fun isShareable(note: QuickNoteEntity): Boolean =
        !note.deleted && !note.encrypted && note.content.isNotBlank() &&
            note.attachmentsJson.trim() in setOf("", "[]")

    fun encode(reference: Reference): String = Json.encodeToString(Reference.serializer(), reference)

    fun decode(config: String): Reference? = try {
        Json.decodeFromString(Reference.serializer(), config)
    } catch (error: SerializationException) {
        Logger.w("QuickNoteTask", "Invalid task source reference", error)
        null
    }

    fun taskId(config: String, assistantId: String): String = "note:" + digest(listOf(config, assistantId))

    suspend fun resolve(config: String, dao: QuickNoteDao): String? {
        val reference = decode(config) ?: return null
        val note = dao.getById(reference.noteId) ?: return null
        return materialize(note, reference)
    }

    fun materialize(note: QuickNoteEntity, reference: Reference): String? {
        if (!isShareable(note) || note.id != reference.noteId || note.createdAt != reference.createdAt ||
            version(note) != reference.version
        ) {
            return null
        }
        val items = checklist(note.content, note.contentType)
        val selected = items.filter { it.line in reference.lines }
        val body = when {
            items.isEmpty() && reference.lines.isEmpty() -> note.content
            selected.isNotEmpty() && selected.map { it.line } == reference.lines ->
                selected.joinToString("\n") { "- ${it.label}" }
            else -> return null
        }
        return listOf(note.title, body).filter(String::isNotBlank).joinToString("\n\n")
    }

    private fun version(note: QuickNoteEntity): String =
        digest(listOf(note.updatedAt.toString(), note.title, note.contentType, note.content))

    private fun digest(fields: List<String>): String {
        val digest = MessageDigest.getInstance("SHA-256")
        fields.forEach { field ->
            val bytes = field.encodeToByteArray()
            digest.update(bytes.size.toString().encodeToByteArray())
            digest.update(':'.code.toByte())
            digest.update(bytes)
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private val listItem = Regex("""^ {0,3}(?:[-*]|\d+\.)[ \t]+\[([ xX])\][ \t]+(\S.*)$""")

    data class ChecklistItem(val line: Int, val marker: Int, val checked: Boolean, val label: String)

    fun checklist(content: String, contentType: String): List<ChecklistItem> {
        if (contentType != "markdown") return emptyList()
        val lines = content.split(MARKDOWN_LINE_SPLIT)
        val parsed = parseMarkdownPass(lines, 0)
        return parsed.blocks.mapIndexedNotNull { index, block ->
            if (block !is MarkdownBlock.ListItem) return@mapIndexedNotNull null
            val line = parsed.blockStartLines[index]
            val match = listItem.matchEntire(lines[line]) ?: return@mapIndexedNotNull null
            val marker = match.groups[1] ?: return@mapIndexedNotNull null
            ChecklistItem(line, marker.range.first, marker.value != " ", match.groupValues[2])
        }
    }
}
