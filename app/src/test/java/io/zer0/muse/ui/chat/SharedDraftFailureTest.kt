package io.zer0.muse.ui.chat

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.io.InputStream

class SharedDraftFailureTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun abandonmentRemovesOnlyTheStageAndLeavesBothSourceAndEarlierPublication() = runTest {
        val source = folder.newFile("source.txt").apply { writeText("synthetic source") }
        val accepted = folder.newFile("accepted.txt").apply { writeText("prior attachment") }
        val result = withSharedAttachmentStage<String>(folder.root, { source.inputStream() }) { stage ->
            assertArrayEquals(source.readBytes(), stage.readBytes())
            null
        }
        assertNull(result)
        assertEquals(setOf("source.txt", "accepted.txt"), folder.root.list().orEmpty().toSet())
        assertEquals("synthetic source", source.readText())
        assertEquals("prior attachment", accepted.readText())
    }

    @Test
    fun failedAndCancelledStagesAreNeverPublished() {
        assertThrows(IOException::class.java) {
            runTest {
                withSharedAttachmentStage<Unit>(folder.root, {
                    object : InputStream() {
                        override fun read(): Int = throw IOException("synthetic read failure")
                    }
                }) { error("Broken source was published") }
            }
        }
        assertThrows(CancellationException::class.java) {
            runTest {
                withSharedAttachmentStage<Unit>(folder.root, { byteArrayOf(1).inputStream() }) {
                    throw CancellationException("synthetic cancellation")
                }
            }
        }
        assertEquals(emptyList<String>(), folder.root.list().orEmpty().toList())
    }
}
