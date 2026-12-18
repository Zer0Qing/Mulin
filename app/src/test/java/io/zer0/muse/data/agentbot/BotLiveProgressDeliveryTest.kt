package io.zer0.muse.data.agentbot

import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.audit.AuditLogger
import io.zer0.muse.data.session.MessageEntity
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.notification.MuseNotificationManager
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID
import kotlin.uuid.Uuid

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class BotLiveProgressDeliveryTest {
    private lateinit var context: Context
    private lateinit var db: MuseDb
    private lateinit var settings: SettingsRepository
    private lateinit var ledger: BotLiveLedger
    private lateinit var delivery: BotLiveProgressDelivery
    private var now = 60_000L
    private var enabled = true

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, MuseDb::class.java).build()
        settings = SettingsRepository(context, AuditLogger(db.auditLogDao()))
        ledger = newLedger()
        delivery = newDelivery(ledger)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun coalescesInTaskOrderAndKeepsProgressOutOfTheModelWindow() = runTest {
        val task = activeTask("one")
        val request = task.binding.requestMessageId
        val origin = page(task)
        assertTrue(append(task, BotLiveProgressKind.MILESTONE, BotLiveProgressMilestone.VERIFIED, 2))
        assertFalse(append(task, BotLiveProgressKind.MILESTONE, BotLiveProgressMilestone.VERIFIED_RESULT, 1))
        assertFalse(append(task, BotLiveProgressKind.MILESTONE, BotLiveProgressMilestone.VERIFIED, 3))
        now += 4_000
        assertTrue(append(task, BotLiveProgressKind.MILESTONE, BotLiveProgressMilestone.REPORT_FOUND, 3))
        val latest = checkNotNull(ledger.latestProgress(task.binding))
        delivery.drain()
        assertTrue(progressMessages(origin).isEmpty())

        now += 11_000
        delivery.drain()
        delivery.drain()
        val message = progressMessages(origin).single()
        assertEquals(latest.messageId, message.id)
        assertEquals(request, message.replyToMessageId)
        assertEquals(context.getString(R.string.bot_live_progress_report_found), message.content)
        assertTrue(delivery.observePending(origin).first().isEmpty())
        assertFalse(delivery.markReadThrough(origin, message.id))
        val lease = delivery.enterPage(origin)
        try {
            assertFalse(delivery.markReadThrough(origin, request))
            assertTrue(delivery.markReadThrough(origin, message.id))
            assertEquals(message.id, db.sessionDao().getById(origin.originSessionId)?.lastReadMessageId)
        } finally {
            lease.close()
        }

        val history = delivery.readModelHistory(origin.botId, origin.originSessionId, 1) { limit ->
            db.messageDao().getRecentBySession(origin.originSessionId, limit).asReversed().map {
                UIMessage(id = Uuid.parse(it.id), role = MessageRole.valueOf(it.role), content = it.content)
            }
        }
        assertEquals(listOf(request), history.map { it.id.toString() })
    }

    @Test
    fun terminalDiscardsLateProgressAndLeavesAnExistingFinalAnswerUntouched() = runTest {
        val task = activeTask("terminal")
        val binding = task.binding
        assertTrue(append(task, BotLiveProgressKind.MILESTONE, BotLiveProgressMilestone.VERIFIED, 1))
        val terminal = checkNotNull(db.botTaskDao().getById(binding.taskId)).copy(status = BotTaskStatus.SUCCEEDED)
        db.botTaskDao().upsert(terminal)
        ledger.recordTerminal(terminal)
        ledger.recordTerminal(terminal)
        val finalId = UUID.randomUUID().toString()
        db.messageDao().upsert(
            MessageEntity(
                finalId,
                binding.originSessionId,
                MessageRole.ASSISTANT.name,
                "Final answer",
                createdAt = now,
                seq = 2,
                commitSeq = 2,
            ),
        )
        val publicationKey = PublicationService.publicationKeyFor(binding.taskId, binding.runId, binding.revision)
        val eventId = UUID.randomUUID().toString()
        db.botEventDao().upsert(
            BotEventEntity(
                eventId = eventId,
                botId = binding.botId, originSessionId = binding.originSessionId, taskId = binding.taskId,
                runId = binding.runId, kind = BotEventKind.TASK_PUBLICATION_READY,
                payloadRef = ReviewDecision(
                    ReviewDisposition.ACCEPT,
                    true,
                    BotTaskStatus.SUCCEEDED,
                    "Final answer",
                    publicationKey = publicationKey,
                    taskRevision = binding.revision,
                ).encode(),
                dedupeKey = "review-result", createdAt = now,
            ),
        )
        db.publicationOutboxDao().upsert(
            PublicationOutboxEntity(
                id = UUID.randomUUID().toString(),
                publicationId = "pk:$publicationKey",
                botId = binding.botId,
                originSessionId = binding.originSessionId,
                taskRevision = binding.revision,
                status = PublicationStatus.COMMITTED,
                messageId = finalId,
            ),
        )
        assertFalse(append(task, BotLiveProgressKind.MILESTONE, BotLiveProgressMilestone.REPORT_FOUND, 2))
        now += 16_000
        delivery.drain()
        assertTrue(progressMessages(page(task)).isEmpty())
        assertEquals("Final answer", db.messageDao().getById(binding.originSessionId, finalId)?.content)
        assertTrue(delivery.observePending(page(task)).first().isEmpty())
        assertEquals(binding, delivery.resolveNotification(binding.originSessionId, eventId))
    }

    @Test
    fun recoveryDrainsTheNewReceiptOnceAndRejectsTheOldOrigin() = runTest {
        val task = activeTask("recovery")
        assertTrue(append(task, BotLiveProgressKind.MILESTONE, BotLiveProgressMilestone.REPORT_FOUND, 1))
        val nextLedger = newLedger()
        val reopened = newDelivery(nextLedger)
        reopened.drain()
        assertTrue(progressMessages(page(task)).isEmpty())
        assertEquals(1, nextLedger.recoverInterrupted())
        reopened.drain()
        reopened.drain()
        val recovery = progressMessages(page(task)).single()
        assertEquals(context.getString(R.string.bot_live_progress_recovery), recovery.content)

        val binding = task.binding
        val another = activeTask("outsider")
        assertTrue(progressMessages(page(another)).isEmpty())
        assertTrue(reopened.observeMessages(page(task).copy(botId = another.binding.botId)).first().isEmpty())
        db.sessionDao().softDelete(binding.originSessionId, now)
        assertNull(reopened.resolveNotification(binding.originSessionId, recovery.id))
    }

    @Test
    fun checkpointAndExpiredOrdinaryProgressAdvanceWithoutWritingMessages() = runTest {
        val task = activeTask("expired")
        assertTrue(append(task, BotLiveProgressKind.MILESTONE, BotLiveProgressMilestone.REPORT_FOUND, 1))
        assertTrue(append(task, BotLiveProgressKind.CHECKPOINT, "page-check", 2))
        now += 121_000
        delivery.drain()
        assertTrue(progressMessages(page(task)).isEmpty())
        assertTrue(delivery.observePending(page(task)).first().isEmpty())
    }

    @Test
    fun schedulerCheckpointsStayQuietAndEnteringReviewDoesNotClaimCompletion() = runTest {
        val task = activeTask("review")
        listOf("web", "read", "file_work", "download", "tool").forEachIndexed { index, milestone ->
            assertTrue(append(task, BotLiveProgressKind.CHECKPOINT, milestone, index + 1L))
        }
        delivery.drain()
        assertTrue(progressMessages(page(task)).isEmpty())

        assertTrue(append(task, BotLiveProgressKind.MILESTONE, BotLiveProgressMilestone.REVIEWING, 6))
        now += 15_000
        delivery.drain()
        assertEquals(
            context.getString(R.string.bot_live_progress_reviewing),
            progressMessages(page(task)).single().content,
        )
    }

    @Test
    fun activePageSuppressesItsOwnAlertAndBackgroundAlertsAreRedactedAndStable() = runTest {
        val manager = checkNotNull(context.getSystemService(NotificationManager::class.java))
        MuseNotificationManager(context).ensureChannels()
        settings.saveNotificationPolicy("always")
        val foreground = activeTask("visible")
        val background = activeTask("hidden")
        val lease = delivery.enterPage(page(foreground))
        assertTrue(append(foreground, BotLiveProgressKind.NEEDS_USER, BotLiveProgressMilestone.LOGIN_PAGE, 1))
        assertTrue(append(background, BotLiveProgressKind.RISK, "synthetic-private-detail", 1))
        delivery.drain()
        val alert = manager.activeNotifications.single()
        assertEquals(
            context.getString(R.string.bot_live_progress_notice_risk),
            alert.notification.extras.getCharSequence(Notification.EXTRA_TEXT),
        )
        val risk = progressMessages(page(background)).single()
        assertEquals(background.binding, delivery.resolveNotification(background.binding.originSessionId, risk.id))
        assertNull(delivery.resolveNotification(foreground.binding.originSessionId, risk.id))

        lease.close()
        manager.cancelAll()
        newDelivery(ledger).drain()
        assertTrue(manager.activeNotifications.isEmpty())
        enabled = false
        assertNull(delivery.resolveNotification(background.binding.originSessionId, risk.id))
        assertNotNull(progressMessages(page(background)).singleOrNull())
    }

    private fun newLedger() = BotLiveLedger(db, now = { now }, currentSpaceId = { "default" })

    private fun newDelivery(source: BotLiveLedger) =
        BotLiveProgressDelivery(context, db, source, settings, progressEnabled = { enabled }, now = { now })

    private suspend fun activeTask(label: String): BotLiveState {
        val sessionId = "session-$label"
        val botId = "bot-$label"
        val requestId = UUID.randomUUID().toString()
        val generation = ProcessWriteGate.generation
        db.assistantDao().insertIgnore(AssistantEntity(botId, botId))
        db.sessionDao().insert(SessionEntity(sessionId, sessionId, now, now, assistantId = botId, isAgentSession = true))
        db.botBindingDao().upsert(BotBindingEntity(botId, botId, canonicalAgentSessionId = sessionId))
        db.messageDao().upsert(
            MessageEntity(requestId, sessionId, MessageRole.USER.name, "Request", createdAt = now, seq = 1, commitSeq = 1),
        )
        assertTrue(ledger.recordNativeInput(botId, sessionId, "default", requestId, 1, generation))
        val task = BotTaskEntity(
            taskId = "task-$label",
            botId = botId,
            originSessionId = sessionId,
            requestMessageId = requestId,
            nativeLive = true,
            scopedSkillSpaceId = storedTaskSpace("default"),
            status = BotTaskStatus.RUNNING,
        )
        db.botTaskDao().upsert(task)
        ledger.registerTask(task, checkNotNull(db.botLiveLedgerDao().input(requestId)))
        val run = TaskRunEntity(runId = "run-$label", taskId = task.taskId, status = TaskRunStatus.RUNNING, leaseOwner = botId)
        db.taskRunDao().upsert(run)
        ledger.bindClaimedRun(task, run)
        return checkNotNull(ledger.get(task.taskId))
    }

    private suspend fun append(state: BotLiveState, kind: BotLiveProgressKind, milestone: String, sequence: Long) =
        ledger.appendProgress(state.binding, kind, milestone, state.stateVersion, sequence)

    private fun page(state: BotLiveState) = state.binding.let {
        BotLiveProgressPage(it.botId, it.originSessionId, it.spaceId, it.generation)
    }

    private suspend fun progressMessages(page: BotLiveProgressPage) = delivery.observeMessages(page).first()

    @Test
    fun distinctTerminalEventIdsCannotProduceAnotherReceiptAfterReopening() = runTest {
        val task = activeTask("same-run")
        val binding = task.binding
        val terminal = checkNotNull(db.botTaskDao().getById(binding.taskId)).copy(status = BotTaskStatus.UNKNOWN)
        db.botTaskDao().upsert(terminal)
        ledger.recordTerminal(terminal)
        delivery.drain()
        val original = progressMessages(page(task)).single()
        assertEquals(context.getString(R.string.bot_live_progress_unknown), original.content)
        val previous = checkNotNull(ledger.latestProgress(binding))
        val replay = previous.copy(
            eventId = UUID.randomUUID().toString(),
            sequence = previous.sequence + 1,
            milestone = "late",
            deliveredAt = null,
        )
        assertTrue(db.botLiveLedgerDao().insertProgress(replay) >= 0)
        val reopened = newDelivery(ledger)
        reopened.drain()
        assertTrue(reopened.observePending(page(task)).first().isEmpty())
        assertEquals(original.id, reopened.observeMessages(page(task)).first().single().id)
        assertNull(reopened.resolveNotification(binding.originSessionId, replay.eventId))
    }
}
