package io.zer0.muse.memory

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.zer0.memory.fact.FactStore
import io.zer0.memory.runtime.MemoryScopeKey
import io.zer0.muse.rag.EmbeddingService
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class ConversationMemoryRecallTest {
    private val key = MemoryScopeKey("assistant", "main", "work")
    private val query = "Which desk should I pick?"
    private val semanticFact = FactStore.Fact(id = 42, fact = "Prefers silence while working", spaceId = key.spaceId)
    private val unrelated = FactStore.Fact(id = 43, fact = "Often makes weekend plans", spaceId = key.spaceId)
    private val store = mockk<FactStore>()
    private val embedding = mockk<EmbeddingService>()

    @Test
    fun findsSemanticMatchEvenWhenLexicalSearchReturnsNothing() = runBlocking {
        coEvery { store.searchRelevantFacts(query, key.scope, key.spaceId, 8, false, emptySet()) } returns emptyList()
        coEvery { store.semanticRecallCandidates(key.scope, key.spaceId, any()) } returns listOf(semanticFact, unrelated)
        coEvery { embedding.hasLocalMemoryEmbedding("") } returns true
        coEvery { embedding.embedMemoryLocally("", listOf(query, semanticFact.fact, unrelated.fact)) } returns listOf(
            floatArrayOf(1f, 0f), floatArrayOf(1f, 0f), floatArrayOf(0f, 1f),
        )
        coEvery { store.recordRelevantMemoryHits(listOf(semanticFact)) } returns Unit

        assertEquals(listOf(semanticFact), recallConversationFacts(store, key, query, emptySet(), embedding, ""))
        coVerify(exactly = 1) { store.recordRelevantMemoryHits(listOf(semanticFact)) }
    }

    @Test
    fun unavailableLocalModelKeepsLexicalResultsAndSkipsSemanticCandidates() = runBlocking {
        coEvery { store.searchRelevantFacts(query, key.scope, key.spaceId, 8, false, emptySet()) } returns listOf(semanticFact)
        coEvery { embedding.hasLocalMemoryEmbedding("") } returns false
        coEvery { store.recordRelevantMemoryHits(listOf(semanticFact)) } returns Unit

        assertEquals(listOf(semanticFact), recallConversationFacts(store, key, query, emptySet(), embedding, ""))
        coVerify(exactly = 0) { store.semanticRecallCandidates(any(), any(), any()) }
        coVerify(exactly = 0) { embedding.embedMemoryLocally(any(), any()) }
    }
}
