package io.zer0.muse.data

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.zer0.muse.data.session.SessionRepository
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Test

class MemoryBackfillRetryTest {
    @Test
    fun failedSessionReadDoesNotPersistMigrationCompletion() = runBlocking {
        val settings = mockk<SettingsRepository>(relaxed = true)
        every { settings.memoryBackfillMigrationDoneFlow } returns flowOf(false)
        every { settings.tryStartMemoryBackfillMigration() } returns true
        every { settings.memoryEnabledFlow } returns flowOf(true)
        coEvery { settings.getSelectedModel() } returns null
        val sessions = mockk<SessionRepository>()
        coEvery { sessions.getAllActiveSessionsForBackfill() } throws java.io.IOException("fixture")
        val migration = MemoryBackfillMigration(sessions, mockk(relaxed = true), settings, mockk(relaxed = true))
        assertFalse(migration.migrateIfNeeded())
        coVerify(exactly = 0) { settings.saveMemoryBackfillMigrationDone(true) }
    }
}
