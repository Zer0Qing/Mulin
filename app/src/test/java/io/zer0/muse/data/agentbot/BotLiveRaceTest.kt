package io.zer0.muse.data.agentbot

import android.app.Application
import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.mockk.every
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.zer0.ai.core.ChatCompletion
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.ProviderError
import io.zer0.ai.core.ProviderException
import io.zer0.ai.core.ToolCall
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.notification.MuseNotificationManager
import io.zer0.muse.tools.AssistantToolPolicy
import io.zer0.muse.tools.AssistantToolPolicyStore
import io.zer0.muse.tools.BotLiveYield
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class BotLiveRaceTest {
    @get:Rule
    val temporary = TemporaryFolder()

    @Test
    fun amendmentBetweenToolsStopsTheOldDownloadAndReachesTheNextModelRound() = scenario { fixture ->
        val conversation = fixture.conversation("traffic-bot", "traffic-chat")
        val queue = fixture.queue(this)
        val generation = ProcessWriteGate.generation
        queue.drive(generation)
        val downloads = AtomicInteger()

        repeat(REPETITIONS) { round ->
            val old = fixture.start(conversation)
            val readStarted = CompletableDeferred<Unit>()
            val finishRead = CompletableDeferred<Unit>()
            val stale = fixture.run(
                scope = this,
                scheduler = queue,
                execution = old,
                read = {
                    readStarted.complete(Unit)
                    finishRead.await()
                    "Synthetic late read"
                },
                onDispatch = { if (it == RACE_DOWNLOAD) downloads.incrementAndGet() },
            ) { request ->
                assertTrue(hasTool(request, RACE_READ))
                assertTrue(hasTool(request, RACE_DOWNLOAD))
                tools(readCall(), downloadCall())
            }
            readStarted.await()
            val correction = "Use synthetic region $round and do not download"
            val accepted = fixture.submit(conversation, correction, BotLiveInputCommand(old.binding, BotLiveCommandKind.AMEND))
            assertEquals(1L, accepted.nativeCommand?.sequence)
            assertFalse(fixture.ledger.canExecute(old.permit))
            val oldStep = fixture.repository.listTaskSteps(old.taskId).single()
            finishRead.complete(Unit)
            stale.expectYield()
            assertEquals(0, downloads.get())
            assertEquals(RACE_READ, oldStep.toolName)
            assertFalse(fixture.ledger.finishLiveStep(old.permit, oldStep.stepId, success = true))

            queue.settle(generation)
            assertEquals(StepExecutionStatus.CANCELLED, fixture.repository.listTaskSteps(old.taskId).single().status)
            val current = fixture.claim(old.taskId)
            assertNotEquals(old.binding.runId, current.binding.runId)
            val repaired = fixture.run(this, queue, current) { request ->
                assertTrue(
                    "The verified correction must reach the new model request",
                    request.messages.any { it.role == MessageRole.USER && it.content.endsWith(correction) },
                )
                assertFalse(request.messages.any { it.role == MessageRole.TOOL })
                ChatCompletion("Synthetic scope acknowledged")
            }.await()
            assertTrue(repaired.success)
            assertEquals(0, repaired.toolCalls)
            assertFalse(File(checkNotNull(repaired.sessionPath)).exists())
            assertEquals(0, fixture.ledger.get(old.taskId)?.confirmedSteps)
            assertFalse(fixture.ledger.finishLiveStep(old.permit, oldStep.stepId, success = true))
            assertTrue(fixture.repository.parkStoppedLiveRun(current.run, generation, "fixture_finished"))
            queue.drive(generation)
        }
    }

    @Test
    fun cancellationWhileTheModelIsInFlightRejectsItsLateCallsAndPublication() = scenario { fixture ->
        val conversation = fixture.conversation("traffic-bot", "traffic-cancel")
        val queue = fixture.queue(this)
        val generation = ProcessWriteGate.generation
        queue.drive(generation)
        val dispatches = AtomicInteger()

        repeat(REPETITIONS) {
            val attempt = fixture.start(conversation)
            val modelStarted = CompletableDeferred<Unit>()
            val releaseResponse = CompletableDeferred<Unit>()
            val running = fixture.run(this, queue, attempt, onDispatch = { dispatches.incrementAndGet() }) {
                withContext(NonCancellable) {
                    modelStarted.complete(Unit)
                    releaseResponse.await()
                    tools(readCall(), downloadCall())
                }
            }
            modelStarted.await()
            try {
                checkNotNull(
                    fixture.ledger.enqueueUiCommand(
                        attempt.binding,
                        BotLiveCommandKind.CANCEL,
                        "cancel",
                        attempt.permit.stateVersion,
                    ),
                )
                assertFalse(fixture.ledger.canExecute(attempt.permit))
                queue.drive(generation)
                assertFalse(running.isCompleted)
            } finally {
                releaseResponse.complete(Unit)
            }
            running.expectYield()
            queue.settle(generation)

            val cancelled = checkNotNull(fixture.ledger.get(attempt.taskId))
            assertEquals(BotLivePhase.CANCELLED, cancelled.phase)
            assertEquals(cancelled.controlSequence, cancelled.appliedSequence)
            assertEquals(0, dispatches.get())
            assertTrue(fixture.repository.listTaskSteps(attempt.taskId).isEmpty())
            assertFalse(fixture.publishLate(attempt))
        }
    }

    @Test
    fun repeatedAndConcurrentDispatchesConsumeEachConfirmationOnlyOnce() = scenario { fixture ->
        val conversation = fixture.conversation("traffic-bot", "traffic-replay")
        val attempt = fixture.start(conversation)
        val effects = AtomicInteger()

        repeat(REPETITIONS) { index ->
            val spec = action(index)
            fixture.approve(attempt, spec)
            val contendersReady = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val sent = coroutineScope {
                val ready = AtomicInteger()
                val contenders = List(2) {
                    async {
                        if (ready.incrementAndGet() == 2) contendersReady.complete(Unit)
                        release.await()
                        fixture.ledger.beginAction(attempt.permit, spec)?.also { effects.incrementAndGet() }
                    }
                }
                contendersReady.await()
                release.complete(Unit)
                contenders.awaitAll().filterNotNull().single()
            }
            assertEquals(BotLiveActionStatus.SENT, sent.status)
            assertTrue(fixture.ledger.markActionVerified(sent))
            assertNull(fixture.ledger.beginAction(attempt.permit, spec))
            assertEquals(index + 1, effects.get())
        }
        assertTrue(fixture.ledger.unresolvedActions(attempt.binding).isEmpty())
    }

    @Test
    fun switchingSpacesWithAnInFlightResponseCannotBorrowAnotherBotOrTask() = scenario { fixture ->
        val first = fixture.conversation("traffic-a", "traffic-a-origin")
        val sibling = fixture.conversation(first.botId, "traffic-a-other")
        val other = fixture.conversation("traffic-b", "traffic-b-origin")
        val primarySpace = fixture.currentSpace()
        val secondarySpace = "traffic-secondary"
        val queue = fixture.queue(this)
        val generation = ProcessWriteGate.generation
        queue.drive(generation)
        val sameBotOtherTask = fixture.start(sibling)
        fixture.settings.saveCurrentSpaceId(secondarySpace)
        val otherBotTask = fixture.start(other)
        fixture.settings.saveCurrentSpaceId(primarySpace)
        val dispatches = AtomicInteger()

        repeat(REPETITIONS) {
            val source = fixture.start(first)
            val requested = CompletableDeferred<Unit>()
            val answer = CompletableDeferred<Unit>()
            val old = fixture.run(this, queue, source, onDispatch = { dispatches.incrementAndGet() }) {
                requested.complete(Unit)
                answer.await()
                tools(readCall())
            }
            requested.await()
            assertTrue(fixture.ledger.canExecute(sameBotOtherTask.permit))
            val foreign = fixture.submit(sibling, "Cancel the synthetic task")
            assertNull(
                fixture.ledger.enqueueCommand(
                    source.binding,
                    BotLiveCommandKind.CANCEL,
                    foreign.event.dedupeKey.removePrefix("input:"),
                ),
            )

            fixture.settings.saveCurrentSpaceId(secondarySpace)
            assertTrue(fixture.ledger.canExecute(otherBotTask.permit))
            assertNull(fixture.ledger.get(source.taskId))
            assertNull(
                fixture.ledger.enqueueUiCommand(
                    source.binding,
                    BotLiveCommandKind.CANCEL,
                    "wrong-space",
                    source.permit.stateVersion,
                ),
            )
            answer.complete(Unit)
            old.expectYield()
            assertFalse(fixture.publishLate(source))
            assertTrue(fixture.repository.listTaskSteps(source.taskId).isEmpty())
            assertEquals(0, dispatches.get())

            fixture.settings.saveCurrentSpaceId(primarySpace)
            assertTrue(fixture.ledger.canExecute(sameBotOtherTask.permit))
            assertNull(fixture.ledger.get(otherBotTask.taskId))
            assertTrue(fixture.repository.parkStoppedLiveRun(source.run, generation, "space_changed"))
            queue.drive(generation)
        }
    }

    @Test
    fun lostSubmissionReceiptSurvivesDatabaseReopenWithoutASecondEffect() = scenario(diskBacked = true) { fixture ->
        val conversation = fixture.conversation("traffic-bot", "traffic-reopen")
        val old = fixture.start(conversation)
        val spec = action(0)
        val effects = AtomicInteger()
        fixture.approve(old, spec)
        val sent = checkNotNull(fixture.ledger.beginAction(old.permit, spec))
        effects.incrementAndGet()
        assertEquals(BotLiveActionStatus.SENT, sent.status)

        fixture.reopen()
        assertEquals(1, fixture.ledger.recoverInterrupted())
        assertEquals(0, fixture.ledger.recoverInterrupted())
        val state = checkNotNull(fixture.ledger.get(old.taskId))
        assertEquals(BotLivePhase.RECOVERY, state.phase)
        val unknown = fixture.ledger.unresolvedActions(old.binding).single()
        assertEquals(BotLiveActionStatus.UNKNOWN, unknown.status)
        assertFalse(fixture.ledger.markActionVerified(sent))
        assertNull(fixture.ledger.enqueueUiCommand(old.binding, BotLiveCommandKind.RESUME, "resume", state.stateVersion))
        assertNull(fixture.repository.claimAndOpenRun(old.taskId))
        assertEquals(1, effects.get())

        assertTrue(fixture.ledger.reconcileVerifiedAction(old.binding, unknown))
        val recovered = checkNotNull(fixture.ledger.get(old.taskId))
        checkNotNull(
            fixture.ledger.enqueueUiCommand(
                old.binding,
                BotLiveCommandKind.RESUME,
                "verified-resume",
                recovered.stateVersion,
            ),
        )
        fixture.queue(this).settle(old.binding.generation)
        val resumed = fixture.claim(old.taskId)
        val receipt = checkNotNull(fixture.ledger.prepareAction(resumed.permit, spec))
        assertEquals(BotLiveActionStatus.VERIFIED, receipt.status)
        assertNull(fixture.ledger.beginAction(resumed.permit, spec)?.also { effects.incrementAndGet() })
        assertEquals(1, effects.get())
    }

    @Test
    fun amendmentInvalidatesTheWaitingApprovalAndRequiresANewReceipt() = scenario { fixture ->
        val conversation = fixture.conversation("traffic-bot", "traffic-approval")
        val old = fixture.start(conversation)
        val firstStep = fixture.recordStep(old, 1, RACE_DOWNLOAD)
        val firstApproval = fixture.requestApproval(old, firstStep, "all")
        assertEquals(BotTaskStatus.WAITING_APPROVAL, fixture.repository.getTask(old.taskId)?.status)

        checkNotNull(
            fixture.submit(
                conversation,
                "Only the synthetic east region",
                BotLiveInputCommand(old.binding, BotLiveCommandKind.AMEND),
            ).nativeCommand,
        )
        assertFalse(fixture.repository.settleApproval(firstApproval.approvalId, ApprovalStatus.APPROVED, ApprovalService.ACTOR_USER))
        assertFalse(fixture.repository.resumeLiveApproval(firstApproval.approvalId, old.permit))
        fixture.queue(this).settle(old.binding.generation)
        assertEquals(ApprovalStatus.INVALIDATED, fixture.repository.getApproval(firstApproval.approvalId)?.status)
        assertFalse(fixture.ledger.finishLiveStep(old.permit, firstStep.stepId, success = true))

        val current = fixture.claim(old.taskId)
        val newStep = fixture.recordStep(current, 1, RACE_DOWNLOAD, argumentsHash = "fixture-east")
        val newApproval = fixture.requestApproval(current, newStep, "east")
        assertNotEquals(firstApproval.approvalId, newApproval.approvalId)
        assertNotEquals(firstApproval.argumentsHash, newApproval.argumentsHash)
        assertFalse(fixture.repository.resumeLiveApproval(firstApproval.approvalId, current.permit))
        assertFalse(fixture.ledger.canExecute(current.permit))
        assertTrue(fixture.repository.settleApproval(newApproval.approvalId, ApprovalStatus.APPROVED, ApprovalService.ACTOR_USER))
        assertTrue(fixture.repository.resumeLiveApproval(newApproval.approvalId, current.permit))
        assertTrue(fixture.ledger.canExecute(current.permit))
    }

    @Test
    fun ambiguousInputFreezesOnlyTheCandidatesAndDeletedClarificationCannotResumeThem() = scenario { fixture ->
        val conversation = fixture.conversation("traffic-bot", "traffic-freeze")
        val unrelated = fixture.conversation("traffic-other", "traffic-unrelated")
        val queue = fixture.queue(this)
        val generation = ProcessWriteGate.generation
        queue.drive(generation)
        val first = fixture.start(conversation)
        val second = fixture.start(conversation)
        val untouched = fixture.start(unrelated)
        val spec = action(0)
        fixture.approve(first, spec)
        fixture.approve(second, spec)
        fixture.approve(untouched, spec)

        val input = fixture.submit(conversation, "Change that synthetic report", freezes = listOf(first.binding, second.binding))
        assertEquals(setOf(first.taskId, second.taskId), input.nativeFrozenTaskIds.toSet())
        assertNull(fixture.ledger.beginAction(first.permit, spec))
        assertNull(fixture.ledger.beginAction(second.permit, spec))
        assertEquals(BotLiveActionStatus.SENT, fixture.ledger.beginAction(untouched.permit, spec)?.status)
        queue.settle(generation)

        val sourceId = input.event.dedupeKey.removePrefix("input:")
        checkNotNull(fixture.ledger.resolveClarification(first.binding, BotLiveCommandKind.AMEND, sourceId))
        assertNull(fixture.ledger.resolveClarification(second.binding, BotLiveCommandKind.AMEND, sourceId))
        fixture.deleteInput(conversation, sourceId)
        queue.settle(generation)

        assertEquals(BotLivePhase.NEEDS_CONFIRMATION, fixture.ledger.get(first.taskId)?.phase)
        assertEquals(BotLivePhase.NEEDS_CONFIRMATION, fixture.ledger.get(second.taskId)?.phase)
        assertNull(fixture.repository.claimAndOpenRun(first.taskId))
        assertNull(fixture.repository.claimAndOpenRun(second.taskId))
    }

    @Test
    fun progressAndNotificationsStayInOrderAcrossReplayRevokeDeleteAndRestore() = scenario { fixture ->
        val conversation = fixture.conversation("traffic-bot", "traffic-progress")
        val other = fixture.conversation("traffic-other", "traffic-other-progress")
        val attempt = fixture.start(conversation)
        val generation = attempt.binding.generation
        val queue = fixture.queue(this)
        val delivery = fixture.delivery()
        val page = BotLiveProgressPage(conversation.botId, conversation.sessionId, fixture.currentSpace(), generation)
        val manager = checkNotNull(fixture.context.getSystemService(NotificationManager::class.java))
        MuseNotificationManager(fixture.context).ensureChannels()
        fixture.settings.saveNotificationPolicy("always")

        assertTrue(
            fixture.ledger.appendProgress(
                attempt.binding,
                BotLiveProgressKind.RISK,
                "outcome-unknown",
                attempt.permit.stateVersion,
                2,
            ),
        )
        assertFalse(
            fixture.ledger.appendProgress(
                attempt.binding,
                BotLiveProgressKind.RISK,
                "outcome-unknown",
                attempt.permit.stateVersion,
                3,
            ),
        )
        assertFalse(
            fixture.ledger.appendProgress(
                attempt.binding,
                BotLiveProgressKind.MILESTONE,
                "report-found",
                attempt.permit.stateVersion,
                1,
            ),
        )
        val visible = delivery.enterPage(page)
        try {
            delivery.drain()
            assertTrue(manager.activeNotifications.isEmpty())
        } finally {
            visible.close()
        }
        val event = delivery.observeMessages(page).first().single()
        assertEquals(attempt.binding, delivery.resolveNotification(conversation.sessionId, event.id))
        assertNull(delivery.resolveNotification(other.sessionId, event.id))
        val reopenedDelivery = fixture.delivery()
        reopenedDelivery.drain()
        assertTrue(manager.activeNotifications.isEmpty())
        assertEquals(listOf(event.id), reopenedDelivery.observeMessages(page).first().map { it.id })

        assertTrue(
            fixture.ledger.appendProgress(
                attempt.binding,
                BotLiveProgressKind.NEEDS_USER,
                "login-page",
                attempt.permit.stateVersion,
                4,
            ),
        )
        reopenedDelivery.drain()
        assertEquals(1, manager.activeNotifications.size)
        assertEquals(event.id, reopenedDelivery.observeMessages(page).first().first().id)
        manager.cancelAll()
        fixture.delivery().drain()
        assertTrue(manager.activeNotifications.isEmpty())

        checkNotNull(
            fixture.ledger.enqueueUiCommand(
                attempt.binding,
                BotLiveCommandKind.REVOKE,
                "revoke",
                attempt.permit.stateVersion,
            ),
        )
        assertFalse(fixture.ledger.canExecute(attempt.permit))
        assertNull(reopenedDelivery.resolveNotification(conversation.sessionId, event.id))
        queue.settle(generation)
        val terminal = checkNotNull(fixture.ledger.get(attempt.taskId))
        assertEquals(BotLivePhase.CANCELLED, terminal.phase)
        assertFalse(
            fixture.ledger.appendProgress(
                attempt.binding,
                BotLiveProgressKind.MILESTONE,
                "report-found",
                terminal.stateVersion,
                4,
            ),
        )
        assertFalse(fixture.publishLate(attempt))

        val deleted = fixture.start(other)
        assertTrue(
            fixture.ledger.appendProgress(
                deleted.binding,
                BotLiveProgressKind.RISK,
                "outcome-unknown",
                deleted.permit.stateVersion,
                1,
            ),
        )
        val deletedEvent = checkNotNull(fixture.ledger.latestProgress(deleted.binding))
        assertEquals(1, fixture.db.sessionDao().softDelete(other.sessionId, fixture.now))
        reopenedDelivery.drain()
        assertNull(fixture.db.messageDao().getById(other.sessionId, deletedEvent.messageId))
        assertNull(reopenedDelivery.resolveNotification(other.sessionId, deletedEvent.eventId))
        assertFalse(fixture.publishLate(deleted))

        assertTrue(ProcessWriteGate.begin())
        try {
            assertFalse(fixture.publishLate(attempt))
            assertNull(reopenedDelivery.resolveNotification(conversation.sessionId, event.id))
        } finally {
            ProcessWriteGate.end()
        }
        assertFalse(fixture.publishLate(attempt))
        assertTrue(reopenedDelivery.observeMessages(page).first().isEmpty())
    }

    @Test
    fun deletingTheOriginalInputDuringModelExecutionStopsItsLateTool() = scenario { fixture ->
        val conversation = fixture.conversation("traffic-bot", "traffic-delete")
        val attempt = fixture.start(conversation)
        val queue = fixture.queue(this)
        val waiting = CompletableDeferred<Unit>()
        val response = CompletableDeferred<Unit>()
        val old = fixture.run(this, queue, attempt) {
            waiting.complete(Unit)
            response.await()
            tools(readCall())
        }
        waiting.await()
        fixture.deleteInput(conversation, attempt.binding.requestMessageId)
        assertFalse(fixture.ledger.canExecute(attempt.permit))
        response.complete(Unit)
        old.expectYield()
        assertTrue(fixture.repository.listTaskSteps(attempt.taskId).isEmpty())
        assertFalse(fixture.publishLate(attempt))
    }

    @Test
    fun rateLimitInterruptedResponseAndMissingBodyNeverReplayACompletedTool() = scenario { fixture ->
        val conversation = fixture.conversation("traffic-bot", "traffic-model-errors")
        val queue = fixture.queue(this)
        val generation = ProcessWriteGate.generation
        queue.drive(generation)
        val responses: List<() -> ChatCompletion> = listOf(
            { throw ProviderException(ProviderError.RateLimit(displayMessage = "Synthetic limit")) },
            { throw IOException("Synthetic interrupted response") },
            { ChatCompletion("", reasoningContent = "Synthetic private thought") },
            { ChatCompletion("✅") },
            { ChatCompletion("<think>Synthetic private thought</think>") },
        )

        responses.forEach { finish ->
            val attempt = fixture.start(conversation)
            val reads = AtomicInteger()
            var calls = 0
            val result = fixture.run(this, queue, attempt, read = {
                reads.incrementAndGet()
                "Synthetic verified result"
            }) { request ->
                when (++calls) {
                    1 -> {
                        assertTrue(hasTool(request, RACE_READ))
                        tools(readCall())
                    }
                    2 -> {
                        assertVerifiedRead(request)
                        finish()
                    }
                    3 -> {
                        assertTrue("Recovery summary must offer zero tools", request.tools.isNullOrEmpty())
                        assertVerifiedRead(request)
                        throw IOException("Synthetic summary failure")
                    }
                    else -> error("Unexpected repeat model request")
                }
            }.await()
            assertEquals(3, calls)
            assertEquals(1, reads.get())
            assertFalse(result.success)
            assertTrue(result.summary.isEmpty())
            assertTrue(!result.error.isNullOrBlank())
            assertEquals(1, fixture.ledger.get(attempt.taskId)?.confirmedSteps)
            assertEquals(StepExecutionStatus.SUCCEEDED, fixture.repository.listTaskSteps(attempt.taskId).single().status)
            assertNull(fixture.db.botEventDao().latestOfKind(attempt.taskId, attempt.run.runId, BotEventKind.TASK_RESULT_READY))
            assertTrue(fixture.repository.parkStoppedLiveRun(attempt.run, generation, "model_result_unavailable"))
            queue.drive(generation)
        }
    }

    @Test
    fun modelRateLimitCanUseVerifiedResultInOneToolFreeSummary() = scenario { fixture ->
        val conversation = fixture.conversation("traffic-bot", "traffic-rate-limit")
        val attempt = fixture.start(conversation)
        val queue = fixture.queue(this)
        val reads = AtomicInteger()
        var calls = 0
        val result = fixture.run(this, queue, attempt, read = {
            reads.incrementAndGet()
            "Synthetic verified result"
        }) { request ->
            when (++calls) {
                1 -> {
                    assertTrue(hasTool(request, RACE_READ))
                    tools(readCall())
                }
                2 -> {
                    assertVerifiedRead(request)
                    throw ProviderException(ProviderError.RateLimit(displayMessage = "Synthetic limit"))
                }
                3 -> {
                    assertTrue(request.tools.isNullOrEmpty())
                    assertVerifiedRead(request)
                    ChatCompletion("The synthetic result was verified")
                }
                else -> error("Unexpected repeat model request")
            }
        }.await()
        assertTrue(result.success)
        assertTrue(result.summary.isNotBlank())
        assertEquals(3, calls)
        assertEquals(1, reads.get())
        assertEquals(1, fixture.ledger.get(attempt.taskId)?.confirmedSteps)
    }

    @Test
    fun deniedReadCannotSupplyEvidenceForARateLimitSummary() = scenario { fixture ->
        val conversation = fixture.conversation("denied-bot", "denied-chat")
        val owner = checkNotNull(fixture.db.assistantDao().getById(conversation.botId))
        val policies = AssistantToolPolicyStore(fixture.context)
        val generation = ProcessWriteGate.generation
        assertTrue(policies.set(owner, RACE_READ, AssistantToolPolicy.INHERIT, AssistantToolPolicy.DENY, generation))
        try {
            val attempt = fixture.start(conversation)
            val queue = fixture.queue(this)
            var calls = 0
            val dispatches = AtomicInteger()
            val result = fixture.run(this, queue, attempt, onDispatch = { dispatches.incrementAndGet() }) { request ->
                when (++calls) {
                    1 -> tools(readCall())
                    2 -> {
                        val rejection = request.messages.single { it.role == MessageRole.TOOL }
                        assertEquals("read", rejection.toolCallId)
                        assertTrue(rejection.content.startsWith("Error:"))
                        throw ProviderException(ProviderError.RateLimit(displayMessage = "Synthetic limit"))
                    }
                    else -> error("An unauthorized tool cannot supply a verified result")
                }
            }.await()
            assertEquals(2, calls)
            assertEquals(0, dispatches.get())
            assertFalse(result.success)
            assertTrue(result.summary.isEmpty())
            assertEquals(0, fixture.ledger.get(attempt.taskId)?.confirmedSteps)
            assertNull(fixture.db.botEventDao().latestOfKind(attempt.taskId, attempt.run.runId, BotEventKind.TASK_RESULT_READY))
        } finally {
            assertTrue(policies.set(owner, RACE_READ, AssistantToolPolicy.DENY, AssistantToolPolicy.INHERIT, generation))
        }
    }

    @Test
    fun correctionWhileSummarizingCannotPublishTheStaleAnswerOrRepeatTheRead() = scenario { fixture ->
        val conversation = fixture.conversation("summary-bot", "summary-chat")
        val attempt = fixture.start(conversation)
        val queue = fixture.queue(this)
        val summarizing = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val reads = AtomicInteger()
        var calls = 0
        val running = fixture.run(this, queue, attempt, read = {
            reads.incrementAndGet()
            "Synthetic verified result"
        }) { request ->
            when (++calls) {
                1 -> tools(readCall())
                2 -> ChatCompletion("", reasoningContent = "Synthetic thought")
                3 -> {
                    assertTrue(request.tools.isNullOrEmpty())
                    assertVerifiedRead(request)
                    summarizing.complete(Unit)
                    release.await()
                    ChatCompletion("Stale synthetic summary")
                }
                else -> error("Unexpected replay")
            }
        }
        summarizing.await()
        try {
            fixture.submit(conversation, "Use the corrected region", BotLiveInputCommand(attempt.binding, BotLiveCommandKind.AMEND))
            assertFalse(fixture.ledger.canExecute(attempt.permit))
        } finally {
            release.complete(Unit)
        }
        running.expectYield()
        queue.settle(attempt.binding.generation)
        assertEquals(1, reads.get())
        assertEquals(3, calls)
        assertFalse(fixture.publishLate(attempt))
        assertNull(fixture.db.botEventDao().latestOfKind(attempt.taskId, attempt.run.runId, BotEventKind.TASK_RESULT_READY))
    }

    private fun scenario(diskBacked: Boolean = false, block: suspend CoroutineScope.(BotLiveRaceFixture) -> Unit) = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        BotLiveFeatures.initialize(context)
        BotLiveRaceFixture(context, temporary.newFolder(), diskBacked).use { fixture ->
            // Permission checks must see the same enabled assistant and the current database after a reopen.
            mockkObject(MuseDb.Companion)
            try {
                every { MuseDb.get(context.applicationContext) } answers { fixture.db }
                withTimeout(180_000) { block(fixture) }
            } finally {
                unmockkObject(MuseDb.Companion)
            }
        }
    }

    private suspend fun Deferred<*>.expectYield() {
        try {
            await()
            error("A stale native execution returned normally")
        } catch (yield: BotLiveYield) {
            assertTrue(yield.reason.isNotBlank())
        }
    }

    private suspend fun BotLiveRaceFixture.publishLate(attempt: RaceExecution) = repository.finishExecution(
        attempt.taskId,
        attempt.binding.runId,
        attempt.binding.revision,
        "Synthetic stale result",
        generation = attempt.binding.generation,
        expectedLiveStateVersion = attempt.permit.stateVersion,
    )

    private suspend fun BotLiveRaceFixture.approve(attempt: RaceExecution, spec: BotLiveActionSpec) {
        val prepared = checkNotNull(ledger.prepareAction(attempt.permit, spec))
        assertTrue(ledger.authorizeAction(attempt.binding, spec.actionId, spec.actionDigest, prepared.confirmationId))
    }

    private suspend fun BotLiveRaceFixture.requestApproval(
        attempt: RaceExecution,
        step: TaskStepEntity,
        region: String,
    ): ApprovalRequestEntity = checkNotNull(
        repository.requestApproval(
            taskId = attempt.taskId,
            runId = attempt.run.runId,
            taskRevision = attempt.binding.revision,
            stepId = step.stepId,
            toolCallId = "download-$region",
            toolName = step.toolName,
            arguments = """{"region":"$region"}""",
            argumentsHash = step.argumentsHash,
            baseHash = step.baseHash,
            sideEffect = step.sideEffect,
            risk = "DANGEROUS",
            livePermit = attempt.permit,
        ),
    )

    private fun action(index: Int) = BotLiveActionSpec(
        "synthetic-submit-$index",
        BotLiveActionKind.SUBMIT,
        index.toString(16).padStart(64, '0'),
    )

    private fun hasTool(request: RaceModelRequest, name: String) = request.tools.orEmpty().any { it.name == name }

    private fun assertVerifiedRead(request: RaceModelRequest) {
        val result = request.messages.single { it.role == MessageRole.TOOL }
        assertEquals("read", result.toolCallId)
        assertEquals("Synthetic verified result", result.content)
    }

    private fun readCall() = ToolCall("read", RACE_READ, "{}")

    private fun downloadCall() = ToolCall("download", RACE_DOWNLOAD, """{"region":"nationwide","month":"2026-11","pageGeneration":1}""")

    private fun tools(vararg calls: ToolCall) = ChatCompletion("", "tool_calls", calls.toList())

    private companion object {
        const val REPETITIONS = 100
    }
}
