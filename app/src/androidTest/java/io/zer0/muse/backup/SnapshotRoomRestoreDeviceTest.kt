package io.zer0.muse.backup

import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.zer0.memory.db.SnapshotOpenHelperFactory
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.session.SessionEntity
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/** Exercises the actual Android WAL connection pool, using only disposable databases. */
@RunWith(AndroidJUnit4::class)
class SnapshotRoomRestoreDeviceTest {
    @Test
    fun existingReadersReceiveTheReplacementAndRollbackAndKeepReceivingEdits() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val prefix = "snapshot-fixture-" + UUID.randomUUID()
        val liveName = "$prefix-live.db"
        val savedName = "$prefix-import.db"
        val directory = File(context.cacheDir, prefix)
        fun open(name: String) = Room.databaseBuilder(context, MuseDb::class.java, name)
            .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
            .openHelperFactory(SnapshotOpenHelperFactory)
            .build()
        val live = open(liveName)
        val dao = live.sessionDao()
        val handle = live.openHelper
        val original = SessionEntity("initial", "Before restore", 1, 1)
        try {
            dao.insert(original)
            assertTrue(handle.writableDatabase.isWriteAheadLoggingEnabled)
            val replacement = open(savedName)
            try {
                replacement.sessionDao().insert(original.copy(id = "imported"))
            } finally {
                replacement.close()
            }

            val observations = Channel<Set<String>>(Channel.UNLIMITED)
            val observer = launch {
                dao.observeAll().collect { rows -> observations.send(rows.mapTo(mutableSetOf()) { it.id }) }
            }
            suspend fun awaitIds(vararg ids: String) {
                withTimeout(20_000L) {
                    while (observations.receive() != ids.toSet()) {
                        // Ignore duplicate invalidations during the handover.
                    }
                }
            }
            try {
                awaitIds("initial")
                val firstConnection = handle.writableDatabase
                val target = context.getDatabasePath(liveName)
                SnapshotOpenHelperFactory.detach(handle)
                assertFalse(firstConnection.isOpen)
                assertTrue(runCatching { handle.writableDatabase }.isFailure)
                val recovery = AutoBackupDatabaseRecovery.capture(listOf(target), directory)
                AutoBackupDatabaseRecovery.replace(context.getDatabasePath(savedName), target)
                reopenSnapshotDatabase(live)
                assertTrue(firstConnection.isOpen)
                assertEquals("imported", dao.getById("imported")?.id)
                awaitIds("imported")
                dao.insert(original.copy(id = "new-on-import"))
                awaitIds("imported", "new-on-import")
                SnapshotOpenHelperFactory.detach(handle)
                recovery.restore()
                reopenSnapshotDatabase(live)
                assertEquals(original, dao.getById(original.id))
                awaitIds("initial")
                dao.insert(original.copy(id = "new-on-original"))
                awaitIds("initial", "new-on-original")
                assertEquals(2, dao.count())
            } finally {
                observer.cancelAndJoin()
                observations.cancel()
            }
        } finally {
            live.close()
            context.deleteDatabase(liveName)
            context.deleteDatabase(savedName)
            directory.deleteRecursively()
        }
    }
}
