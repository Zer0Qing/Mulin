package io.zer0.muse.proactive

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.proactive.BacklogDispatchState
import io.zer0.muse.data.proactive.ProactiveBacklogDispatchEntity
import io.zer0.muse.data.proactive.ProactiveBacklogRepository
import io.zer0.muse.data.proactive.ProactiveNotificationState
import io.zer0.muse.data.proactive.ProactiveOutcomeEntity
import io.zer0.muse.data.proactive.ProactiveOutcomeRepository
import io.zer0.muse.data.proactive.ProactiveRelationRepository
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.notification.MuseNotificationIdPolicy
import io.zer0.muse.notification.MuseNotificationManager
import io.zer0.muse.notification.MuseNotificationTarget
import io.zer0.muse.schedule.ChatGenerationManager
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ProactiveRestartRecoveryTest {
    private lateinit var context: Context
    private lateinit var db: MuseDb
    private fun thoughts() = io.zer0.muse.data.proactive.ProactiveThoughtRepository(
        db.pendingThoughtDao(), db.pendingThoughtWriteDao(), db,
    )

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.deleteDatabase(DB_NAME)
        db = openDb()
    }

    @After
    fun tearDown() {
        db.close()
        context.deleteDatabase(DB_NAME)
    }

    @Test
    fun claimedLeaseThrottleAndNotificationOutboxSurviveDatabaseReopen() = runTest {
        val now = 1_000_000L
        val claimUntil = now + ProactiveBacklogRepository.CLAIM_LEASE_MS
        val nextAt = now + ProactiveBacklogRepository.DISPATCH_GAP_MS
        val outcomeId = "stable-outcome"
        val notificationId = MuseNotificationIdPolicy.notificationIdForOutcome(outcomeId)
        insertSession("session-1")
        db.proactiveBacklogDao().insertIfAbsent(
            ProactiveBacklogDispatchEntity(
                dispatchId = "dispatch-1", thoughtId = "thought-1", assistantId = "assistant-1",
                sessionId = "session-1", state = BacklogDispatchState.CLAIMED,
                claimToken = "old-process-token", claimUntil = claimUntil, createdAt = now, updatedAt = now,
            ),
        )
        db.proactiveBacklogScheduleDao().deferUntil(nextAt, now)
        db.proactiveOutcomeDao().insertIfAbsent(
            ProactiveOutcomeEntity(
                id = outcomeId, assistantId = "assistant-1", sessionId = "session-1", sentAt = now,
                messageId = "message-1", notificationState = ProactiveNotificationState.PENDING,
                notificationId = notificationId, notificationTitle = "Muse", notificationPreview = "hello",
            ),
        )
        db.proactiveOutcomeDao().insertIfAbsent(
            ProactiveOutcomeEntity(
                id = "retired-day",
                kind = "MILESTONE",
                sentAt = now,
                messageId = "old-day",
                notificationState = ProactiveNotificationState.PENDING,
                notificationPreview = "今天是我们相伴第 30 天。",
            ),
        )
        db.close()
        db = openDb()

        val restored = db.proactiveBacklogDao().getById("dispatch-1") ?: error("claim missing after reopen")
        assertEquals("old-process-token", restored.claimToken)
        assertEquals(nextAt, db.proactiveBacklogScheduleDao().getNextBacklogDispatchAt())
        assertEquals(notificationId, db.proactiveOutcomeDao().getById(outcomeId)?.notificationId)
        assertEquals(ProactiveNotificationState.PENDING, db.proactiveOutcomeDao().getById(outcomeId)?.notificationState)

        val repository = ProactiveBacklogRepository(
            db.pendingThoughtDao(),
            db.proactiveBacklogDao(),
            db.proactiveBacklogScheduleDao(),
        )
        assertEquals(1, repository.releaseExpiredClaims(claimUntil))
        assertEquals(claimUntil + ProactiveBacklogRepository.DISPATCH_GAP_MS, repository.nextWorkAt(claimUntil))

        val outcomes = ProactiveOutcomeRepository(
            db.proactiveOutcomeDao(),
            ProactiveRelationRepository(db.proactiveRelationDao()),
        )
        val notifier = mockk<MuseNotificationManager>()
        every { notifier.proactiveNotificationBlocker() } returns null
        coEvery {
            notifier.notifyProactiveMessage(
                assistantName = "Muse",
                preview = "hello",
                target = any(),
                outcomeId = outcomeId,
                notificationId = notificationId,
            )
        } returns true
        val runtime = ProactiveRuntime(
            settings = mockk<SettingsRepository> {
                every { scheduleWorkEnabledFlow } returns kotlinx.coroutines.flow.flowOf(true)
                every { proactiveMessageConfigFlow } returns kotlinx.coroutines.flow.flowOf(
                    io.zer0.muse.data.ProactiveMessageConfig(enabled = false, allDayAllowed = true),
                )
            },
            sessions = mockk<SessionRepository>(),
            assistants = availableAssistants(),
            notifier = notifier,
            generations = mockk<ChatGenerationManager>(),
            proactiveSessionPreferences = ProactiveSessionPreferenceRepository(db.sessionProactivePreferenceDao()),
        )
        val recovery = ProactiveNotificationRecovery(outcomes, runtime, thoughts())
        assertEquals(0, recovery.recover(now + 1L))
        assertEquals(ProactiveNotificationState.PENDING, db.proactiveOutcomeDao().getById(outcomeId)?.notificationState)
        every { runtime.settings.proactiveMessageConfigFlow } returns kotlinx.coroutines.flow.flowOf(
            io.zer0.muse.data.ProactiveMessageConfig(enabled = true, allDayAllowed = true),
        )
        every { runtime.settings.scheduleWorkEnabledFlow } returns kotlinx.coroutines.flow.flowOf(false)
        assertEquals(0, recovery.recover(now + 1L))
        assertTrue(!runtime.canPublish(now, force = true))
        every { runtime.settings.scheduleWorkEnabledFlow } returns kotlinx.coroutines.flow.flowOf(true)
        assertEquals(1, recovery.recover(now + 1L))
        assertEquals(ProactiveNotificationState.POSTED, db.proactiveOutcomeDao().getById(outcomeId)?.notificationState)
        assertEquals(ProactiveNotificationState.NONE, db.proactiveOutcomeDao().getById("retired-day")?.notificationState)
        assertEquals(
            setOf("old-day"),
            io.zer0.muse.data.milestone.CompanionshipMilestones.retiredMessageIds(db, listOf("old-day", "message-1")),
        )
        assertTrue(
            "recovery retains the same system notification key",
            db.proactiveOutcomeDao().getById(outcomeId)?.notificationId == notificationId,
        )
    }

    @Test
    fun muteRetiresOnlyThatSessionsPendingNotificationsAndUnmuteDoesNotReplayThem() = runTest {
        val now = 2_000_000L
        insertSession("a")
        insertSession("b")
        insertOutcome("a-pending", "a", now, ProactiveNotificationState.PENDING)
        insertOutcome("a-failed", "a", now, ProactiveNotificationState.FAILED)
        insertOutcome("a-posted", "a", now, ProactiveNotificationState.POSTED)
        insertOutcome("b-pending", "b", now, ProactiveNotificationState.PENDING)

        val preferences = ProactiveSessionPreferenceRepository(db.sessionProactivePreferenceDao())
        assertTrue(preferences.setMuted("a", true))
        assertTrue(preferences.setMuted("a", false))
        db.close()
        db = openDb()

        val notifier = mockk<MuseNotificationManager>()
        every { notifier.proactiveNotificationBlocker() } returns null
        val otherId = MuseNotificationIdPolicy.notificationIdForOutcome("b-pending")
        coEvery {
            notifier.notifyProactiveMessage(
                "Muse", "Synthetic", MuseNotificationTarget.ProactiveOutcome("b", "b-pending"), "b-pending", otherId,
            )
        } returns true
        val runtime = runtime(notifier, ProactiveSessionPreferenceRepository(db.sessionProactivePreferenceDao()))
        val recovery = ProactiveNotificationRecovery(outcomes(), runtime, thoughts())

        assertEquals(1, recovery.recover(now))
        assertEquals(0, recovery.recover(now))
        assertEquals(ProactiveNotificationState.NONE, db.proactiveOutcomeDao().getById("a-pending")?.notificationState)
        assertEquals(ProactiveNotificationState.NONE, db.proactiveOutcomeDao().getById("a-failed")?.notificationState)
        assertEquals(ProactiveNotificationState.POSTED, db.proactiveOutcomeDao().getById("a-posted")?.notificationState)
        assertEquals(ProactiveNotificationState.POSTED, db.proactiveOutcomeDao().getById("b-pending")?.notificationState)
        coVerify(exactly = 1) { notifier.notifyProactiveMessage(any<String>(), any(), any(), any(), any()) }
    }

    @Test
    fun sessionReadFailureDefersNoticeAndAnInactiveSessionCannotPost() = runTest {
        val now = 3_000_000L
        insertSession("blocked")
        insertOutcome("pending", "blocked", now, ProactiveNotificationState.PENDING)
        insertOutcome("missing", "missing", now, ProactiveNotificationState.PENDING)

        val realPreferences = ProactiveSessionPreferenceRepository(db.sessionProactivePreferenceDao())
        val preferences = mockk<ProactiveSessionPreferenceRepository>()
        coEvery { preferences.publicationMute("blocked") } throws IllegalStateException("temporary fixture failure")
        coEvery { preferences.publicationMute("missing") } coAnswers { realPreferences.publicationMute("missing") }
        val notifier = mockk<MuseNotificationManager>()
        every { notifier.proactiveNotificationBlocker() } returns null
        val runtime = runtime(notifier, preferences)
        val recovery = ProactiveNotificationRecovery(outcomes(), runtime, thoughts())

        assertEquals(0, recovery.recover(now))
        val outbox = db.proactiveOutcomeDao()
        val pending = requireNotNull(outbox.getById("pending"))
        assertEquals(ProactiveNotificationState.PENDING, pending.notificationState)
        assertEquals(0, pending.notificationAttempts)
        assertTrue(pending.notificationNextAttemptAt > now)
        assertEquals(ProactiveNotificationState.NONE, outbox.getById("missing")?.notificationState)
        coVerify(exactly = 0) { notifier.notifyProactiveMessage(any<String>(), any(), any(), any(), any()) }

        coEvery { preferences.publicationMute("blocked") } coAnswers { realPreferences.publicationMute("blocked") }
        coEvery { notifier.notifyProactiveMessage(any<String>(), any(), any(), "pending", any()) } returns true
        assertEquals(1, recovery.recover(pending.notificationNextAttemptAt))
        assertEquals(ProactiveNotificationState.POSTED, outbox.getById("pending")?.notificationState)
        assertFalse(runtime.canNotifyProactiveSession(outbox, "missing", "pending", pending.notificationNextAttemptAt))
    }

    @Test
    fun closedAgentConversationDoesNotCreateAReplacementEvenForManualSend() = runTest {
        val assistant = io.zer0.muse.data.assistant.AssistantEntity("assistant-1", "Synthetic")
        val agent = SessionEntity(
            id = "agent",
            title = "Synthetic",
            createdAt = 1L,
            updatedAt = 1L,
            assistantId = assistant.id,
            isAgentSession = true,
        )
        db.sessionDao().insert(agent)
        val preferences = ProactiveSessionPreferenceRepository(db.sessionProactivePreferenceDao())
        val runtime = runtime(mockk(), preferences)
        coEvery { runtime.sessions.getRecentAgentByAssistant(assistant.id, 1) } returns listOf(agent)
        val picker = ProactiveSessionPicker(runtime)

        assertTrue(preferences.setMuted(agent.id, true))
        assertEquals(null, picker.resolveSessionPick(assistant))
        assertEquals(null, picker.resolveManualTestRoute(assistant))
        coVerify(exactly = 0) { runtime.sessions.createAgentSession(any()) }

        assertTrue(preferences.setMuted(agent.id, false))
        assertEquals(agent.id, picker.resolveSessionPick(assistant)?.sessionId)
        assertEquals(agent.id, picker.resolveManualTestRoute(assistant)?.sessionId)
    }

    @Test
    fun inboxReopenKeepsExactTarget() = runTest {
        val message = "proactive-inbox:old"
        val id = "inbox-old"
        val session = "inbox-session"
        val initial = proactiveDeliveryTarget(session, id, message)
        val now = System.currentTimeMillis()
        insertSession(session)
        db.proactiveOutcomeDao().insertIfAbsent(
            ProactiveOutcomeEntity(
                id = id, assistantId = "assistant-1", sessionId = session, sentAt = now,
                messageId = message, notificationState = ProactiveNotificationState.PENDING,
                notificationTitle = "Synthetic", notificationPreview = "Hello",
            ),
        )
        db.close()
        db = openDb()
        val notifier = mockk<MuseNotificationManager>()
        val runtime = runtime(notifier, ProactiveSessionPreferenceRepository(db.sessionProactivePreferenceDao()))
        coEvery { runtime.sessions.getProactiveInboxContent("assistant-1", session, message) } returns "Hello"
        every { notifier.proactiveNotificationBlocker() } returns null
        val target = io.mockk.slot<MuseNotificationTarget>()
        coEvery { notifier.notifyProactiveMessage("Synthetic", "Hello", capture(target), id, any()) } returns true

        val recovery = ProactiveNotificationRecovery(outcomes(), runtime, thoughts())
        assertEquals(1, recovery.recover(now + 1))
        assertEquals(initial.deepLink, target.captured.deepLink)
        assertEquals(initial.requestKey, target.captured.requestKey)
        assertEquals(MuseNotificationTarget.ProactiveInbox(id), target.captured)
        assertEquals(0, recovery.recover(now + 2))
        coVerify(exactly = 1) { notifier.notifyProactiveMessage("Synthetic", "Hello", any(), id, any()) }
    }

    private suspend fun insertSession(id: String) {
        db.sessionDao().insert(SessionEntity(id = id, title = "Synthetic", createdAt = 1L, updatedAt = 1L, assistantId = "assistant-1"))
    }

    private suspend fun insertOutcome(id: String, sessionId: String, now: Long, state: String) {
        db.proactiveOutcomeDao().insertIfAbsent(
            ProactiveOutcomeEntity(
                id = id,
                assistantId = "assistant-1",
                sessionId = sessionId,
                sentAt = now,
                notificationState = state,
                notificationTitle = "Muse",
                notificationPreview = "Synthetic",
            ),
        )
    }

    private fun outcomes(): ProactiveOutcomeRepository =
        ProactiveOutcomeRepository(db.proactiveOutcomeDao(), ProactiveRelationRepository(db.proactiveRelationDao()))

    private fun runtime(notifier: MuseNotificationManager, preferences: ProactiveSessionPreferenceRepository): ProactiveRuntime =
        ProactiveRuntime(
            settings = mockk<SettingsRepository> {
                every { scheduleWorkEnabledFlow } returns kotlinx.coroutines.flow.flowOf(true)
                every { proactiveMessageConfigFlow } returns kotlinx.coroutines.flow.flowOf(
                    io.zer0.muse.data.ProactiveMessageConfig(enabled = true, allDayAllowed = true),
                )
            },
            sessions = mockk(),
            assistants = availableAssistants(),
            notifier = notifier,
            generations = mockk(),
            proactiveSessionPreferences = preferences,
        )

    private fun availableAssistants(): AssistantRepository = mockk {
        coEvery { getById(any()) } answers { io.zer0.muse.data.assistant.AssistantEntity(firstArg(), "Fixture") }
    }

    private fun openDb(): MuseDb = Room.databaseBuilder(context, MuseDb::class.java, DB_NAME)
        .allowMainThreadQueries()
        .build()

    private companion object {
        const val DB_NAME = "pr.db"
    }
}
