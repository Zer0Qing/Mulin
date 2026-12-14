package io.zer0.memory.fact

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.zer0.ai.core.Model
import io.zer0.common.ProcessWriteGate
import io.zer0.memory.llm.MemoryLlmClient
import io.zer0.memory.runtime.DefaultMemoryWriteGate
import io.zer0.memory.runtime.MemoryWriteFence
import io.zer0.memory.runtime.MemoryWriteGate
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class LlmFactConsolidatorConcurrencyTest {
    private lateinit var db: FactDb
    private lateinit var store: FactStore

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        db = Room.inMemoryDatabaseBuilder(context, FactDb::class.java).build()
        store = FactStore(db.factDao(), db)
    }

    @After
    fun tearDown() {
        ProcessWriteGate.end()
        db.close()
    }

    @Test
    fun dailyAndStrictManualConsolidationSendOneRequestForAnAlreadyMergedCluster() = runTest {
        seedPair()
        val gate = EntryGate()
        val llm = RecordingLlm()
        val consolidator = LlmFactConsolidator(llm, writeGate = gate)
        val daily = async { consolidator.consolidateAll(store) }
        llm.firstCall.await()
        val manual = async { consolidator.consolidate(store, SCOPE, SPACE, strict = true) }
        gate.secondEntry.await()
        llm.finishFirst.complete(MERGED)

        assertEquals(1, daily.await())
        assertEquals(0, manual.await())
        assertEquals(1, llm.requests.size)
        assertEquals(listOf(MERGED), facts())
    }

    @Test
    fun staleMergeCannotOverwriteAnEditAndTheNextRequestSeesTheNewText() = runTest {
        val updatedId = seedPair()
        val llm = RecordingLlm()
        val consolidator = LlmFactConsolidator(llm)
        val inFlight = async { consolidator.consolidate(store, SCOPE, SPACE) }
        llm.firstCall.await()
        assertTrue(store.applyFieldUpdates(updatedId, SCOPE, SPACE, EDITED, null, null, null))
        llm.finishFirst.complete(MERGED)

        assertEquals(0, inFlight.await())
        assertEquals(1, llm.requests.size)
        assertEquals(EDITED, store.getById(updatedId)?.fact)
        assertEquals(setOf(SHORT, EDITED), facts().toSet())

        assertEquals(1, consolidator.consolidate(store, SCOPE, SPACE, strict = true))
        assertEquals(2, llm.requests.size)
        assertTrue(EDITED in llm.requests.last())
        assertEquals(listOf(EDITED), facts())
    }

    @Test
    fun pinningAMemberDuringTheRequestPreservesBothFacts() = runTest {
        val memberId = seedPair()
        val llm = RecordingLlm()
        val consolidator = LlmFactConsolidator(llm)
        val inFlight = async { consolidator.consolidate(store, SCOPE, SPACE) }
        llm.firstCall.await()
        assertTrue(store.setPinned(memberId, true, SCOPE, SPACE))
        llm.finishFirst.complete(MERGED)

        assertEquals(0, inFlight.await())
        assertEquals(0, consolidator.consolidate(store, SCOPE, SPACE))
        assertEquals(1, llm.requests.size)
        assertEquals(setOf(SHORT, MERGED), facts().toSet())
        assertTrue(store.getById(memberId)?.pinnedAt != null)
    }

    @Test
    fun identicalInputsInDifferentSpacesAreEachProcessed() = runTest {
        val otherSpace = "garden"
        seedPair()
        seedPair(otherSpace)
        val llm = RecordingLlm()
        val consolidator = LlmFactConsolidator(llm)
        val first = async { consolidator.consolidate(store, SCOPE, SPACE) }
        llm.firstCall.await()
        val second = async { consolidator.consolidate(store, SCOPE, otherSpace) }
        llm.secondCall.await()
        llm.finishFirst.complete(MERGED)

        assertEquals(1, first.await())
        assertEquals(1, second.await())
        assertEquals(2, llm.requests.size)
        assertEquals(llm.requests.first(), llm.requests.last())
        assertEquals(listOf(MERGED), facts())
        assertEquals(listOf(MERGED), facts(otherSpace))
    }

    @Test
    fun staleFencePreventsAWaitingModelCallAndAFreshManualRunCanRetry() = runTest {
        seedPair()
        val gate = EntryGate()
        val llm = RecordingLlm()
        val consolidator = LlmFactConsolidator(llm, writeGate = gate)
        val first = async { consolidator.consolidateAll(store) }
        llm.firstCall.await()
        val second = async { consolidator.consolidate(store, SCOPE, SPACE) }
        gate.secondEntry.await()
        ProcessWriteGate.begin()
        ProcessWriteGate.end()
        llm.finishFirst.complete(MERGED)

        assertEquals(0, first.await())
        assertEquals(0, second.await())
        assertEquals(1, llm.requests.size)
        assertEquals(setOf(SHORT, MERGED), facts().toSet())
        assertEquals(1, consolidator.consolidate(store, SCOPE, SPACE, strict = true))
        assertEquals(2, llm.requests.size)
    }

    @Test
    fun fenceAlreadyStaleAtEntrySendsNoModelRequest() = runTest {
        seedPair()
        val gate = DefaultMemoryWriteGate()
        val fence = gate.fence()
        ProcessWriteGate.begin()
        ProcessWriteGate.end()
        val llm = RecordingLlm()
        llm.finishFirst.complete(MERGED)
        val consolidator = LlmFactConsolidator(llm, writeGate = gate)

        assertEquals(0, consolidator.consolidate(store, SCOPE, SPACE, fence = fence))
        assertEquals(0, llm.requests.size)
        assertEquals(setOf(SHORT, MERGED), facts().toSet())
    }

    @Test
    fun cancellationReleasesTheTargetAndLeavesTheClusterForTheNextRequest() = runTest {
        seedPair()
        val gate = EntryGate()
        val llm = RecordingLlm()
        val consolidator = LlmFactConsolidator(llm, writeGate = gate)
        val first = async { consolidator.consolidate(store, SCOPE, SPACE) }
        llm.firstCall.await()
        val second = async { consolidator.consolidate(store, SCOPE, SPACE, strict = true) }
        gate.secondEntry.await()
        first.cancelAndJoin()

        assertTrue(first.isCancelled)
        assertEquals(1, second.await())
        assertEquals(2, llm.requests.size)
        assertEquals(listOf(MERGED), facts())
    }

    @Test
    fun aSkippedClusterRemainsAvailableForStrictManualConsolidation() = runTest {
        seedPair()
        val gate = EntryGate()
        val llm = RecordingLlm()
        val consolidator = LlmFactConsolidator(llm, writeGate = gate)
        val daily = async { consolidator.consolidateAll(store) }
        llm.firstCall.await()
        val manual = async { consolidator.consolidate(store, SCOPE, SPACE, strict = true) }
        gate.secondEntry.await()
        llm.finishFirst.complete("__SKIP__")

        assertEquals(0, daily.await())
        assertEquals(1, manual.await())
        assertEquals(2, llm.requests.size)
        assertEquals(listOf(MERGED), facts())
    }

    private suspend fun seedPair(space: String = SPACE): Long {
        val first = FactEntity(
            fact = SHORT,
            createdAt = "2026-11-20T10:00:00Z",
            importance = 1,
            scope = SCOPE,
            spaceId = space,
        )
        val dao = db.factDao()
        dao.insert(first)
        return dao.insert(first.copy(fact = MERGED, importance = 0))
    }

    private suspend fun facts(space: String = SPACE): List<String> = store.getByScopeAndSpace(SCOPE, space).map { it.fact }

    private class EntryGate(
        private val delegate: MemoryWriteGate = DefaultMemoryWriteGate(),
    ) : MemoryWriteGate by delegate {
        private val entries = AtomicInteger()
        val secondEntry = CompletableDeferred<Unit>()

        override fun fence(): MemoryWriteFence {
            val fence = delegate.fence()
            if (entries.incrementAndGet() == 2) secondEntry.complete(Unit)
            return fence
        }
    }

    private class RecordingLlm : MemoryLlmClient {
        val requests = CopyOnWriteArrayList<String>()
        val firstCall = CompletableDeferred<Unit>()
        val secondCall = CompletableDeferred<Unit>()
        val finishFirst = CompletableDeferred<String>()

        override suspend fun callText(
            systemPrompt: String,
            userContent: String,
            model: Model?,
            temperature: Float,
            maxTokens: Int,
            timeoutMs: Long,
        ): String {
            requests.add(userContent)
            if (firstCall.complete(Unit)) return finishFirst.await()
            secondCall.complete(Unit)
            return if (EDITED in userContent) EDITED else MERGED
        }
    }

    private companion object {
        const val SCOPE = "main"
        const val SPACE = "work"
        const val SHORT = "用户周二养护迷迭香"
        const val MERGED = "用户周二养护迷迭香并记录土壤湿度"
        const val EDITED = "用户周二养护迷迭香并记录土壤湿度和温度"
    }
}
