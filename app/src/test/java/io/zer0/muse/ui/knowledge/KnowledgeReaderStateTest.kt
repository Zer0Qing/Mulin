package io.zer0.muse.ui.knowledge

import android.app.Application
import android.content.ContextWrapper
import android.util.AtomicFile
import androidx.test.core.app.ApplicationProvider
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.data.knowledge.KnowledgeDocEntity
import io.zer0.muse.ui.screen.KnowledgeSearchPassage
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class KnowledgeReaderStateTest {
    @get:Rule
    val directory = TemporaryFolder()

    private val context by lazy {
        val application = ApplicationProvider.getApplicationContext<Application>()
        val storage = directory.newFolder()
        object : ContextWrapper(application) {
            override fun getNoBackupFilesDir(): File = storage
        }
    }

    private val document = KnowledgeDocEntity(id = "document", kbId = "library", title = "Lab", content = "signal level", createdAt = 1L)

    private fun source(document: KnowledgeDocEntity, revision: String, epoch: String = "epoch") = KnowledgeReaderSource(
        document = document,
        version = knowledgeReaderVersion(document, epoch, revision),
        generation = ProcessWriteGate.generation,
        originalText = document.content,
        completeBody = true,
    )

    @Test
    @Config(shadows = [AtomicFileRenameShadow::class])
    fun positionMarksAndTextSizeSurviveReopenAndEditsAreIdempotent() = runBlocking {
        val current = source(document, "revision-1")
        val store = KnowledgeReaderState(context)
        val original = KnowledgeReaderMark(0, 6, KnowledgeReaderMarkKind.NOTE, "before")
        val edited = original.copy(note = "after")
        val favorite = original.copy(kind = KnowledgeReaderMarkKind.FAVORITE, note = "")
        val saved = store.change(current, { true }) {
            it.save(original).save(edited).save(favorite).copy(position = 4)
        }
        assertNotNull("The current source must accept the write", saved)
        store.setTypeSize(KnowledgeReaderTypeSize.LARGE)

        val reopened = KnowledgeReaderState(context)
        val actual = reopened.read(current)
        assertEquals(4, actual.position)
        assertEquals(listOf(edited, favorite), actual.marks)
        assertEquals(KnowledgeReaderTypeSize.LARGE, reopened.readTypeSize())
        val removed = reopened.change(current, { true }) { it.remove(edited).remove(edited) }
        assertNotNull("The current source must accept the removal", removed)
        assertEquals(listOf(favorite), store.read(current).marks)
    }

    @Test
    fun revisionSpaceAndRestoreChangesHideOldMarksAndDeniedWritesAreNoOps() = runBlocking {
        val current = source(document, "revision-1")
        val store = KnowledgeReaderState(context)
        val mark = KnowledgeReaderMark(0, 6, KnowledgeReaderMarkKind.HIGHLIGHT)
        assertNotNull("The current source must accept the write", store.change(current, { true }) { it.save(mark) })

        assertNull(store.change(current, { false }) { it.remove(mark) })
        assertEquals(listOf(mark), store.read(current).marks)
        assertTrue(store.read(source(document, "revision-2")).marks.isEmpty())
        assertTrue(store.read(source(document, "revision-1", epoch = "after-restore")).marks.isEmpty())
        assertTrue(store.read(source(document.copy(kbId = "another-library"), "revision-1")).marks.isEmpty())
        assertTrue(store.read(source(document.copy(id = "other-doc"), "revision-1")).marks.isEmpty())
    }

    @Test
    fun duplicateTextUsesOnlyVerifiedOffsetsAndReturnsEveryLocalHit() {
        val body = "Signal level\n\nSignal level"
        val reading = buildKnowledgeReaderText(document.copy(content = body), body)
        assertNull(reading.locate("Signal level", null))
        assertEquals(14, reading.locate("Signal level", null, inlineOffset = 14))
        assertNull(reading.locate("Old revision text", null, inlineOffset = 14))
        assertEquals(listOf(0, 14), reading.search("signal").map { it.bodyOffset })
    }

    @Test
    fun chapterAndPaginationAnchorsUseCurrentCharactersWithoutSplittingSurrogates() {
        val body = "# First\n\n" + "x".repeat(11_990) + "🚦 x\n\n## Last\nCurrent"
        val reading = buildKnowledgeReaderText(document.copy(content = body, fileType = "md"), body)
        val chapter = reading.anchors.last()
        assertEquals("Last", chapter.label)
        assertEquals(body.indexOf("## Last"), chapter.offset)
        assertEquals(body, reading.pages.indices.joinToString("") { reading.pageText(it) })
        assertFalse(reading.pages.any { body[it].isLowSurrogate() })
        assertEquals(1, reading.pageAt(chapter.offset))
    }

    @Test
    fun lateSearchCannotUndoManualPagingEvenAfterRelease() = runBlocking {
        val text = "Signal first\n" + "x".repeat(12_025) + "\nSignal second"
        val reading = buildKnowledgeReaderText(document.copy(content = text), text)
        val pending = kotlinx.coroutines.CompletableDeferred<Int>()
        val entry = KnowledgeEntryPosition()
        var page = 0
        val response = launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            val hit = pending.await()
            entry.claim(resolved = true, historyReady = true, hit = hit, history = text.lastIndex)?.let {
                page = reading.pageAt(it)
            }
        }
        entry.takeOver()
        page = reading.pageAt(text.lastIndex)
        assertEquals(1, page)
        pending.complete(requireNotNull(reading.search("Signal").first().bodyMatch).first)
        response.join()
        assertEquals(1, page)
        assertNull(entry.claim(true, true, 0, 0))
        val untouched = KnowledgeEntryPosition()
        assertEquals(0, untouched.claim(true, true, 0, text.lastIndex))
        assertNull(untouched.claim(true, true, text.lastIndex, 0))
    }

    @Test
    fun readerSearchSelectsTheExactLaterHitAndPreservesItsExcerptRange() {
        val body = "Signal first\n" + "x".repeat(12_025) + "\nSignal second and signal third"
        val reading = buildKnowledgeReaderText(document.copy(content = body), body)
        val selected = reading.search("signal")[1]
        val start = body.indexOf("Signal second")

        assertEquals(1, reading.pageAt(start))
        assertEquals(start until start + "Signal".length, selected.bodyMatch)
        assertEquals("Signal", selected.passage.text.substring(requireNotNull(selected.passage.matchedRange)))
    }

    @Test
    fun indexedSearchFindsTheSelectedTermWithinNormalizedOrDuplicateExcerpts() {
        val body = "signal level\n\nsignal level;\n\nunique   signal again"
        val reading = buildKnowledgeReaderText(document.copy(content = body), body)
        val duplicate = KnowledgeSearchPassage("signal level", null, matchedRange = 0 until 6)
        val second = body.indexOf("signal", startIndex = 1)
        assertNull(reading.locateMatch(duplicate))
        assertEquals(second until second + 6, reading.locateMatch(duplicate.copy(bodyOffset = second)))

        val normalized = KnowledgeSearchPassage("…unique signal again", null, matchedRange = 8 until 14)
        val last = body.lastIndexOf("signal")
        assertEquals(last until last + 6, reading.locateMatch(normalized))
    }

    @Test
    fun selectionTrimsWhitespaceAndRejectsHalfASurrogate() {
        val body = "  🚦 text"
        val mark = readerSelectedMark(body, 12, 0, 4, KnowledgeReaderMarkKind.FAVORITE)
        assertEquals(KnowledgeReaderMark(14, 16, KnowledgeReaderMarkKind.FAVORITE), mark)
        assertNull(readerSelectedMark(body, 12, 3, 4, KnowledgeReaderMarkKind.FAVORITE))
        assertNull(readerSelectedMark(body, 12, 0, 2, KnowledgeReaderMarkKind.NOTE))
    }

    @Implements(AtomicFile::class)
    class AtomicFileRenameShadow {
        companion object {
            @JvmStatic
            @Implementation
            fun rename(source: File, target: File) {
                // Replace the existing file atomically even when the host rename refuses it.
                Files.move(source.toPath(), target.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
            }
        }
    }
}
