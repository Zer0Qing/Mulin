package io.zer0.muse.ui.settings

import io.zer0.muse.backup.BackupBinaryFiles
import io.zer0.muse.data.ChatBackgroundTarget
import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ChatBackgroundSlotMatchTest {
    @get:Rule val files = TemporaryFolder()

    @Test
    fun replacingOneBackgroundOnlyCollectsTheExactPreviousFile() {
        val light = files.newFile("chat_background.jpg")
        val dark = files.newFile("chat_background_dark.jpg")
        val other = files.newFile("chat_bg_session_a12.jpg")
        val replacement = files.newFile("chat_background_1700.jpg")

        ChatBackgroundStore.discardPrevious(files.root, light.absolutePath, listOf(replacement.absolutePath, dark.absolutePath))

        assertFalse(light.exists())
        assertTrue(dark.isFile)
        assertTrue(replacement.isFile)
        assertTrue(other.isFile)
    }

    @Test
    fun keepsSharedFilesAndIgnoresUnmanagedOrOutsideFiles() {
        val privateFiles = files.newFolder("private")
        val shared = File(privateFiles, "chat_bg_assistant_a_1700.jpg").apply { writeBytes(byteArrayOf(1)) }
        val outside = files.newFile("chat_background.jpg")
        val unrelated = File(privateFiles, "chat_background_notes.jpg").apply { writeBytes(byteArrayOf(2)) }

        ChatBackgroundStore.discardPrevious(privateFiles, shared.absolutePath, listOf(shared.absolutePath))
        ChatBackgroundStore.discardPrevious(privateFiles, outside.absolutePath, emptyList())
        ChatBackgroundStore.discardPrevious(privateFiles, unrelated.absolutePath, emptyList())

        assertTrue(shared.isFile)
        assertTrue(outside.isFile)
        assertTrue(unrelated.isFile)
    }

    @Test
    fun generatedNamesAvoidIdCollisionsAndRemainBackupCompatible() {
        val first = ChatBackgroundStore.fileStem(ChatBackgroundTarget.Conversation("a:b"))
        val second = ChatBackgroundStore.fileStem(ChatBackgroundTarget.Conversation("a_b"))
        val assistant = ChatBackgroundStore.fileStem(ChatBackgroundTarget.Assistant("a_b"))
        assertNotEquals(first, second)
        assertNotEquals(assistant, second)
        for (stem in listOf(first, second, assistant, "chat_background", "chat_background_dark")) {
            assertTrue(BackupBinaryFiles.isAllowedPath("${stem}_17500000000001234.jpg"))
        }
    }
}
