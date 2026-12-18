package io.zer0.muse.proactive

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.zer0.muse.data.ProactiveMessageConfig
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.proactive.ProactiveBacklogPublisher
import io.zer0.muse.data.proactive.ProactiveBacklogRepository
import io.zer0.muse.data.proactive.ProactiveOutcomeRepository
import io.zer0.muse.data.proactive.ProactiveRelationRepository
import io.zer0.muse.data.proactive.ProactiveThoughtRepository
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.notification.MuseNotificationManager
import io.zer0.muse.schedule.ChatGenerationManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProactiveBacklogDispatcherTest {
    @Test
    fun persistedThrottleBlocksAt329999AndAllowsAClaimAt330000() = runTest {
        val repository = mockk<ProactiveBacklogRepository>()
        val settings = mockk<SettingsRepository>()
        val runtime = ProactiveRuntime(
            settings = settings,
            sessions = mockk<SessionRepository>(),
            assistants = mockk<AssistantRepository>(),
            notifier = mockk<MuseNotificationManager>(),
            generations = mockk<ChatGenerationManager>(),
            proactiveSessionPreferences = mockk(),
        )
        val dispatcher = ProactiveBacklogDispatcher(
            backlog = repository,
            stores = ProactiveStores(
                thoughts = mockk<ProactiveThoughtRepository>(),
                relations = mockk<ProactiveRelationRepository>(),
                outcomes = mockk<ProactiveOutcomeRepository>(),
            ),
            runtime = runtime,
            loader = mockk(),
            composer = mockk(),
            publisher = mockk<ProactiveBacklogPublisher>(),
        )
        every { settings.scheduleWorkEnabledFlow } returns flowOf(true)
        every { settings.proactiveMessageConfigFlow } returns flowOf(ProactiveMessageConfig(enabled = true))
        coEvery { repository.nextBacklogDispatchAt() } returns 330_000L
        coEvery { repository.claimOne(330_000L) } returns null

        assertEquals(BacklogDispatchOutcome.NotDue, dispatcher.dispatchOne(329_999L))
        coVerify(exactly = 0) { repository.claimOne(any()) }

        assertEquals(BacklogDispatchOutcome.Empty, dispatcher.dispatchOne(330_000L))
        coVerify(exactly = 1) { repository.claimOne(330_000L) }
    }

    @Test
    fun staleImmediateThoughtIsNoLongerReplayedAfterGrace() {
        val due = 1_000_000L
        val fresh = io.zer0.muse.data.proactive.PendingThoughtEntity(
            id = "t1",
            triggerAt = due,
            urgency = io.zer0.muse.data.proactive.ThoughtUrgency.IMMEDIATE.name,
        )
        assertFalse(isStaleImmediateThought(fresh, due + STALE_IMMEDIATE_GRACE_MS))
        assertTrue(isStaleImmediateThought(fresh, due + STALE_IMMEDIATE_GRACE_MS + 1))
        val window = fresh.copy(urgency = io.zer0.muse.data.proactive.ThoughtUrgency.WINDOW.name)
        assertFalse(isStaleImmediateThought(window, due + STALE_IMMEDIATE_GRACE_MS + 1))
        assertFalse(isStaleImmediateThought(fresh.copy(triggerAt = null), due + STALE_IMMEDIATE_GRACE_MS + 1))
    }

    @Test
    fun sameTopicOlderThoughtMergesIntoNewerOne() {
        val older = io.zer0.muse.data.proactive.PendingThoughtEntity(
            id = "old",
            seed = "火车 15:20 班次",
            createdAt = 100L,
        )
        val newer = older.copy(id = "new", createdAt = 200L)
        val otherTopic = io.zer0.muse.data.proactive.PendingThoughtEntity(
            id = "other",
            seed = "晚饭吃什么",
            createdAt = 300L,
        )
        val closed = newer.copy(id = "done", status = io.zer0.muse.data.proactive.ThoughtStatus.DONE.name)
        assertEquals(newer, backlogTopicMergedInto(older, listOf(older, newer, otherTopic)))
        assertNull(backlogTopicMergedInto(older, listOf(older, otherTopic)))
        assertNull(backlogTopicMergedInto(older, listOf(older, closed)))
        val blankSeed = io.zer0.muse.data.proactive.PendingThoughtEntity(id = "blank", seed = " ")
        assertNull(backlogTopicMergedInto(blankSeed, listOf(blankSeed, newer)))
    }

    @Test
    fun workDelayUsesThePersistedAllowedTime() {
        assertEquals(330_000L, ProactiveBacklogWorkScheduler.initialDelayMs(10L, 330_010L))
        assertEquals(0L, ProactiveBacklogWorkScheduler.initialDelayMs(20L, 10L))
    }

    @Test
    fun openingSessionOrHandlingMessageFeedbackDoesNotRunAProactiveCycle() = runTest {
        val outcomes = mockk<ProactiveOutcomeRepository>()
        val cycle = mockk<ProactiveCycleRunner>(relaxed = true)
        val stores = ProactiveStores(
            thoughts = mockk<ProactiveThoughtRepository>(),
            relations = mockk<ProactiveRelationRepository>(),
            outcomes = outcomes,
        )
        coEvery { outcomes.findPendingInSession(any()) } returns null
        coEvery { outcomes.resolve(any(), any(), any()) } returns 0
        val scheduler = ProactiveScheduler(
            stores = stores,
            cycle = cycle,
            appScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
        )

        scheduler.onSessionOpened("session-1")
        scheduler.onProactiveDismissed("outcome-1")
        scheduler.onUserSpoke("session-1")

        coVerify(exactly = 0) { cycle.execute(any(), any()) }
    }
}
