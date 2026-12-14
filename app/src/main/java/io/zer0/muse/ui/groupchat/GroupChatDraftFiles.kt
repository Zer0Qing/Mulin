package io.zer0.muse.ui.groupchat

import android.util.AtomicFile
import io.zer0.common.AppJson
import io.zer0.muse.data.AtomicFileStore
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.encodeToStream
import java.io.File
import java.io.FileNotFoundException
import java.util.UUID

@OptIn(ExperimentalSerializationApi::class)
internal class GroupChatDraftFiles(private val directory: File) {
    fun read(chatId: String): GroupComposerDraft? {
        val target = file(chatId)
        return try {
            target.openRead().use { AppJson.decodeFromStream<GroupComposerDraft>(it) }
        } catch (missing: FileNotFoundException) {
            if (target.baseFile.exists()) throw missing
            null
        }
    }

    fun write(chatId: String, draft: GroupComposerDraft?) {
        val target = file(chatId)
        if (draft == null) {
            target.delete()
            return
        }
        // Complete any interrupted legacy write before replacing the current draft.
        try {
            target.openRead().close()
        } catch (missing: FileNotFoundException) {
            if (target.baseFile.exists()) throw missing
        }
        AtomicFileStore.write(target.baseFile) { output ->
            AppJson.encodeToStream(draft.copy(sending = false), output)
        }
    }

    private fun file(chatId: String): AtomicFile = AtomicFile(File(directory, "${UUID.nameUUIDFromBytes(chatId.encodeToByteArray())}.json"))
}
