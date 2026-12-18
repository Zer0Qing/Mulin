package io.zer0.muse.data.groupchat

import androidx.sqlite.db.SimpleSQLiteQuery
import io.zer0.muse.data.session.MuseDb
import java.io.InputStream

/** Read inline attachment data in pieces that fit in a database cursor window. */
internal class LegacyGroupAttachmentInputStream(
    private val database: MuseDb,
    private val chatId: String,
    private val messageId: String,
) : InputStream() {
    private var offset = 1L
    private var chunk = ByteArray(0)
    private var index = 0

    override fun read(destination: ByteArray, off: Int, len: Int): Int {
        if (len == 0) return 0
        if (!loadIfNeeded()) return -1
        val count = minOf(len, chunk.size - index)
        chunk.copyInto(destination, off, index, index + count)
        index += count
        return count
    }

    override fun read(): Int = if (loadIfNeeded()) chunk[index++].toInt() and 255 else -1

    private fun loadIfNeeded(): Boolean {
        if (index < chunk.size) return true
        chunk = database.query(
            SimpleSQLiteQuery(
                "SELECT substr(CAST(fileAttachmentsJson AS BLOB), ?, 65536) FROM group_chat_messages WHERE chatId = ? AND id = ?",
                arrayOf<Any>(offset, chatId, messageId),
            ),
        ).use { cursor -> if (cursor.moveToFirst()) cursor.getBlob(0) else ByteArray(0) }
        index = 0
        offset += chunk.size
        return chunk.isNotEmpty()
    }
}
