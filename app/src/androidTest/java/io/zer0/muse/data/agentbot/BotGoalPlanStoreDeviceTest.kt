package io.zer0.muse.data.agentbot

import android.content.Context
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.data.AgentTeam
import io.zer0.muse.data.MultiAgentConfig
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.tools.ExplicitDelegationTarget
import io.zer0.muse.data.session.MessageEntity
import io.zer0.muse.data.session.MessageFtsDdl
import io.zer0.muse.data.session.MessageFtsRuntime
import io.zer0.muse.data.session.MessageImageStore
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.data.session.SessionRepository
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BotGoalPlanStoreDeviceTest {
    @Test
    fun duplicateConfirmationCreatesOneScopedTaskAndOneReceipt() = withFixture {
        val results = coroutineScope { List(2) { async { accept() } }.awaitAll() }
        val task = requireNotNull(results.first()).task
        assertEquals(listOf(task.taskId, task.taskId), results.map { it?.task?.taskId })
        assertEquals(1, results.count { it?.receipt != null })
        assertEquals(1, db.botTaskDao().getAll().size)
        assertEquals(1, db.agentGoalDao().getAll().size)
        assertEquals("Keep this draft", db.sessionDao().getById(scope.sessionId)?.inputDraft)
        assertEquals(4, db.messageDao().countMessages())
        assertEquals(plan, repository().loadAcceptedGoalPlan(task)?.plan)
        assertEquals(1, repository().observeGoalPlans(scope).first().size)
        assertNull(accept(plan.copy(title = "Altered proposal")))
        assertNull(accept(owner = scope.copy(sessionId = "other")))
        assertNull(accept(owner = scope.copy(spaceId = "other")))
    }

    @Test
    fun closedGoalCanBeRestoredAcrossRepositoryInstancesAndDoesNotReturnAfterRestart() = withFixture {
        requireNotNull(accept())
        val original = repo.observeGoalPlans(scope).first().single()
        assertTrue(original.dockInContext)
        assertTrue(repo.setGoalPlanDockOpen(scope, original, open = false) { true })
        assertTrue(repo.setGoalPlanDockOpen(scope, original, open = false) { true })
        val reopened = repository()
        val hidden = reopened.observeGoalPlans(scope).first().single()
        assertTrue(hidden.dockHidden)
        assertFalse(reopened.setGoalPlanDockOpen(scope.copy(spaceId = "other"), hidden, open = true) { true })
        assertTrue(reopened.setGoalPlanDockOpen(scope, hidden, open = true) { true })
        assertFalse(repository().observeGoalPlans(scope).first().single().dockHidden)

        assertNotNull(reopened.restartConversationContext(scope.botId, scope.sessionId, scope.generation))
        assertFalse(repository().observeGoalPlans(scope).first().single().dockInContext)
        assertFalse(reopened.setGoalPlanDockOpen(scope, original, open = true) { true })
    }

    @Test
    fun failuresRollBackAndUnpublishedAssistantTextCannotAuthorize() = withFixture {
        val untrustedId = "unpublished-proposal"
        db.messageDao().upsert(
            MessageEntity(untrustedId, scope.sessionId, "ASSISTANT", sourceText, modelId = "fixture", createdAt = 3),
        )
        val untrusted = requireNotNull(BotGoalPlanDraft.read(untrustedId, sourceText)).plan
        assertNull(accept(untrusted))
        val attempt = runCatching { accept(throwDuringReceipt = true) }
        assertTrue(attempt.isFailure || attempt.getOrNull() == null)
        assertEquals(3, db.messageDao().countMessages())
        assertTrue(db.botTaskDao().getAll().isEmpty())
        assertTrue(db.agentGoalDao().getAll().isEmpty())
        assertNotNull(accept())
    }

    @Test
    fun pauseSurvivesRepositoryReplacementAndStaleRunCannotControlOrSettle() = withFixture {
        val task = requireNotNull(accept()).task
        assertNotNull(repo.changeGoalPlanControl(scope, task.taskId, null, BotGoalControlCommand.PAUSE) { true })
        val restored = repository()
        assertEquals(BotGoalControlState.PAUSED, restored.observeGoalPlans(scope).first().single().control)
        assertNull(restored.claimAndOpenRun(task.taskId))
        assertNotNull(restored.changeGoalPlanControl(scope, task.taskId, null, BotGoalControlCommand.RESUME) { true })
        val (running, run) = requireNotNull(restored.claimAndOpenRun(task.taskId))
        assertNull(restored.changeGoalPlanControl(scope, task.taskId, null, BotGoalControlCommand.STOP) { true })
        assertFalse(restored.mayExecuteGoalPlan(running, run, scope.generation + 1))
        assertTrue(restored.recordGoalPlanStep(running, run, scope.generation, 0, BotGoalStepState.VERIFIED, "verified"))
        assertFalse(restored.recordGoalPlanStep(running, run, scope.generation, 0, BotGoalStepState.RUNNING, "late"))
        assertTrue(restored.recordGoalPlanReceipt(running, run, scope.generation, "review-attempt", "one"))
        assertFalse(restored.recordGoalPlanReceipt(running, run, scope.generation, "review-attempt", "other"))
        assertEquals("one", repository().loadGoalPlanReceipt(running, run, "review-attempt"))
        restored.pruneEvents(retentionMs = 0L)
        assertEquals(plan, repository().loadAcceptedGoalPlan(running)?.plan)
        assertEquals(BotGoalStepState.VERIFIED, restored.observeGoalPlans(scope).first().single().steps.single().state)
        assertNotNull(restored.changeGoalPlanControl(scope, task.taskId, run.runId, BotGoalControlCommand.STOP) { true })
        assertTrue(restored.settleTaskCancellation(running, scope.generation))
        assertFalse(restored.mayExecuteGoalPlan(running, run, scope.generation))
        assertEquals(BotTaskStatus.CANCELLED, restored.getTask(task.taskId)?.status)
    }

    @Test
    fun explicitRepeatIsIdempotentAndOnlyTheLatestSettledInstanceCanContinueTheChain() = withFixture {
        val first = requireNotNull(accept()).task
        assertFalse(repo.observeGoalPlans(scope).first().single().canRepeat)
        assertNull(accept(previousTaskId = first.taskId))
        closeWithoutRunning(first)
        assertTrue(repository().observeGoalPlans(scope).first().single().canRepeat)

        val repeats = coroutineScope { List(2) { async { accept(previousTaskId = first.taskId) } }.awaitAll() }
        val second = requireNotNull(repeats.first()).task
        assertNotEquals(first.taskId, second.taskId)
        assertNotEquals(first.requestMessageId, second.requestMessageId)
        assertEquals(listOf(second.taskId, second.taskId), repeats.map { it?.task?.taskId })
        assertEquals(1, repeats.count { it?.receipt != null })
        assertEquals(listOf(second.taskId, first.taskId), repository().observeGoalPlans(scope).first().map { it.task.taskId })
        assertTrue(repo.observeGoalPlans(scope).first().none { it.canRepeat })
        assertNull(accept(previousTaskId = second.taskId))
        assertEquals(first.taskId, accept()?.task?.taskId)

        closeWithoutRunning(second)
        val third = requireNotNull(accept(previousTaskId = second.taskId)).task
        assertNotEquals(second.taskId, third.taskId)
        assertNull(accept(previousTaskId = first.taskId)?.receipt)
        assertEquals(3, db.botTaskDao().getAll().size)
        assertEquals(3, db.agentGoalDao().getAll().size)
        assertEquals(8, db.messageDao().countMessages())
    }

    @Test
    fun repeatRechecksScopeAndPermissionBeforeAndAfterReceipt() = withFixture {
        val first = requireNotNull(accept()).task
        closeWithoutRunning(first)
        assertNull(accept(owner = scope.copy(sessionId = "other"), previousTaskId = first.taskId))
        assertNull(accept(owner = scope.copy(spaceId = "elsewhere"), previousTaskId = first.taskId))
        assertNull(accept(previousTaskId = first.taskId, repeatPermissions = { _, _ -> false }))
        var checks = 0
        val attempt = runCatching {
            accept(previousTaskId = first.taskId, repeatPermissions = { _, _ -> ++checks == 1 })
        }
        assertTrue(attempt.isFailure || attempt.getOrNull() == null)
        assertEquals(2, checks)
        assertEquals(1, db.botTaskDao().getAll().size)
        assertEquals(4, db.messageDao().countMessages())
        assertTrue(repo.observeGoalPlans(scope).first().single().canRepeat)
        assertNotNull(accept(previousTaskId = first.taskId))
    }

    @Test
    fun terminalStatusCannotHideUnsettledChildOrUncertainSideEffects() = withFixture {
        val first = requireNotNull(accept()).task
        closeWithoutRunning(first)
        val child = TaskRunEntity(
            runId = "child", taskId = "delegated:fixture", parentTaskId = first.taskId,
            status = TaskRunStatus.RUNNING, startedAt = 2,
        )
        db.taskRunDao().upsert(child)
        assertNull(accept(previousTaskId = first.taskId))
        assertFalse(repo.observeGoalPlans(scope).first().single().canRepeat)
        db.taskRunDao().upsert(child.copy(status = TaskRunStatus.COMPLETED, finishedAt = 4))
        db.taskStepDao().upsert(
            TaskStepEntity(
                stepId = "child-step", runId = child.runId, sideEffect = StepSideEffect.NO_BLIND_REPLAY,
                status = StepExecutionStatus.FAILED, finishedAt = 3,
            ),
        )
        assertNull(accept(previousTaskId = first.taskId))
        assertFalse(repo.observeGoalPlans(scope).first().single().canRepeat)
    }


    @Test
    fun aSuccessFlagAloneCannotAuthorizeRepeatButReviewedSuccessCan() = withFixture {
        val first = requireNotNull(accept()).task
        db.botTaskDao().upsert(first.copy(status = BotTaskStatus.SUCCEEDED))
        assertNull(accept(previousTaskId = first.taskId))
        db.botTaskDao().upsert(first)

        val (_, run) = requireNotNull(repo.claimAndOpenRun(first.taskId))
        assertTrue(repo.finishExecution(first.taskId, run.runId, first.revision, "verified fixture", scope.generation))
        val decision = ReviewDecision(
            disposition = ReviewDisposition.ACCEPT,
            publicationAllowed = true,
            finalState = BotTaskStatus.SUCCEEDED,
            userVisibleSummary = "Verified",
            publicationKey = PublicationService.publicationKeyFor(first.taskId, run.runId, first.revision),
        )
        assertEquals(
            AgentBotRepository.ReviewCommitResult.COMMITTED,
            repo.commitReview(first.taskId, run.runId, first.revision, BotTaskStatusMachine.Event.REVIEW_ACCEPT, decision.encode()),
        )
        assertTrue(repo.observeGoalPlans(scope).first().single().canRepeat)
        assertNotNull(accept(previousTaskId = first.taskId))
    }

    @Test
    fun repeatTeamRejectsRevokedReviewerAndWillNotSignOverExistingSingleInstance() = withFixture {
        val first = requireNotNull(accept()).task
        closeWithoutRunning(first)
        db.assistantDao().upsert(AssistantEntity("worker", "Worker"))
        db.assistantDao().upsert(AssistantEntity("reviewer", "Reviewer"))
        val team = AgentTeam(id = "fixture-team", name = "Fixture team", memberIds = listOf("worker", "reviewer"))
        val config = MultiAgentConfig(teams = listOf(team))
        val chosen = BotGoalTeamSelection(ExplicitDelegationTarget.team(team, config, team.name), "reviewer")
        db.assistantDao().upsert(AssistantEntity("reviewer", "Reviewer", enabled = false))
        assertNull(accept(previousTaskId = first.taskId, selection = chosen, config = config))
        db.assistantDao().upsert(AssistantEntity("reviewer", "Reviewer"))
        val single = requireNotNull(accept(previousTaskId = first.taskId)).task
        assertNull(accept(previousTaskId = first.taskId, selection = chosen, config = config))
        assertEquals(2, db.botTaskDao().getAll().size)
        assertNull(repo.loadAcceptedGoalPlan(single)?.target)
    }

    @Test
    fun viewingAndObservingADraftCreatesNoTaskGoalOrApproval() = withFixture {
        val store = BotGoalPlanStore(db)
        val messagesBefore = db.messageDao().countMessages()

        assertEquals(plan, requireNotNull(store.readDraft(scope, plan)).plan)
        assertTrue(repo.observeGoalPlans(scope).first().isEmpty())
        assertTrue(repo.goalChatTargets(scope).isEmpty())

        assertTrue(db.botTaskDao().getAll().isEmpty())
        assertTrue(db.agentGoalDao().getAll().isEmpty())
        assertTrue(db.approvalRequestDao().listPending().isEmpty())
        assertEquals(messagesBefore, db.messageDao().countMessages())
    }

    @Test
    fun reenteringTheSameConfirmationReturnsTheOriginalTaskWithoutNewWrites() = withFixture {
        val first = requireNotNull(accept())
        val messagesAfterFirst = db.messageDao().countMessages()

        val second = requireNotNull(accept())

        assertEquals(first.task.taskId, second.task.taskId)
        assertEquals(first.task.requestMessageId, second.task.requestMessageId)
        assertEquals(first.message.id.toString(), second.message.id.toString())
        assertEquals(first.message.content, second.message.content)
        assertNull(second.receipt)
        assertEquals(messagesAfterFirst, db.messageDao().countMessages())
        assertEquals(1, db.botTaskDao().getAll().size)
        assertEquals(1, db.agentGoalDao().getAll().size)
    }

    @Test
    fun acceptedPlanCreatesATraceableGoalWithoutPreAuthorizingWrites() = withFixture {
        val task = requireNotNull(accept()).task
        val goal = db.agentGoalDao().getAll().single()

        assertEquals(BOT_PLAN_GOAL_PREFIX + task.requestMessageId, goal.goalId)
        assertEquals(scope.botId, goal.botId)
        assertEquals(scope.sessionId, goal.originSessionId)
        assertEquals(plan.title, goal.title)
        assertEquals(AgentGoalStatus.ACTIVE, goal.status)
        assertEquals(
            plan.steps,
            AgentGoalEngine(db.agentGoalDao()).parseMilestones(goal.milestonesJson).map { it.title },
        )
        assertEquals(plan.sourceMessageId, requireNotNull(repo.loadAcceptedGoalPlan(task)).plan.sourceMessageId)
        assertTrue(db.approvalRequestDao().listByTask(task.taskId).isEmpty())
        assertEquals("", task.resourceScope)
        assertEquals("", task.permissionScopeId)
    }

    @Test
    fun endingOnePlanTaskSettlesOnlyItsOwnGoal() = withFixture {
        val task = requireNotNull(accept()).task
        val goalId = BOT_PLAN_GOAL_PREFIX + task.requestMessageId
        db.agentGoalDao().upsert(
            AgentGoalEntity(
                goalId = "unrelated-goal",
                botId = scope.botId,
                originSessionId = scope.sessionId,
                title = "Unrelated",
                createdAt = 1L,
                updatedAt = 1L,
            ),
        )

        closeWithoutRunning(task)

        assertEquals(AgentGoalStatus.ABANDONED, db.agentGoalDao().getById(goalId)?.status)
        assertEquals(AgentGoalStatus.ACTIVE, db.agentGoalDao().getById("unrelated-goal")?.status)
    }

    @Test
    fun oldRevisionOrEditedSourceCannotConfirm() = withFixture {
        val messagesBefore = db.messageDao().countMessages()
        assertNull(accept(plan.copy(revision = plan.revision + 1)))
        val source = requireNotNull(db.messageDao().getById(scope.sessionId, plan.sourceMessageId))
        db.messageDao().upsert(source.copy(content = source.content.replace("Read the fixture", "Changed fixture")))

        assertNull(accept())
        assertTrue(db.botTaskDao().getAll().isEmpty())
        assertTrue(db.agentGoalDao().getAll().isEmpty())
        assertEquals(messagesBefore, db.messageDao().countMessages())
    }

    @Test
    fun editedProposalOrConfirmationStopsAnAcceptedPlanFromExecuting() = withFixture {
        val task = requireNotNull(accept()).task
        val (running, run) = requireNotNull(repo.claimAndOpenRun(task.taskId))
        assertTrue(repo.mayExecuteGoalPlan(running, run, scope.generation))

        val source = requireNotNull(db.messageDao().getById(scope.sessionId, plan.sourceMessageId))
        db.messageDao().upsert(source.copy(content = source.content.replace("Read the fixture", "Changed fixture")))
        assertNull(repo.loadAcceptedGoalPlan(task))
        assertFalse(repo.mayExecuteGoalPlan(running, run, scope.generation))

        db.messageDao().upsert(source)
        assertNotNull(repo.loadAcceptedGoalPlan(task))
        assertTrue(repo.mayExecuteGoalPlan(running, run, scope.generation))
        val confirmation = requireNotNull(db.messageDao().getById(scope.sessionId, task.requestMessageId))
        db.messageDao().upsert(confirmation.copy(content = confirmation.content + "\nEdited"))
        assertNull(repo.loadAcceptedGoalPlan(task))
        assertFalse(repo.mayExecuteGoalPlan(running, run, scope.generation))
    }

    @Test
    fun switchedAssistantOrRevokedBindingBlocksTheOldConfirmationAndExecution() = withFixture {
        val task = requireNotNull(accept()).task
        val (running, run) = requireNotNull(repo.claimAndOpenRun(task.taskId))
        val session = requireNotNull(db.sessionDao().getById(scope.sessionId))

        db.sessionDao().update(session.copy(assistantId = "other-bot"))
        assertNull(repo.loadAcceptedGoalPlan(task))
        assertFalse(repo.mayExecuteGoalPlan(running, run, scope.generation))
        assertNull(accept())
        db.sessionDao().update(session)

        db.assistantDao().upsert(AssistantEntity(scope.botId, "Fixture", enabled = false))
        assertNull(repo.loadAcceptedGoalPlan(task))
        assertFalse(repo.mayExecuteGoalPlan(running, run, scope.generation))
        assertNull(accept())
        db.assistantDao().upsert(AssistantEntity(scope.botId, "Fixture", enabled = true))

        db.botBindingDao().upsert(
            BotBindingEntity(
                botId = scope.botId,
                assistantId = scope.botId,
                canonicalAgentSessionId = scope.sessionId,
                enabled = false,
            ),
        )
        assertNull(repo.loadAcceptedGoalPlan(task))
        assertFalse(repo.mayExecuteGoalPlan(running, run, scope.generation))
        assertNull(accept())
        assertTrue(repo.observeGoalPlans(scope).first().isEmpty())
        assertEquals(1, db.botTaskDao().getAll().size)
    }


    private fun withFixture(body: suspend Fixture.() -> Unit) = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val database = Room.inMemoryDatabaseBuilder(context, MuseDb::class.java)
            .addCallback(object : RoomDatabase.Callback() {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    val useFts5 = MessageFtsRuntime.useFts5
                    db.execSQL(MessageFtsDdl.createSql(useFts5))
                    if (useFts5) MessageFtsDdl.fts5TriggerSqls.forEach(db::execSQL)
                }
            }).build()
        try {
            Fixture(database, context).apply { seed() }.body()
        } finally {
            database.close()
        }
    }

    private class Fixture(val db: MuseDb, context: Context) {
        val scope = BotGoalScope("fixture-bot", "fixture-session", "default", ProcessWriteGate.generation)
        private val sessions = SessionRepository(db.sessionDao(), db.messageDao(), db, context, MessageImageStore(context.cacheDir))
        val repo = repository()
        val sourceText = """
            ```bot-goal-plan
            {"schema":1,"title":"Plan","objective":"Compare sources","scope":"Only synthetic data",
             "steps":["Read the fixture"],"deliverable":"A summary","acceptance":["Cite the fixture"]}
            ```
        """.trimIndent()
        val plan = requireNotNull(BotGoalPlanDraft.read("assistant-plan", sourceText)).plan

        fun repository() = AgentBotRepository(
            taskDao = db.botTaskDao(),
            runDao = db.taskRunDao(),
            stepDao = db.taskStepDao(),
            eventDao = db.botEventDao(),
            approvalDao = db.approvalRequestDao(),
            publicationDao = db.publicationOutboxDao(),
            bindingDao = db.botBindingDao(),
            database = db,
        )

        suspend fun seed() {
            db.assistantDao().upsert(AssistantEntity(scope.botId, "Fixture"))
            db.sessionDao().insert(
                SessionEntity(scope.sessionId, "Fixture", 1, 1, assistantId = scope.botId, isAgentSession = true, inputDraft = "Keep this draft"),
            )
            db.sessionDao().insert(SessionEntity("other", "Other", 1, 1, assistantId = scope.botId, isAgentSession = true))
            db.messageDao().upsert(MessageEntity("plan-request", scope.sessionId, "USER", "Draft a plan", createdAt = 1L, seq = 1))
            repo.appendEvent(scope.botId, scope.sessionId, "", "", BotEventKind.USER_INPUT_RECEIVED, "input:plan-request")
            db.messageDao().upsert(
                MessageEntity(
                    plan.sourceMessageId, scope.sessionId, "ASSISTANT", sourceText, modelId = "fixture",
                    createdAt = 2L, seq = 2L, parentMessageId = "plan-request",
                ),
            )
            db.publicationOutboxDao().upsert(
                PublicationOutboxEntity(
                    id = "fixture-publication", publicationId = "fixture-publication", botId = scope.botId,
                    originSessionId = scope.sessionId, causeEventIds = "plan-request", requestRevision = 1,
                    status = PublicationStatus.COMMITTED, messageId = plan.sourceMessageId,
                ),
            )
        }

        suspend fun closeWithoutRunning(task: BotTaskEntity) {
            checkNotNull(repo.changeGoalPlanControl(scope, task.taskId, null, BotGoalControlCommand.STOP) { true })
            check(repo.settleTaskCancellation(task, scope.generation))
        }

        suspend fun accept(
            proposal: BotGoalPlan = plan,
            owner: BotGoalScope = scope,
            throwDuringReceipt: Boolean = false,
            previousTaskId: String? = null,
            repeatPermissions: suspend (String?, String?) -> Boolean = { _, _ -> true },
            selection: BotGoalTeamSelection? = null,
            config: MultiAgentConfig? = null,
        ): AgentBotRepository.GoalPlanAcceptance<String>? = repo.acceptGoalPlan(
            sessions, owner, proposal, selection, currentConfig = { config }, makeMessage = { "Please execute ${it.plan.title}" },
            scopeCurrent = { owner.isCurrentStorage() },
            previousTaskId = previousTaskId,
            repeatPermissionsCurrent = repeatPermissions,
        ) { identity, _ ->
            val messageId = "receipt:${identity.requestId}"
            db.messageDao().upsert(
                MessageEntity(messageId, identity.sessionId, "ASSISTANT", "Received", createdAt = 4L, parentMessageId = identity.requestId),
            )
            check(!throwDuringReceipt) { "Synthetic failure after writing the receipt" }
            messageId
        }
    }
}

