package io.zer0.muse.tools

import android.content.Context
import io.zer0.muse.R
import io.zer0.muse.data.quicknote.QuickNoteDao
import io.zer0.muse.data.quicknote.QuickNoteEntity
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.tools.reminder.ReminderStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/**
 * P1-3b 拆域：快速记录工具实现。
 * 由 QuickNoteToolsRegistrar 注册到 ToolRegistry。
 */
class QuickNoteToolsImpl(private val context: Context, private val injectedDao: QuickNoteDao? = null) {
    private val dao get() = injectedDao ?: MuseDb.get(context).quickNoteDao()

    suspend fun add(args: Map<String, String>): String {
        val title = args["title"]?.takeIf { it.isNotBlank() }
            ?: return context.getString(R.string.tool_quick_note_missing_title)
        val content = args["content"] ?: ""
        val tags = args["tags"]?.split(",")?.map { it.trim() }?.filter { it.isNotBlank() } ?: emptyList()
        val id = java.util.UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        dao.upsert(
            QuickNoteEntity(
                id = id,
                title = title,
                content = content,
                tags = tags,
                pinned = false,
                deleted = false,
                deletedAt = 0,
                createdAt = now,
                updatedAt = now,
            ),
        )
        return context.getString(R.string.tool_quick_note_added, id, title)
    }

    suspend fun list(args: Map<String, String>): String {
        val keyword = args["keyword"]
        val tag = args["tag"]
        val limit = args["limit"]?.toIntOrNull()?.takeIf { it > 0 } ?: 20
        val list = dao.search(keyword, tag, limit)
        return formatList(list)
    }

    suspend fun search(args: Map<String, String>): String {
        val keyword = args["keyword"]
        val limit = args["limit"]?.toIntOrNull()?.takeIf { it > 0 } ?: 20
        val list = dao.search(keyword, null, limit)
        return formatList(list)
    }

    suspend fun get(args: Map<String, String>): String {
        val id = args["id"]?.takeIf { it.isNotBlank() }
            ?: return context.getString(R.string.tool_quick_note_missing_id)
        val note = dao.getById(id)?.takeUnless { it.deleted }
            ?: return context.getString(R.string.tool_quick_note_not_found, id)
        return formatNote(note)
    }

    suspend fun update(args: Map<String, String>): String {
        val id = args["id"]?.takeIf { it.isNotBlank() }
            ?: return context.getString(R.string.tool_quick_note_missing_id)
        val existing = dao.getById(id)?.takeUnless { it.deleted }
            ?: return context.getString(R.string.tool_quick_note_not_found, id)
        if (existing.encrypted && args.containsKey("content")) return context.getString(R.string.quick_notes_edit_encrypted)
        val title = args["title"]
        val content = args["content"]
        val tags = args["tags"]?.split(",")?.map { it.trim() }?.filter { it.isNotBlank() }
        val updated = dao.editIfUnchanged(
            existing,
            title ?: existing.title,
            if (existing.encrypted) "" else content ?: existing.content,
            tags ?: existing.tags,
            existing.contentType,
        )
        if (!updated) return context.getString(R.string.common_save_failed)
        return context.getString(R.string.tool_quick_note_updated, id)
    }

    suspend fun delete(args: Map<String, String>): String {
        val id = args["id"]?.takeIf { it.isNotBlank() }
            ?: return context.getString(R.string.tool_quick_note_missing_id)
        val moved = withContext(Dispatchers.IO + NonCancellable) {
            if (dao.moveToTrash(id) != 1) return@withContext false
            ReminderStore(context, dao).discardNoteAlarms(setOf(id))
            true
        }
        if (!moved) return context.getString(R.string.tool_quick_note_not_found, id)
        return context.getString(R.string.tool_quick_note_deleted, id)
    }

    suspend fun pin(args: Map<String, String>): String {
        val id = args["id"]?.takeIf { it.isNotBlank() }
            ?: return context.getString(R.string.tool_quick_note_missing_id)
        val pinned = args["pinned"]?.equals("true", ignoreCase = true) ?: false
        if (dao.setPinned(id, pinned) != 1) return context.getString(R.string.tool_quick_note_not_found, id)
        return context.getString(
            R.string.tool_quick_note_pinned,
            id,
            if (pinned) context.getString(R.string.tool_yes) else context.getString(R.string.tool_no),
        )
    }

    private fun formatList(list: List<QuickNoteEntity>): String {
        if (list.isEmpty()) return context.getString(R.string.tool_quick_note_list_empty)
        val sb = StringBuilder(context.getString(R.string.tool_quick_note_list_header, list.size))
        list.forEach {
            sb.appendLine(
                context.getString(
                    R.string.tool_quick_note_list_item,
                    it.id,
                    if (it.pinned) "[顶]" else "",
                    it.title,
                    it.tags.joinToString(","),
                ),
            )
        }
        return sb.toString().trimEnd()
    }

    private fun formatNote(note: QuickNoteEntity): String {
        return context.getString(
            R.string.tool_quick_note_item_detail,
            note.id,
            note.title,
            if (note.pinned) context.getString(R.string.tool_yes) else context.getString(R.string.tool_no),
            note.tags.joinToString(","),
            if (note.encrypted) context.getString(R.string.quick_notes_edit_encrypted) else note.content,
        )
    }
}
