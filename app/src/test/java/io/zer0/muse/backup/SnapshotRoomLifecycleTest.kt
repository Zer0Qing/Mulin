package io.zer0.muse.backup

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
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
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class SnapshotRoomLifecycleTest {
    @Test
    fun cachedDaoAndFlowSurviveSnapshotSwapAndRollback() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "snapshot-target.db"
        val source = "snapshot-fixture.db"
        val directory = File(context.cacheDir, "protected-" + System.nanoTime())
        val live = Room.databaseBuilder(context, MuseDb::class.java, name)
            .openHelperFactory(SnapshotOpenHelperFactory)
            .allowMainThreadQueries().build()
        try {
            val dao = live.sessionDao()
            val original = SessionEntity("old", "old", 1, 1)
            dao.insert(original)
            val snapshot = Room.databaseBuilder(context, MuseDb::class.java, source).allowMainThreadQueries().build()
            try {
                snapshot.sessionDao().insert(original.copy(id = "incoming"))
            } finally {
                snapshot.close()
            }
            val observations = Channel<Set<String>>(Channel.UNLIMITED)
            val observer = launch {
                dao.observeAll().collect { rows -> observations.send(rows.mapTo(mutableSetOf()) { it.id }) }
            }
            suspend fun awaitIds(vararg expected: String) {
                withTimeout(10_000L) {
                    while (observations.receive() != expected.toSet()) {
                        // A queued invalidation may repeat the previous snapshot.
                    }
                }
            }
            try {
                awaitIds("old")
                SnapshotOpenHelperFactory.detach(live.openHelper)
                val target = context.getDatabasePath(name)
                val saved = AutoBackupDatabaseRecovery.capture(listOf(target), directory)
                AutoBackupDatabaseRecovery.replace(context.getDatabasePath(source), target)
                reopenSnapshotDatabase(live)
                assertEquals("incoming", dao.getById("incoming")?.id)
                awaitIds("incoming")
                dao.insert(original.copy(id = "post-swap"))
                awaitIds("incoming", "post-swap")
                SnapshotOpenHelperFactory.detach(live.openHelper)
                saved.restore()
                reopenSnapshotDatabase(live)
                assertEquals(original, dao.getById("old"))
                awaitIds("old")
                dao.insert(original.copy(id = "after"))
                awaitIds("old", "after")
                assertEquals(2, dao.count())
            } finally {
                observer.cancelAndJoin()
                observations.cancel()
            }
        } finally {
            live.close()
            context.deleteDatabase(name)
            context.deleteDatabase(source)
            directory.deleteRecursively()
        }
    }
}
