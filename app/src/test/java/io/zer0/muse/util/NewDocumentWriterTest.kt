package io.zer0.muse.util

import io.zer0.muse.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class NewDocumentWriterTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun failedAndCancelledWritesRemoveOnlyUnfinishedTargetsAndReportRefusals() = runBlocking {
        var attempts = 0
        var warned = false
        suspend fun write(remove: Boolean, failure: Exception?) = saveNewOutput(
            R.string.workspace_export_failed,
            {
                attempts++
                remove
            },
            { warned = true },
        ) { if (failure != null) throw failure }
        assertNull(write(false, null))
        assertEquals(0, attempts)
        assertEquals(R.string.workspace_export_failed, write(true, IOException()))
        assertEquals(R.string.workspace_export_incomplete, write(false, IOException()))
        val cancellation = CancellationException("closed")
        val failure = runCatching { write(false, cancellation) }.exceptionOrNull()
        assertTrue(failure is CancellationException)
        assertEquals(cancellation.message, failure?.message)
        assertTrue(warned)
        assertEquals(3, attempts)
    }

    @Test
    fun zeroRowsAndWriteFailuresAreNeverPublishedAsSuccess() {
        var removed = 0
        assertThrows(IllegalStateException::class.java) {
            publishDownload({}, { 0 }, {
                removed++
                true
            })
        }
        assertThrows(IncompleteDownload::class.java) {
            publishDownload({ throw IOException() }, { error("must not publish") }, {
                removed++
                false
            })
        }
        publishDownload({}, { 1 }, {
            removed++
            true
        })
        assertEquals(2, removed)
    }

    @Test
    fun duplicateDownloadsNeverOverwriteTheExistingFile() {
        val dir = folder.newFolder()
        val original = File(dir, "diagram.svg").apply { writeText("original") }
        val copy = writeUniqueDownload(dir, original.name, "copy".encodeToByteArray())
        assertEquals("diagram(1).svg", copy.name)
        assertEquals("original", original.readText())
        assertEquals("copy", copy.readText())
    }
}
