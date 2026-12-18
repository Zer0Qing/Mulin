package io.zer0.muse.memory

import androidx.test.core.app.ApplicationProvider
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.Model
import io.zer0.ai.core.UIMessage
import io.zer0.ai.core.UtilityPurpose
import io.zer0.ai.core.UtilityRequestOrigin
import io.zer0.memory.ai.MemoryAutoSaveScheduler
import io.zer0.memory.ai.MemoryEdgeBuilder
import io.zer0.memory.fact.FactDbProvider
import io.zer0.memory.fact.FactStore
import io.zer0.memory.llm.MemoryLlmClient
import io.zer0.memory.runtime.ConversationMemoryAuthorization
import io.zer0.memory.runtime.MemoryScopeKey
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, sdk = [33])
class ConversationMemoryFlowTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun graphQueriesReadOnlyVisibleEdgesAndKeepBothDirections() = runBlocking {
        val provider = FactDbProvider(ApplicationProvider.getApplicationContext())
        val owner = "graph-fixture"
        val space = "graph-space"
        try {
            val store = provider.getFactStore(owner)
            val links = provider.getFactDb(owner).memoryLinkDao()
            for (text in listOf("Silver pear", "Winter morning", "Neon sign")) {
                store.add(FactStore.Fact(fact = text), scope = owner, spaceId = space)
            }
            val ids = store.getByScopeAndSpace(owner, space).map { it.id }
            val (a, b, c) = ids
            val edge = io.zer0.memory.ai.MemoryLinkEntity(
                sourceFactId = a, targetFactId = b, sourceTitle = "fixture".repeat(200), targetTitle = "b",
                spaceId = space, scope = owner, createdAt = "2026-01-01",
            )
            links.insertBatch(List(1100) { edge } + listOf(
                edge.copy(sourceFactId = c, targetFactId = a, weight = 0.95f),
                edge.copy(spaceId = "other", weight = 1f), edge.copy(scope = "other", weight = 1f),
            ))
            assertEquals(setOf(b, c), links.neighborIds(space, owner, a).toSet())
            assertEquals(ids.toSet(), links.linkedFactIds(space, owner).toSet())
            val selected = links.visibleEdges(space, owner, ids + (10000L..10496L), 1000)
            assertEquals(1000, selected.size)
            assertEquals(c, selected.first().sourceFactId)
            assertTrue(links.visibleEdges(space, owner, listOf(b, c), 1000).isEmpty())
        } finally {
            provider.releaseAll()
        }
    }

    @Test
    fun repeatedAutoSaveReusesScopedEdgeWorkAcrossReopen() = runBlocking {
        val provider = FactDbProvider(ApplicationProvider.getApplicationContext())
        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        val owner = "fixture-assistant"
        val space = "fixture-space"
        val primaryLinks = provider.getFactDb("default").memoryLinkDao()
        val scopedLinks = provider.getFactDb(owner).memoryLinkDao()
        val store = provider.getFactStore(owner)
        val fingerprints = temporaryFolder.newFile("fingerprints.json").apply { writeText("{}") }
        val rejects = temporaryFolder.newFile("edge-rejections.txt")
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val extractionCalls = java.util.concurrent.atomic.AtomicInteger()
        val edgeCalls = java.util.concurrent.atomic.AtomicInteger()
        val model = object : MemoryLlmClient {
            override suspend fun relationCacheIdentity(model: Model?): List<String> = listOf("fixture-model")
            override suspend fun callText(
                systemPrompt: String,
                userContent: String,
                model: Model?,
                temperature: Float,
                maxTokens: Int,
                timeoutMs: Long,
            ): String {
                if (currentCoroutineContext()[UtilityRequestOrigin]?.purpose == UtilityPurpose.MEMORY_EDGE) {
                    edgeCalls.incrementAndGet()
                    return """[{"id":1,"relation":"causes"},{"id":2,"relation":"none"},{"id":3,"relation":"none"}]"""
                }
                if (extractionCalls.incrementAndGet() == 1) {
                    entered.complete(Unit)
                    release.await()
                }
                return """{"extractedEntities":[]}"""
            }
        }
        fun scheduler() = MemoryAutoSaveScheduler(
            factDbProvider = provider,
            llmClient = model,
            scope = scope,
            edgeBuilder = MemoryEdgeBuilder(primaryLinks, model, rejects),
            edgeEnhanceEnabled = { true },
            fingerprintFile = fingerprints,
        )
        try {
            for (text in listOf("A wooden cube", "Snow fell at dawn", "A copper bell rings")) {
                store.add(FactStore.Fact(fact = text), scope = owner, spaceId = space)
            }
            val history = listOf(UIMessage(role = MessageRole.USER, content = "A fixture message for extraction"))
            val firstScheduler = scheduler()
            val first = checkNotNull(firstScheduler.scheduleAutoSave("fixture-session", history, owner, space, owner))
            withTimeout(10_000) { entered.await() }
            val duplicate = firstScheduler.scheduleAutoSave("fixture-session", history, owner, space, owner)
            release.complete(Unit)
            withTimeout(10_000) {
                first.join()
                duplicate?.join()
            }
            assertEquals(1, extractionCalls.get())
            assertEquals(1, edgeCalls.get())
            assertEquals(listOf("causes"), scopedLinks.listBySpaceAndScope(space, owner).map { it.linkType })
            assertTrue(primaryLinks.listBySpaceAndScope(space, owner).isEmpty())

            val reopened = scheduler()
            assertNull(reopened.scheduleAutoSave("fixture-session", history, owner, space, owner))
            val another = checkNotNull(reopened.scheduleAutoSave("another-session", history, owner, space, owner))
            withTimeout(10_000) { another.join() }
            assertEquals(2, extractionCalls.get())
            assertEquals(1, edgeCalls.get())
            assertEquals(1, scopedLinks.listBySpaceAndScope(space, owner).size)
        } finally {
            scope.cancel()
            provider.releaseAll()
        }
    }

    @Test
    fun pausedExtractionKeepsItsSpaceAndCannotReturnAfterReauthorization() = runBlocking {
        val owner = "synthetic-${java.util.UUID.randomUUID()}"
        val scopeA = MemoryScopeKey(owner, owner, "a")
        val scopeB = MemoryScopeKey(owner, owner, "b")
        val sessionId = "session-$owner"
        val provider = FactDbProvider(ApplicationProvider.getApplicationContext())
        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        val model = PausedModel()
        val reminders = mutableListOf<String>()
        val scheduler = MemoryAutoSaveScheduler(
            factDbProvider = provider,
            llmClient = model,
            scope = scope,
            onProactiveThoughtsExtracted = { _, _, space, _, authorized ->
                if (authorized()) reminders.add(space)
            },
        )
        val histories = ConversationMemoryHistory()
        try {
            val first = "I prefer numbered lists"
            val second = "I prefer blue notebooks"
            val authorization = checkNotNull(ConversationMemoryAuthorization.capture(owner, sessionId))
            fun record(key: MemoryScopeKey, text: String) = checkNotNull(
                histories.record(
                    sessionId,
                    key,
                    authorization,
                    UIMessage(role = MessageRole.USER, content = text),
                    UIMessage(role = MessageRole.ASSISTANT, content = "Understood"),
                ),
            )
            val a = record(scopeA, first)
            val jobA =
                checkNotNull(scheduler.scheduleAutoSave(sessionId, a.messages, owner, "a", owner, isAuthorized = authorization::isCurrent))
            val requestA = withTimeout(10_000) { model.requests.receive() }
            val b = record(scopeB, second)
            assertTrue(requestA.input.contains(first))
            assertFalse(requestA.input.contains(second))
            assertEquals(scopeB, histories.current(sessionId)?.scope)
            val jobB =
                checkNotNull(scheduler.scheduleAutoSave(sessionId, b.messages, owner, "b", owner, isAuthorized = authorization::isCurrent))

            requestA.response.complete(response(first))
            withTimeout(10_000) { jobA.join() }
            val factStore = provider.getFactStore(owner)
            assertEquals(listOf(first), factStore.getByScopeAndSpace(owner, "a").map { it.fact })
            val requestB = withTimeout(10_000) { model.requests.receive() }
            assertTrue(requestB.input.contains(second))
            assertFalse(requestB.input.contains(first))

            ConversationMemoryAuthorization.changeSession(sessionId) { Unit }
            ConversationMemoryAuthorization.changeSession(sessionId) { Unit }
            requestB.response.complete(response(second))
            withTimeout(10_000) { jobB.join() }

            assertFalse(authorization.isCurrent())
            assertTrue(checkNotNull(ConversationMemoryAuthorization.capture(owner, sessionId)).isCurrent())
            assertTrue(factStore.getByScopeAndSpace(owner, "b").isEmpty())
            assertTrue(histories.current(sessionId) == null)
            assertEquals(listOf("a"), reminders)

            val fact = factStore.getByScopeAndSpace(owner, "a").single()
            assertTrue(factStore.correctFact(fact.id, scopeA, first, "I prefer short numbered lists"))
            assertEquals(first, factStore.getRevisions(fact.id).first().oldContent)
            assertTrue(factStore.delete(fact.id, owner, owner, "a"))
            assertTrue(factStore.searchFullTextScopedTwoStage("numbered", owner, "a").isEmpty())
            assertEquals(first, a.messages.first().content)
        } finally {
            scope.cancel()
            provider.releaseAll()
        }
    }

    private fun response(text: String): String =
        """{"extractedEntities":[{"content":"$text","speaker":"USER"}],"proactiveThoughts":[{"seed":"Check this preference"}]}"""

    private class PausedModel : MemoryLlmClient {
        data class Request(val input: String, val response: CompletableDeferred<String> = CompletableDeferred())
        val requests = Channel<Request>(Channel.UNLIMITED)

        override suspend fun callText(
            systemPrompt: String,
            userContent: String,
            model: Model?,
            temperature: Float,
            maxTokens: Int,
            timeoutMs: Long,
        ): String {
            val request = Request(userContent)
            requests.send(request)
            return request.response.await()
        }
    }
}
