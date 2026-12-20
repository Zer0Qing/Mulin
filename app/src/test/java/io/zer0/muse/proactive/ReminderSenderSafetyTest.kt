package io.zer0.muse.proactive

import io.mockk.Called
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.data.ProactiveMessageConfig
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.proactive.ProactiveRelationDao
import io.zer0.muse.data.proactive.ProactiveRelationEntity
import io.zer0.muse.data.proactive.ProactiveRelationRepository
import io.zer0.muse.data.session.SessionRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReminderSenderSafetyTest {
    private val first = AssistantEntity("a", "甲", createdAt = 1)
    private val normalDefault = AssistantEntity("b", "乙", createdAt = 2)
    private val sender = AssistantEntity("c", "丙", createdAt = 3)
    private val builtIn = AssistantEntity("default", "内置", createdAt = 4)
    private val active = mutableListOf(first, normalDefault, sender, builtIn)
    private val config = MutableStateFlow(ProactiveMessageConfig(enabled = true, agentId = sender.id))
    private val settings = mockk<SettingsRepository> {
        every { scheduleWorkEnabledFlow } returns flowOf(true)
        every { proactiveMessageConfigFlow } returns config
        every { defaultAssistantIdFlow } returns flowOf(normalDefault.id)
    }
    private val assistants = mockk<AssistantRepository> {
        coEvery { getById(any()) } coAnswers { active.singleOrNull { it.id == firstArg<String>() } }
    }
    private val sessions = mockk<SessionRepository>()
    private val runtime = ProactiveRuntime(settings, sessions, assistants, mockk(), mockk(), mockk())
    private val composer = mockk<ProactiveComposer>()
    private val stores = mockk<ProactiveStores>()
    private val loader = ProactiveContextLoader(stores, runtime, mockk())
    private val runner = ProactiveCycleRunner(stores, runtime, loader, composer, ProactiveCycleGuard())

    @Test
    fun deletedOrDisabledSenderDoesNotFallBackOrStartAnySessionOrModelWork() = runTest {
        active.remove(sender)
        for (attempt in listOf(null, sender.copy(enabled = false))) {
            if (attempt != null) active.add(attempt)
            for (forced in listOf(false, true)) {
                val result = runner.execute(if (forced) ProactiveScheduler.TRIGGER_MANUAL else "timer", force = forced)
                assertFalse(result.sent)
                assertTrue(result.detail.contains("重新选择"))
            }
            active.reverse()
        }
        coVerify(exactly = 0) { assistants.getById("default") }
        coVerify(exactly = 0) { assistants.getById(first.id) }
        coVerify(exactly = 0) { assistants.getById(normalDefault.id) }
        verify { listOf(sessions, stores, composer) wasNot Called }
        assertEquals(sender.id, config.value.agentId)
    }

    @Test
    fun emptyLegacyConfigurationUsesOnlyTheBuiltInDefaultAndFixedTasksUseTheirOwnAssistant() = runTest {
        assertEquals(builtIn, loader.loadAssistant(""))
        active.remove(builtIn)
        assertNull(loader.loadAssistant(" "))
        assertNull(loader.loadAssistant("", scheduled = true))
        active.remove(sender)
        assertNull(loader.loadAssistant(config.value.agentId))
        assertEquals(normalDefault, loader.loadAssistant(normalDefault.id, scheduled = true))
        active.reverse()
        assertEquals(first, loader.loadAssistant(first.id, scheduled = true))
        assertNull(loader.loadAssistant("removed", scheduled = true))
    }

    @Test
    fun replacementOrRestoreBetweenTapAndCycleCannotRedirectTheManualTest() = runTest {
        val expected = ReminderSender(sender.id, sender.createdAt)
        config.value = config.value.copy(agentId = normalDefault.id, enabled = false)
        assertFalse(runner.execute(ProactiveScheduler.TRIGGER_MANUAL, true, expectedSender = expected).sent)
        config.value = config.value.copy(agentId = sender.id)
        active.remove(sender)
        active.add(sender.copy(createdAt = sender.createdAt + 1))
        assertFalse(runner.execute(ProactiveScheduler.TRIGGER_MANUAL, true, expectedSender = expected).sent)
        active.removeAll { it.id == sender.id }
        active.add(sender)
        assertFalse(expected.copy(generation = ProcessWriteGate.generation - 1).matches(sender))
        assertFalse(runner.execute(
            ProactiveScheduler.TRIGGER_MANUAL, true, expectedSender = expected.copy(generation = ProcessWriteGate.generation - 1),
        ).sent)
        verify { listOf(sessions, stores, composer) wasNot Called }
    }

    @Test
    fun openingTheLedgerDoesNotInsertOrResetRealCounters() = runTest {
        val stale = ProactiveRelationEntity(assistantId = "b", budgetDate = "2000-01-01", spentToday = 4, earnedToday = 1f)
        val dao = mockk<ProactiveRelationDao>()
        coEvery { dao.get("a") } returns null
        coEvery { dao.get("b") } returns stale
        val repo = ProactiveRelationRepository(dao)
        val now = 1_800_000_000_000L
        repeat(2) {
            assertEquals("a", repo.preview("a", now).assistantId)
            assertEquals(0, repo.preview("b", now).spentToday)
            assertEquals(0f, repo.preview("b", now).earnedToday)
        }
        assertNull(repo.get("a"))
        assertEquals(stale, repo.get("b"))
        coVerify(exactly = 0) { dao.upsert(any()) }
        coVerify(exactly = 0) { dao.resetBudget(any(), any()) }
    }
}
