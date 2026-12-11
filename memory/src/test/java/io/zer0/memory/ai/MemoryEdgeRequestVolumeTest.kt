package io.zer0.memory.ai

import io.zer0.ai.core.Model
import io.zer0.ai.core.UtilityPurpose
import io.zer0.ai.core.UtilityRequestOrigin
import io.zer0.ai.core.UtilityTrigger
import io.zer0.memory.ai.MemoryEdgeBuilderTest.FakeLinkDao
import io.zer0.memory.fact.FactStore
import io.zer0.memory.llm.MemoryLlmClient
import io.zer0.memory.runtime.MemoryScopeKey
import io.zer0.memory.runtime.MemoryWriteFence
import io.zer0.memory.runtime.MemoryWriteGate
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException

class MemoryEdgeRequestVolumeTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun twoLargeScansUse42RequestsFor486PairsAndReopenUsesZero() = runBlocking {
        val cache = temporaryFolder.newFile()
        val first = candidates(317)
        val second = candidates(169, space = "second")
        val dao = FakeLinkDao()
        val judge = FakeJudge { response(it) { row -> if (row.b == "fixture-1") "causes" else "none" } }
        val builder = MemoryEdgeBuilder(dao, judge, cache)
        // The previous builder requested each of these same-category pairs individually.
        assertEquals(486, first.existingFacts.size + second.existingFacts.size - 2)
        assertEquals(317, builder.buildEdges(first).categoryEdges)
        assertEquals(169, builder.buildEdges(second).categoryEdges)
        assertEquals(42, judge.requestCount)
        assertEquals(486, judge.pairCount)
        assertEquals(listOf("causes", "causes"), dao.inserted.map { it.linkType })
        assertTrue(dao.inserted.all { it.sourceTitle == "fixture-0" && it.targetTitle == "fixture-1" })
        assertFalse(cache.readText().contains("fixture"))
        assertEquals(484, cache.readLines().size)

        val reopenedJudge = FakeJudge { error("completed judgments were already saved") }
        val reopened = MemoryEdgeBuilder(dao, reopenedJudge, cache)
        reopened.buildEdges(first)
        reopened.buildEdges(second)
        assertEquals(0, reopenedJudge.requestCount)
        assertEquals(2, dao.inserted.size)
    }

    @Test
    fun partialBatchRetriesOnlyUnresolvedPairsAndKeepsStrongEdges() = runBlocking {
        val base = candidates(5)
        val facts = base.existingFacts.map { if (it.id <= 2L) it.copy(entityKey = "fixture-entity") else it }
        val request = base.copy(newFacts = facts.take(1), existingFacts = facts)
        val judge = FakeJudge { call ->
            when (call.trigger) {
                UtilityTrigger.EDGE_BATCH -> """
                    [{"id":5,"relation":"part_of"},{"id":1,"relation":"none"},{"id":2,"relation":"causes"},
                     {"id":2,"relation":"none"},{"id":4,"relation":"invalid"},{"id":99,"relation":"none"}]
                """.trimIndent()
                UtilityTrigger.EDGE_FORMAT_RETRY -> if (call.rows.single().b == "fixture-2") "contradicts" else "none"
                else -> error("unexpected request")
            }
        }
        val dao = FakeLinkDao()
        val builder = MemoryEdgeBuilder(dao, judge)
        builder.buildEdges(request)
        assertEquals(4, judge.requestCount)
        assertEquals(
            mapOf("fixture-1" to "related_to", "fixture-2" to "contradicts", "fixture-5" to "part_of"),
            dao.inserted.associate { it.targetTitle to it.linkType },
        )
        builder.buildEdges(request)
        assertEquals(4, judge.requestCount)
    }

    @Test
    fun legacySingleLabelIsNeverAppliedToAnEntireBatch() = runBlocking {
        val request = candidates(14)
        val calls = mutableListOf<UtilityTrigger>()
        val judge = FakeJudge {
            calls.add(it.trigger)
            if (it.trigger == UtilityTrigger.EDGE_BATCH) "none" else "causes"
        }
        val dao = FakeLinkDao()
        MemoryEdgeBuilder(dao, judge).buildEdges(request)
        assertEquals(1, calls.count { it == UtilityTrigger.EDGE_BATCH })
        assertEquals(12, calls.count { it == UtilityTrigger.EDGE_FORMAT_RETRY })
        assertEquals(2, calls.count { it == UtilityTrigger.EDGE_SINGLE })
        assertEquals(List(14) { "causes" }, dao.inserted.map { it.linkType })
    }

    @Test
    fun concurrentRepeatAndReversedPairReuseCompletedRejections() = runBlocking {
        val request = candidates(2)
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val judge = FakeJudge { call ->
            entered.complete(Unit)
            release.await()
            response(call) { "none" }
        }
        val dao = FakeLinkDao()
        val builder = MemoryEdgeBuilder(dao, judge)
        val first = async { builder.buildEdges(request) }
        withTimeout(5_000) { entered.await() }
        val second = async { builder.buildEdges(request) }
        release.complete(Unit)
        first.await()
        second.await()
        builder.buildEdges(request.copy(newFacts = request.existingFacts.drop(1).take(1), existingFacts = request.existingFacts.take(2)))
        assertEquals(1, judge.requestCount)
        assertTrue(dao.inserted.isEmpty())
    }

    @Test
    fun restoreInvalidatesInFlightJudgmentAndResumesFromCommittedResults() = runBlocking {
        val gate = TestGate()
        val request = candidates(15)
        val dao = FakeLinkDao()
        val cache = temporaryFolder.newFile()
        var calls = 0
        val before = FakeJudge { call ->
            if (++calls == 2) gate.restore()
            response(call) { "none" }
        }
        MemoryEdgeBuilder(dao, before, cache, gate).buildEdges(request)
        assertEquals(2, before.requestCount)
        assertEquals(12, cache.readLines().size)
        assertTrue(dao.inserted.isEmpty())

        val after = FakeJudge { response(it) { "causes" } }
        MemoryEdgeBuilder(dao, after, cache, gate).buildEdges(request)
        assertEquals(1, after.requestCount)
        assertEquals(3, after.pairCount)
        assertEquals(listOf("fixture-13", "fixture-14", "fixture-15"), dao.inserted.map { it.targetTitle })
    }

    @Test
    fun cancellationLeavesACompletedBatchDurableAndSkipsItsInFlightSuccessor() = runBlocking {
        val cache = temporaryFolder.newFile()
        val waiting = CompletableDeferred<Unit>()
        val request = candidates(15)
        val dao = FakeLinkDao()
        val judge = FakeJudge { call ->
            if (call.rows.last().b == "fixture-15") {
                waiting.complete(Unit)
                awaitCancellation()
            }
            response(call) { "none" }
        }
        val job = launch { MemoryEdgeBuilder(dao, judge, cache).buildEdges(request) }
        withTimeout(5_000) { waiting.await() }
        job.cancelAndJoin()
        val reopened = FakeJudge { response(it) { "part_of" } }
        MemoryEdgeBuilder(dao, reopened, cache).buildEdges(request)
        assertEquals(3, reopened.pairCount)
        assertEquals(List(3) { "part_of" }, dao.inserted.map { it.linkType })
    }

    @Test
    fun transportFailureKeepsBaselineAndDoesNotFanOutOrCache() = runBlocking {
        val request = candidates(3)
        val dao = FakeLinkDao()
        val cache = temporaryFolder.newFile()
        val transportFailure = FakeJudge { throw IOException("fixture unavailable") }
        MemoryEdgeBuilder(dao, transportFailure, cache).buildEdges(request)
        assertEquals(1, transportFailure.requestCount)
        assertTrue(cache.readLines().isEmpty())
        assertEquals(List(3) { "related_to" }, dao.inserted.map { it.linkType })
    }

    @Test
    fun changedFactsAndModelsAreEvaluatedAgain() = runBlocking {
        val request = candidates(3)
        val dao = FakeLinkDao()
        val cache = temporaryFolder.newFile()
        val rejected = FakeJudge { response(it) { "none" } }
        val builder = MemoryEdgeBuilder(dao, rejected, cache)
        builder.buildEdges(request)
        val edited = request.existingFacts.map { if (it.id == 3L) it.copy(fact = "edited fixture") else it }
        builder.buildEdges(request.copy(existingFacts = edited))
        assertEquals(2, rejected.requestCount)
        assertEquals(4, rejected.pairCount)
        val changedModel = FakeJudge(route = "other-model") { response(it) { "contradicts" } }
        MemoryEdgeBuilder(dao, changedModel, cache).buildEdges(request.copy(existingFacts = edited))
        assertEquals(3, changedModel.pairCount)
        assertEquals(List(3) { "contradicts" }, dao.inserted.map { it.linkType })
    }

    private fun candidates(count: Int, space: String = "default"): MemoryEdgeBuilder.BuildRequest {
        val facts = (0..count).map {
            FactStore.Fact(id = it + 1L, fact = "fixture-$it", createdAt = "2026-10-16T10:00:00Z")
        }
        return MemoryEdgeBuilder.BuildRequest(facts.take(1), facts, "main", space, llmEnhance = true)
    }

    private data class PairInput(val id: Int, val b: String)
    private data class JudgeCall(val trigger: UtilityTrigger, val rows: List<PairInput>)

    private class FakeJudge(
        private val route: String = "fixture-model",
        private val answer: suspend (JudgeCall) -> String,
    ) : MemoryLlmClient {
        var requestCount = 0
            private set
        var pairCount = 0
            private set

        override suspend fun relationCacheIdentity(model: Model?): List<String> = listOf(route)

        override suspend fun callText(
            systemPrompt: String,
            userContent: String,
            model: Model?,
            temperature: Float,
            maxTokens: Int,
            timeoutMs: Long,
        ): String {
            val origin = checkNotNull(currentCoroutineContext()[UtilityRequestOrigin])
            assertEquals(UtilityPurpose.MEMORY_EDGE, origin.purpose)
            val pairs = if (origin.trigger == UtilityTrigger.EDGE_BATCH) {
                Json.parseToJsonElement(userContent).jsonArray.map { row ->
                    val fields = row.jsonObject
                    PairInput(fields.getValue("id").jsonPrimitive.content.toInt(), fields.getValue("b").jsonPrimitive.content)
                }
            } else {
                listOf(PairInput(1, userContent.substringAfter("\nB: ")))
            }
            requestCount++
            pairCount += pairs.size
            return answer(JudgeCall(origin.trigger, pairs))
        }
    }

    private class TestGate : MemoryWriteGate {
        private var generation = 0L
        fun restore() { generation++ }
        override fun isBlocked(scope: MemoryScopeKey): Boolean = false
        override suspend fun <T> withWritesPaused(scope: MemoryScopeKey, block: suspend () -> T): T = block()
        override fun fence(): MemoryWriteFence = MemoryWriteFence(generation)
        override fun isStale(fence: MemoryWriteFence): Boolean = fence.generation != generation
    }

    private fun response(call: JudgeCall, relation: (PairInput) -> String): String =
        if (call.trigger == UtilityTrigger.EDGE_BATCH) {
            call.rows.asReversed().joinToString(prefix = "[", postfix = "]") { row ->
                """{"id":${row.id},"relation":"${relation(row)}"}"""
            }
        } else {
            relation(call.rows.single())
        }
}
