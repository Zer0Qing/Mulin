package io.zer0.muse.data.proactive

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.zer0.muse.data.session.MuseDb
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ProactiveBacklogRepositoryTest {
    private lateinit var db: MuseDb
    private lateinit var repository: ProactiveBacklogRepository

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, MuseDb::class.java)
            .setQueryExecutor(java.util.concurrent.Executor { it.run() })
            .setTransactionExecutor(java.util.concurrent.Executor { it.run() })
            .allowMainThreadQueries()
            .build()
        repository = ProactiveBacklogRepository(
            thoughts = db.pendingThoughtDao(),
            backlog = db.proactiveBacklogDao(),
            schedule = db.proactiveBacklogScheduleDao(),
        )
    }

    @After
    fun tearDown() = db.close()

    @Test
    fun retiresOnlyLegacyAutomaticMilestoneDispatchesIncludingFutureAndClaimedRows() = runTest {
        val now = 2_000_000L
        val created = now - ProactiveBacklogRepository.NORMAL_MINIMUM_INTERVAL_MS
        val day = thought("day", createdAt = created).copy(
            kind = "MILESTONE",
            source = "MILESTONE",
            seed = "相伴第 7 天：一周的陪伴",
        )
        val anniversary = day.copy(id = "year", seed = "相伴一周年：整整一年")
        val messageMilestone = day.copy(id = "message", seed = "第 100 条消息")
        val followUp = thought("follow-up", createdAt = created).copy(seed = "询问周末行程")
        val userWritten = thought("user-written", createdAt = created).copy(
            kind = "REMINDER",
            source = "USER_DEFINED",
            seed = "第 100 条消息之后提醒我复查",
        )
        val handwritten = thought("handwritten", createdAt = created).copy(
            kind = "FOLLOW_UP",
            source = "CONVERSATION",
            seed = "第 100 条消息这个说法只是普通聊天",
        )
        for (entry in listOf(day, anniversary, messageMilestone, followUp, userWritten, handwritten)) {
            db.pendingThoughtDao().upsert(entry)
        }
        val dao = db.proactiveBacklogDao()
        dao.insertIfAbsent(
            ProactiveBacklogDispatchEntity(
                dispatchId = "future",
                thoughtId = day.id,
                assistantId = ASSISTANT,
                sessionId = SESSION,
                nextAttemptAt = now + 5_000,
                createdAt = now,
                updatedAt = now,
            ),
        )
        dao.insertIfAbsent(
            ProactiveBacklogDispatchEntity(
                dispatchId = "claimed", thoughtId = anniversary.id, assistantId = ASSISTANT, sessionId = SESSION,
                state = BacklogDispatchState.CLAIMED, claimUntil = now + 5_000, claimToken = "token",
                createdAt = now, updatedAt = now,
            ),
        )
        dao.insertIfAbsent(
            ProactiveBacklogDispatchEntity(
                dispatchId = "message-dispatch", thoughtId = messageMilestone.id, assistantId = ASSISTANT,
                sessionId = SESSION, nextAttemptAt = now + 5_000, createdAt = now, updatedAt = now,
            ),
        )
        dao.insertIfAbsent(
            ProactiveBacklogDispatchEntity(
                dispatchId = "follow-up-lease", thoughtId = followUp.id, assistantId = ASSISTANT,
                sessionId = SESSION, state = BacklogDispatchState.CLAIMED, claimUntil = now + 5_000,
                claimToken = "follow-up-token", createdAt = now, updatedAt = now,
            ),
        )

        repository.retireMilestoneDispatches(now)

        assertEquals(BacklogDispatchState.EXPIRED, dao.getById("future")?.state)
        assertEquals(BacklogDispatchState.EXPIRED, dao.getById("claimed")?.state)
        assertEquals(BacklogDispatchState.EXPIRED, dao.getById("message-dispatch")?.state)
        val followUpLease = dao.getById("follow-up-lease")
        assertEquals(BacklogDispatchState.CLAIMED, followUpLease?.state)
        assertEquals("follow-up-token", followUpLease?.claimToken)
        assertEquals(now + 5_000, followUpLease?.claimUntil)
        assertEquals(2, repository.reconcile(now, ASSISTANT, SESSION))
        assertEquals(
            setOf(userWritten.id, handwritten.id),
            dao.getAll().filter {
                it.state == BacklogDispatchState.READY
            }.map { it.thoughtId }.toSet(),
        )
    }

    @Test
    fun reconcileAddsOnlyOldOpenUnsurfacedAndUnexpiredThoughtsIdempotently() = runTest {
        val now = 2_000_000L
        val cutoff = now - ProactiveBacklogRepository.NORMAL_MINIMUM_INTERVAL_MS
        db.pendingThoughtDao().upsert(thought("eligible", createdAt = cutoff))
        db.pendingThoughtDao().upsert(thought("recent", createdAt = cutoff + 1))
        db.pendingThoughtDao().upsert(thought("surfaced", createdAt = cutoff, lastSurfacedAt = 1L))
        db.pendingThoughtDao().upsert(thought("expired", createdAt = cutoff, expiresAt = now))
        db.pendingThoughtDao().upsert(thought("other-assistant", assistantId = "other", createdAt = cutoff))

        assertEquals(1, repository.reconcile(now, ASSISTANT, SESSION))
        assertEquals(0, repository.reconcile(now, ASSISTANT, SESSION))
        assertEquals(listOf("eligible"), db.proactiveBacklogDao().getAll().map { it.thoughtId })
        assertEquals(ThoughtStatus.EXPIRED.name, db.pendingThoughtDao().getById("expired")?.status)
        assertNull(db.proactiveBacklogDao().findByThoughtId("recent"))
        assertNull(db.proactiveBacklogDao().findByThoughtId("surfaced"))
        assertNull(db.proactiveBacklogDao().findByThoughtId("other-assistant"))
    }

    private fun thought(
        id: String,
        assistantId: String = ASSISTANT,
        createdAt: Long,
        expiresAt: Long? = null,
        lastSurfacedAt: Long? = null,
    ) = PendingThoughtEntity(
        id = id,
        assistantId = assistantId,
        seed = "seed-$id",
        createdAt = createdAt,
        expiresAt = expiresAt,
        lastSurfacedAt = lastSurfacedAt,
    )

    private companion object {
        const val ASSISTANT = "assistant-1"
        const val SESSION = "session-1"
    }
}
