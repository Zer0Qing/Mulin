package io.zer0.muse.rag

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.knowledge.KnowledgeBaseDao
import io.zer0.muse.data.knowledge.KnowledgeBaseEntity
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class KnowledgeIndexOperationsTest {
    @Test
    fun `one active operation owns the progress and keeps the partial result until dismissed`() = runTest {
        val rag = mockk<RagService>()
        val settings = mockk<SettingsRepository>()
        val libraries = mockk<KnowledgeBaseDao>()
        val release = CompletableDeferred<Unit>()
        val config = RagConfig()
        val library = KnowledgeBaseEntity("library", "Notes")
        val target = KnowledgeIndexTarget.Library(library.id, library.name)
        val partial = KnowledgeReindexReport(
            2,
            failures = listOf(KnowledgeReindexFailure("doc", "Original", KnowledgeIndexIssue.SourceMissing, "fixture")),
        )
        coEvery { settings.getRagConfig() } returns config
        coEvery { libraries.getById(library.id) } returns library
        coEvery { rag.reindexKnowledgeLibraries(listOf(library.id), config, null, any(), any()) } coAnswers {
            arg<(Int, Int) -> Unit>(4)(1, 2)
            release.await()
            partial
        }
        val manager = KnowledgeIndexOperations(backgroundScope, rag, settings, libraries)
        assertTrue(manager.start(target))
        runCurrent()
        val running = KnowledgeIndexOperation.Running(target, 1, 2)
        assertEquals(running, manager.state.value)
        manager.clear(running)
        assertEquals(running, manager.state.value)
        assertFalse(manager.start(KnowledgeIndexTarget.KeywordRepair))
        release.complete(Unit)
        runCurrent()

        val completed = KnowledgeIndexOperation.Completed(target, partial)
        assertEquals(completed, manager.state.value)
        manager.clear(completed)
        assertNull(manager.state.value)
        coVerify(exactly = 0) { rag.repairKnowledgeKeywordIndex(any()) }
    }

    @Test
    fun `keyword repair uses its local path without reading embedding settings`() = runTest {
        val rag = mockk<RagService>()
        val settings = mockk<SettingsRepository>()
        val libraries = mockk<KnowledgeBaseDao>()
        coEvery { rag.repairKnowledgeKeywordIndex(any()) } returns Unit
        val manager = KnowledgeIndexOperations(backgroundScope, rag, settings, libraries)
        val target = KnowledgeIndexTarget.KeywordRepair
        assertTrue(manager.start(target))
        runCurrent()
        assertEquals(KnowledgeIndexOperation.Completed(target, KnowledgeReindexReport(0)), manager.state.value)
        coVerify(exactly = 0) { settings.getRagConfig() }
    }
}
