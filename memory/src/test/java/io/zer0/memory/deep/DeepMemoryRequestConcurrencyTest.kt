package io.zer0.memory.deep

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.zer0.ai.core.Model
import io.zer0.common.ProcessWriteGate
import io.zer0.memory.fact.FactDbProvider
import io.zer0.memory.fact.FactStore
import io.zer0.memory.llm.MemoryLlmClient
import io.zer0.memory.runtime.DefaultMemoryWriteGate
import io.zer0.memory.summary.MemoryDb
import io.zer0.memory.summary.SessionSummaryDao
import io.zer0.memory.summary.SessionSummaryEntity
import io.zer0.memory.summary.SessionSummaryManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.test.runTest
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
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class DeepMemoryRequestConcurrencyTest {
    private lateinit var memoryDb: MemoryDb
    private lateinit var provider: FactDbProvider
    private lateinit var dao: ObservedSummaryDao
    private val sessionId = UUID.randomUUID().toString()
    private val spaceId = "deep-$sessionId"

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        memoryDb = Room.inMemoryDatabaseBuilder(context, MemoryDb::class.java).build()
        provider = FactDbProvider(context)
        dao = ObservedSummaryDao(memoryDb.sessionSummaryDao())
    }

    @After
    fun tearDown() {
        ProcessWriteGate.end()
        provider.releaseAll()
        memoryDb.close()
    }

    @Test
    fun dailyAndSessionEndSendOneRequestForTheSameSuccessfulSnapshot() = runTest {
        val original = seed()
        val work = newWork()
        val daily = async { work.processor.processDirtySessions(work.manager, null) }
        work.llm.firstCall.await()
        val closing = async(CoroutineName(WAITING_READER)) { work.process(sessionId) }
        assertEquals(original, dao.waitingRead.await())
        work.llm.finishFirst.complete(Unit)

        assertEquals(1, daily.await().factsAdded)
        assertEquals(0, closing.await())
        assertEquals(1, work.llm.requests.size)
        assertEquals(original.summary, read().snapshot)
        assertEquals(listOf(ORIGINAL_FACT), facts(spaceId))
    }

    @Test
    fun dailySkipsTheSnapshotAlreadyProcessedBySessionEnd() = runTest {
        val original = seed()
        val work = newWork()
        val closing = async { work.process(sessionId) }
        work.llm.firstCall.await()
        val daily = async(CoroutineName(WAITING_READER)) {
            work.processor.processDirtySessions(work.manager, null)
        }
        assertEquals(listOf(original), dao.waitingDirtyRead.await())
        work.llm.finishFirst.complete(Unit)

        assertEquals(1, closing.await())
        assertEquals(0, daily.await().processed)
        assertEquals(1, work.llm.requests.size)
        assertEquals(original.summary, read().snapshot)
        assertEquals(listOf(ORIGINAL_FACT), facts(spaceId))
    }

    @Test
    fun sameSessionIdWithEditedSummaryIsProcessedByTheNewInvocation() = runTest {
        val original = seed()
        val work = newWork()
        val inFlight = async { work.process(sessionId) }
        work.llm.firstCall.await()
        val oldWaiter = async(CoroutineName(WAITING_READER)) { work.process(sessionId) }
        assertEquals(original, dao.waitingRead.await())
        val edited = edit(original)
        work.llm.finishFirst.complete(Unit)

        assertEquals(0, inFlight.await())
        assertEquals(0, oldWaiter.await())
        assertEquals(edited, read())
        assertEquals(1, work.llm.requests.size)

        assertEquals(1, work.process(sessionId))
        assertEquals(2, work.llm.requests.size)
        assertTrue(EDITED_FACT in work.llm.requests.last())
        assertEquals(edited.summary, read().snapshot)
        assertEquals(listOf(EDITED_FACT), facts(spaceId))
    }

    @Test
    fun dailyAuthorizesTheNewRevisionAfterWaitingForTheSessionLock() = runTest {
        val original = seed()
        val work = newWork()
        val inFlight = async { work.process(sessionId) }
        work.llm.firstCall.await()
        val authorizedRevisions = CopyOnWriteArrayList<Long>()
        val isAuthorized: () -> Boolean = { true }
        val daily = async(CoroutineName(WAITING_READER)) {
            work.processor.processDirtySessions(work.manager, null, authorizeSession = {
                authorizedRevisions.add(it.summaryRevision)
                isAuthorized
            })
        }
        assertEquals(listOf(original), dao.waitingDirtyRead.await())
        val edited = edit(original)
        work.llm.finishFirst.complete(Unit)

        assertEquals(0, inFlight.await())
        assertEquals(1, daily.await().factsAdded)
        assertEquals(listOf(edited.summaryRevision), authorizedRevisions.toList())
        assertEquals(2, work.llm.requests.size)
        assertEquals(listOf(EDITED_FACT), facts(spaceId))
    }

    @Test
    fun identicalSummariesInDifferentSpacesEachSendARequest() = runTest {
        val original = seed()
        val otherSpace = "$spaceId-other"
        val otherSession = "$sessionId-other"
        dao.upsert(original.copy(sessionId = otherSession, spaceId = otherSpace))
        val work = newWork()
        work.llm.finishFirst.complete(Unit)

        assertEquals(2, work.processor.processDirtySessions(work.manager, null).factsAdded)
        assertEquals(2, work.llm.requests.size)
        assertEquals(listOf(ORIGINAL_FACT), facts(spaceId))
        assertEquals(listOf(ORIGINAL_FACT), facts(otherSpace))
    }

    @Test
    fun movingTheSpaceWithoutChangingRevisionInvalidatesTheOldResult() = runTest {
        val original = seed()
        val movedSpace = "$spaceId-moved"
        val work = newWork()
        val inFlight = async { work.process(sessionId) }
        work.llm.firstCall.await()
        assertEquals(1, dao.migrateSpace(spaceId, movedSpace))
        work.llm.finishFirst.complete(Unit)

        assertEquals(0, inFlight.await())
        assertEquals(original.copy(spaceId = movedSpace), read())
        assertEquals(1, work.llm.requests.size)
        assertTrue(facts(spaceId).isEmpty())
        assertEquals(1, work.process(sessionId))
        assertEquals(2, work.llm.requests.size)
        assertEquals(listOf(ORIGINAL_FACT), facts(movedSpace))
    }

    @Test
    fun restoreInvalidatesTheInFlightAndWaitingWorkButAFreshInvocationCanRetry() = runTest {
        val original = seed()
        val work = newWork()
        val inFlight = async { work.process(sessionId) }
        work.llm.firstCall.await()
        val waiting = async(CoroutineName(WAITING_READER)) { work.process(sessionId) }
        assertEquals(original, dao.waitingRead.await())
        ProcessWriteGate.begin()
        ProcessWriteGate.end()
        work.llm.finishFirst.complete(Unit)

        assertEquals(0, inFlight.await())
        assertEquals(0, waiting.await())
        assertEquals(1, work.llm.requests.size)
        assertEquals(original, read())
        assertTrue(facts(spaceId).isEmpty())
        assertEquals(1, work.process(sessionId))
        assertEquals(2, work.llm.requests.size)
    }

    @Test
    fun revocationPreventsTheQueuedRequestAndLeavesTheSnapshotRetryable() = runTest {
        val original = seed()
        val work = newWork()
        val authorized = AtomicBoolean(true)
        val inFlight = async { work.process(sessionId, authorized::get) }
        work.llm.firstCall.await()
        val waiting = async(CoroutineName(WAITING_READER)) {
            work.process(sessionId, authorized::get)
        }
        assertEquals(original, dao.waitingRead.await())
        authorized.set(false)
        work.llm.finishFirst.complete(Unit)

        assertEquals(0, inFlight.await())
        assertEquals(0, waiting.await())
        assertEquals(1, work.llm.requests.size)
        assertEquals(original, read())
        assertTrue(facts(spaceId).isEmpty())
        assertEquals(1, work.process(sessionId))
        assertEquals(2, work.llm.requests.size)
    }

    @Test
    fun cancellationDiscardsTheInFlightAndQueuedWorkWithoutConsumingTheSnapshot() = runTest {
        val original = seed()
        val work = newWork()
        val inFlight = async { work.process(sessionId) }
        work.llm.firstCall.await()
        val waiting = async(CoroutineName(WAITING_READER)) { work.process(sessionId) }
        assertEquals(original, dao.waitingRead.await())
        waiting.cancelAndJoin()
        inFlight.cancelAndJoin()

        assertTrue(inFlight.isCancelled && waiting.isCancelled)
        assertEquals(1, work.llm.requests.size)
        assertEquals(original, read())
        assertTrue(facts(spaceId).isEmpty())
        assertEquals(1, work.process(sessionId))
        assertEquals(2, work.llm.requests.size)
    }

    @Test
    fun failedRequestDoesNotPreventAWaitingInvocationFromProcessingTheSnapshot() = runTest {
        val original = seed()
        val work = newWork()
        val inFlight = async { work.process(sessionId) }
        work.llm.firstCall.await()
        val waiting = async(CoroutineName(WAITING_READER)) { work.process(sessionId) }
        assertEquals(original, dao.waitingRead.await())
        work.llm.finishFirst.completeExceptionally(UnsupportedOperationException("Model unavailable"))

        assertEquals(0, inFlight.await())
        assertEquals(1, waiting.await())
        assertEquals(2, work.llm.requests.size)
        assertEquals(original.summary, read().snapshot)
        assertEquals(listOf(ORIGINAL_FACT), facts(spaceId))
    }

    @Test
    fun matchingSummaryAndSnapshotStillRetiresAProjectionWhenReplacementIsPending() = runTest {
        val store = provider.getFactStore("default")
        store.stageSessionFacts("old-$sessionId", sessionId, 1, listOf(FactStore.Fact(fact = ORIGINAL_FACT)), "main", spaceId)
        store.publishSessionFacts("old-$sessionId", sessionId, 1)
        val original = seed()
        dao.upsert(original.copy(snapshot = original.summary, factReplacementRequired = true))
        assertEquals(listOf(ORIGINAL_FACT), facts(spaceId))
        val work = newWork()

        assertEquals(0, work.process(sessionId))
        assertEquals(0, work.llm.requests.size)
        assertTrue(facts(spaceId).isEmpty())
        assertFalse(read().factReplacementRequired)
    }

    private suspend fun seed(): SessionSummaryEntity = SessionSummaryEntity(
        sessionId = sessionId,
        createdAt = "2026-11-20T10:00:00Z",
        updatedAt = "2026-11-20T10:00:00Z",
        summary = "- $ORIGINAL_FACT",
        spaceId = spaceId,
        summaryRevision = 2,
        sourceFingerprint = "source-2",
    ).also { dao.upsert(it) }

    private suspend fun edit(original: SessionSummaryEntity): SessionSummaryEntity = original.copy(
        summary = "- $EDITED_FACT",
        summaryRevision = original.summaryRevision + 1,
        sourceFingerprint = "source-3",
        factReplacementRequired = true,
    ).also { dao.upsert(it) }

    private suspend fun read() = checkNotNull(dao.get(sessionId))

    private suspend fun facts(space: String): List<String> =
        provider.getFactStore("default").getByScopeAndSpace("main", space).map { it.fact }

    private fun newWork(): ExtractionWork {
        val llm = RecordingLlm()
        return ExtractionWork(
            DeepMemoryProcessor(provider, llm, DefaultMemoryWriteGate()),
            SessionSummaryManager(dao, llm),
            llm,
        )
    }

    private class ExtractionWork(
        val processor: DeepMemoryProcessor,
        val manager: SessionSummaryManager,
        val llm: RecordingLlm,
    ) {
        suspend fun process(sessionId: String, isAuthorized: () -> Boolean = { true }): Int =
            processor.processSession(sessionId, manager, null, isAuthorized = isAuthorized)
    }

    private class ObservedSummaryDao(private val dao: SessionSummaryDao) : SessionSummaryDao by dao {
        val waitingRead = CompletableDeferred<SessionSummaryEntity?>()
        val waitingDirtyRead = CompletableDeferred<List<SessionSummaryEntity>>()

        override suspend fun get(sessionId: String): SessionSummaryEntity? {
            val snapshot = dao.get(sessionId)
            if (currentCoroutineContext()[CoroutineName]?.name == WAITING_READER) waitingRead.complete(snapshot)
            return snapshot
        }

        override suspend fun getDirty(): List<SessionSummaryEntity> {
            val snapshot = dao.getDirty()
            if (currentCoroutineContext()[CoroutineName]?.name == WAITING_READER) waitingDirtyRead.complete(snapshot)
            return snapshot
        }
    }

    private class RecordingLlm : MemoryLlmClient {
        val requests = CopyOnWriteArrayList<String>()
        val firstCall = CompletableDeferred<Unit>()
        val finishFirst = CompletableDeferred<Unit>()

        override suspend fun callText(
            systemPrompt: String,
            userContent: String,
            model: Model?,
            temperature: Float,
            maxTokens: Int,
            timeoutMs: Long,
        ): String {
            requests.add(userContent)
            if (firstCall.complete(Unit)) finishFirst.await()
            val fact = if (EDITED_FACT in userContent) EDITED_FACT else ORIGINAL_FACT
            return """[{"fact":"$fact","source":"user_explicit","importance":1}]"""
        }
    }

    private companion object {
        const val WAITING_READER = "deep-memory-queued-reader"
        const val ORIGINAL_FACT = "用户在阳台养了两盆迷迭香"
        const val EDITED_FACT = "用户在阳台养了三盆迷迭香"
    }
}
