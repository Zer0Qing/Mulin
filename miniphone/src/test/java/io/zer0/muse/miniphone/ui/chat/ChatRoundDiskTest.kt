package io.zer0.muse.miniphone.ui.chat

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.zer0.muse.miniphone.data.chat.MpOfflineQueueStore
import io.zer0.muse.miniphone.data.db.MiniPhoneDb
import io.zer0.muse.miniphone.data.db.MpActorType
import io.zer0.muse.miniphone.data.db.MpMessageStatus
import io.zer0.muse.miniphone.data.db.MpMessageType
import io.zer0.muse.miniphone.data.db.entity.MpThreadEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ChatRoundDiskTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val name = "mp-round-" + UUID.randomUUID().toString().take(12) + ".db"
    private val thread = "thread"
    private val user = ChatOutgoingMessage(thread, "a", MpActorType.USER, MpMessageType.TEXT, "fixture", status = MpMessageStatus.SENDING)
    private val answer = ChatOutgoingMessage(thread, "a", MpActorType.CHARACTER, MpMessageType.TEXT, "response")
    private val jobs = mutableListOf<Job>()
    private lateinit var db: MiniPhoneDb

    private fun open() = Room.databaseBuilder(context, MiniPhoneDb::class.java, name).allowMainThreadQueries().build()

    @Before
    fun setup() = runBlocking {
        db = open()
        db.threadDao().upsert(MpThreadEntity(id = thread, characterId = "a"))
    }

    @After
    fun close() {
        jobs.forEach { it.cancel() }
        db.close()
        context.deleteDatabase(name)
    }

    private fun writer(job: Job = Job(), onStatus: (String, MpMessageStatus) -> Unit = { _, _ -> }): ChatMessageWriter {
        jobs += job
        return ChatMessageWriter(
            threadId = thread,
            db = db,
            messageDao = db.messageDao(),
            threadDao = db.threadDao(),
            now = { 1L },
            newId = { UUID.randomUUID().toString() },
            onStored = {},
            onStatusChanged = onStatus,
            offlineQueue = MpOfflineQueueStore(db.offlineMessageDao()),
        ).also { it.attach(job) }
    }

    @Test
    fun cancelledOldPage() = runBlocking {
        val oldJob = Job()
        val old = writer(oldJob)
        val id = old.append(user)
        val changed = kotlinx.coroutines.CompletableDeferred<MpMessageStatus>()
        val fresh = writer { key, status -> if (key == id) changed.complete(status) }
        val snapshot = fresh.recoverySnapshots().single()
        assertFalse(fresh.recover(snapshot))
        assertEquals(MpMessageStatus.SENDING, db.messageDao().getMessage(id)?.status)
        oldJob.cancel()
        val status = kotlinx.coroutines.withTimeoutOrNull(3_000) { changed.await() }
        assertEquals(MpMessageStatus.FAILED, status)
        assertEquals(MpMessageStatus.FAILED, db.messageDao().getMessage(id)?.status)
        assertTrue(db.offlineMessageDao().listByThread(thread).isEmpty())
        assertEquals(1, db.messageDao().countInThread(thread))
    }

    @Test
    fun liveReaskCancel() = runBlocking {
        val job = Job()
        val original = writer(job)
        val id = original.append(user)
        val first = original.round(id)
        assertTrue(original.finish(first, MpMessageStatus.SENT, answer))
        original.release(first)
        assertTrue(original.claimRetry(id))
        val result = kotlinx.coroutines.CompletableDeferred<MpMessageStatus>()
        val fresh = writer { key, status -> if (key == id) result.complete(status) }
        assertFalse(fresh.recover(fresh.recoverySnapshots().single()))
        job.cancel()
        assertEquals(MpMessageStatus.SENT, kotlinx.coroutines.withTimeoutOrNull(3_000) { result.await() })
        assertEquals(MpMessageStatus.SENT, db.messageDao().getMessage(id)?.status)
        assertTrue(db.offlineMessageDao().listByThread(thread).isEmpty())
        assertEquals(2, db.messageDao().countInThread(thread))
    }

    @Test
    fun oldPageCommits() = runBlocking {
        val old = writer()
        val id = old.append(user)
        val first = old.round(id)
        val result = kotlinx.coroutines.CompletableDeferred<MpMessageStatus>()
        val fresh = writer { key, status -> if (key == id) result.complete(status) }
        assertFalse(fresh.recover(fresh.recoverySnapshots().single()))
        assertTrue(old.finish(first, MpMessageStatus.SENT, answer))
        old.release(first)
        assertEquals(MpMessageStatus.SENT, kotlinx.coroutines.withTimeoutOrNull(3_000) { result.await() })
        assertEquals(MpMessageStatus.SENT, db.messageDao().getMessage(id)?.status)
        assertEquals(2, db.messageDao().countInThread(thread))
        assertTrue(db.offlineMessageDao().listByThread(thread).isEmpty())
    }

    @Test
    fun reaskReopen() = runBlocking {
        val job = Job()
        val original = writer(job)
        val id = original.append(user)
        val round = original.round(id)
        assertTrue(original.finish(round, MpMessageStatus.SENT, answer))
        original.release(round)
        assertTrue(original.claimRetry(id))
        assertEquals(MpMessageStatus.SENDING, db.messageDao().getMessage(id)?.status)
        job.cancel()
        db.close()
        db = open()
        val recovered = writer()
        val queued = recovered.recoverySnapshots().single()
        assertTrue(recovered.recover(queued))
        assertEquals(MpMessageStatus.SENT, db.messageDao().getMessage(id)?.status)
        assertFalse(recovered.recover(queued))
        assertEquals(2, db.messageDao().countInThread(thread))
        assertTrue(db.offlineMessageDao().listByThread(thread).isEmpty())
        assertEquals("response", db.threadDao().getThread(thread)?.lastMessagePreview)
    }

    @Test
    fun staleSnapshot() = runBlocking {
        val first = writer()
        val id = first.append(user)
        val round = first.round(id)
        val recovery = writer()
        val snapshot = recovery.recoverySnapshots().single()
        assertFalse(recovery.recover(snapshot))
        assertTrue(first.finish(round, MpMessageStatus.SENT, answer))
        first.release(round)
        assertFalse(recovery.recover(snapshot))
        assertEquals(MpMessageStatus.SENT, db.messageDao().getMessage(id)?.status)
        val newer = writer()
        assertTrue(newer.claimRetry(id))
        val current = newer.round(id)
        assertTrue(current.pending != round.pending)
        assertFalse(first.finish(round, MpMessageStatus.FAILED))
        assertFalse(first.finish(round, MpMessageStatus.SENT, answer))
        assertFalse(recovery.recover(snapshot))
        assertEquals(current.pending, db.offlineMessageDao().listByThread(thread).single())
        assertTrue(newer.finish(current, MpMessageStatus.SENT, answer, retry = true))
        newer.release(current)
        db.close()
        db = open()
        assertFalse(writer().recover(snapshot))
        assertEquals(3, db.messageDao().countInThread(thread))
        assertEquals(MpMessageStatus.SENT, db.messageDao().getMessage(id)?.status)
        assertTrue(db.offlineMessageDao().listByThread(thread).isEmpty())
    }

    @Test
    fun recoverAfterReopen() = runBlocking {
        val job = Job()
        val original = writer(job)
        val id = original.append(user)
        val stale = original.recoverySnapshots().single()
        job.cancel()
        db.close()
        db = open()
        val recovery = writer()
        assertFalse(recovery.recover(stale.copy(pending = stale.pending.copy(characterId = "b"))))
        assertTrue(recovery.recover(stale))
        assertFalse(recovery.recover(stale))
        assertEquals(MpMessageStatus.FAILED, db.messageDao().getMessage(id)?.status)
        val nextJob = Job()
        val next = writer(nextJob)
        assertTrue(next.claimRetry(id))
        val current = next.recoverySnapshots().single()
        nextJob.cancel()
        assertFalse(recovery.recover(stale))
        assertEquals(MpMessageStatus.SENDING, db.messageDao().getMessage(id)?.status)
        assertTrue(recovery.recover(current))
        assertEquals(1, db.messageDao().countInThread(thread))
    }

    @Test
    fun replacedSource() = runBlocking {
        val job = Job()
        val original = writer(job)
        val id = original.append(user)
        val stale = original.recoverySnapshots().single()
        job.cancel()
        val replaced = stale.user.copy(createdAt = stale.user.createdAt + 1)
        db.messageDao().insert(replaced)
        assertFalse(writer().recover(stale))
        assertEquals(replaced, db.messageDao().getMessage(id))
        assertEquals(stale.pending, db.offlineMessageDao().listByThread(thread).single())
    }

    @Test
    fun concurrentResend() = runBlocking {
        val initial = writer()
        val id = initial.append(user)
        val first = initial.round(id)
        assertTrue(initial.finish(first, MpMessageStatus.SENT, answer))
        initial.release(first)
        val pages = listOf(writer(), writer())
        val claims = pages.map { page -> async(Dispatchers.IO) { page.claimRetry(id) } }.map { it.await() }
        assertEquals(1, claims.count { it })
        val winner = pages[claims.indexOf(true)]
        val round = winner.round(id)
        db.messageDao().insert(round.user.copy(content = "replacement"))
        assertFalse(winner.finish(round, MpMessageStatus.SENT, answer))
        assertEquals(2, db.messageDao().countInThread(thread))
        assertEquals(round.pending, db.offlineMessageDao().listByThread(thread).single())
    }
}
