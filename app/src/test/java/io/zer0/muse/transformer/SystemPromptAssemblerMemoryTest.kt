package io.zer0.muse.transformer

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.zer0.memory.fact.FactDbProvider
import io.zer0.memory.fact.FactStore
import io.zer0.muse.context.ContextBudget
import io.zer0.muse.context.ContextSection
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import io.zer0.muse.data.assistant.UserPersona
import io.zer0.muse.data.assistant.UserPersonaStore
import org.junit.Assert.assertTrue
import org.junit.Test

class SystemPromptAssemblerMemoryTest {
    @Test
    fun selectedPersonaReadsOnlyTheCurrentAssistantAndHonorsIsolation() = runBlocking {
        val personas = mockk<UserPersonaStore>()
        coEvery { personas.selectedFor("worker") } returns UserPersona("id", "Work identity", "Project lead")
        val assembler = assembler(personas = personas)

        assertTrue("Project lead" in assembler.buildSelectedPersonaSection("worker", ignoreMemory = false, forSubagent = false))
        assertEquals("", assembler.buildSelectedPersonaSection("worker", ignoreMemory = true, forSubagent = false))
        assertEquals("", assembler.buildSelectedPersonaSection("worker", ignoreMemory = false, forSubagent = true))
        coVerify(exactly = 1) { personas.selectedFor(any()) }
    }

    @Test
    fun relevantMemoryUsesTheAssistantStoreAndSpaceAndClampsPrompt() = runBlocking {
        val stores = mockk<FactDbProvider>()
        val store = mockk<FactStore>()
        val facts = listOf(FactStore.Fact(id = 42, fact = "desk ".repeat(8_000)))
        val excluded = setOf("already in long-term memory")
        coEvery { stores.getFactStore("worker") } returns store
        coEvery { store.searchRelevantFacts("desk", "worker-scope", "work", 8, false, excluded) } returns facts
        coEvery { store.recordRelevantMemoryHits(facts) } returns Unit
        val section = assembler(stores).buildRelevantMemorySection("desk", "worker", "worker-scope", "work", excluded)
        val clamped = ContextBudget().clampText(ContextSection.RELEVANT_MEMORY, "- ${facts.single().fact}")
        assertEquals(clamped, section.substringAfter("<relevant_memory>\n").substringBefore("\n</relevant_memory>"))
        coVerify(exactly = 1) { stores.getFactStore("worker") }
        coVerify(exactly = 1) { store.recordRelevantMemoryHits(facts) }
    }

    private fun assembler(stores: FactDbProvider? = null, personas: UserPersonaStore? = null) =
        SystemPromptAssembler(
            promptLoader = mockk(),
            context = mockk(),
            settings = mockk(),
            memoryTicker = mockk(),
            toolRegistry = mockk(),
            skillRepository = mockk(),
            factDbProvider = stores,
            userPersonaStore = personas,
        )
}
