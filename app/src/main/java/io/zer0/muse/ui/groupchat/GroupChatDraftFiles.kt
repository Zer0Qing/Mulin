package io.zer0.muse.ui.groupchat

import android.util.AtomicFile
import io.zer0.common.AppJson
import java.io.File
import java.io.FileNotFoundException
import java.util.UUID
import kotlinx.serialization.encodeToString

internal class GroupChatDraftFiles(private val directory: File) {
    fun read(chatId: String): GroupComposerDraft? {
        val target = file(chatId)
        return try {
            target.openRead().bufferedReader().use { AppJson.decodeFromString<GroupComposerDraft>(it.readText()) }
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
        val output = target.startWrite()
        try {
            output.write(AppJson.encodeToString(draft.copy(sending = false)).encodeToByteArray())
            target.finishWrite(output)
        } catch (error: Exception) {
            target.failWrite(output)
            throw error
        }
    }

    private fun file(chatId: String): AtomicFile =
        AtomicFile(File(directory, "${UUID.nameUUIDFromBytes(chatId.encodeToByteArray())}.json"))
}
