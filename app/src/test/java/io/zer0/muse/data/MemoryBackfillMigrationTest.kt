package io.zer0.muse.data

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import io.zer0.memory.ticker.MemoryTicker
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.data.session.SessionRepository
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MemoryBackfillMigrationTest {
    private val sessions = mockk<SessionRepository>()
    private val ticker = mockk<MemoryTicker>(relaxed = true)
    private val settings = mockk<SettingsRepository>(relaxed = true)
    private val assistants = mockk<AssistantRepository>()
    private val migration = MemoryBackfillMigration(sessions, ticker, settings, assistants)
    private val session = SessionEntity("a", "history", 1, 1)

    init {
        every { settings.memoryBackfillMigrationDoneFlow } returns flowOf(false)
        every { settings.memoryEnabledFlow } returns flowOf(true)
        every { settings.tryStartMemoryBackfillMigration() } returns true
        coEvery { settings.getSelectedModel() } returns null
        coEvery { ticker.getAllSummarizedSessionIds() } returns emptySet()
        coEvery { sessions.getAllActiveSessionsForBackfill() } returns listOf(session)
        coEvery { sessions.getSessionById(session.id) } returns session
        coEvery { assistants.getById("default") } returns AssistantEntity("default", "Assistant")
    }

    @Test
    fun failedSessionScanCanRetryWithoutWritingDone() = runBlocking {
        coEvery { sessions.getAllActiveSessionsForBackfill() } throws java.io.IOException("read")
        assertFalse(migration.migrateIfNeeded())
        coVerify(exactly = 0) { settings.saveMemoryBackfillMigrationDone(true) }
        verify { settings.releaseMemoryBackfillMigration() }
        coEvery { sessions.getAllActiveSessionsForBackfill() } returns emptyList()
        assertFalse(migration.migrateIfNeeded())
        coVerify(exactly = 1) { settings.saveMemoryBackfillMigrationDone(true) }
    }

    @Test
    fun failedSummaryScanDoesNotTriggerRegeneration() = runBlocking {
        coEvery { ticker.getAllSummarizedSessionIds() } throws java.io.IOException("read")
        assertFalse(migration.migrateIfNeeded())
        coVerify(exactly = 0) { sessions.getAllMessagesForBackfill(any()) }
        coVerify(exactly = 0) { settings.saveMemoryBackfillMigrationDone(true) }
    }

    @Test
    fun failedMessageQueryIsNotAnEmptyConversation() = runBlocking {
        coEvery { sessions.getAllMessagesForBackfill(session.id) } throws java.io.IOException("read")
        assertTrue(migration.migrateIfNeeded())
        verify { ticker.reportBackfillProgress(match { it.done && it.failed == 1 && it.processed == 1 }) }
        coVerify(exactly = 0) { settings.saveMemoryBackfillMigrationDone(true) }
    }

    @Test
    fun authorizationChangeBeforeFirstRowDoesNotClaimAllRowsWereProcessed() = runBlocking {
        every { settings.memoryEnabledFlow } returnsMany listOf(flowOf(true), flowOf(false))
        assertTrue(migration.migrateIfNeeded())
        verify { ticker.reportBackfillProgress(match { it.processed == 0 && it.done }) }
        coVerify(exactly = 0) { settings.saveMemoryBackfillMigrationDone(true) }
    }
}
