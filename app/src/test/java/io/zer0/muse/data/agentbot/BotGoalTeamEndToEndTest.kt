package io.zer0.muse.data.agentbot

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.zer0.ai.ChatService
import io.zer0.ai.core.ChatCompletion
import io.zer0.ai.core.ChatRequestMode
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.Model
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.UIMessage
import io.zer0.common.AppJson
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.data.AgentTeam
import io.zer0.muse.data.ChatPreferences
import io.zer0.muse.data.MultiAgentConfig
import io.zer0.muse.data.SecureKeyCipher
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.agentdm.AgentDmRepository
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.session.MessageFtsDdl
import io.zer0.muse.data.session.MessageImageStore
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.tools.AgentConcurrencyLimiter
import io.zer0.muse.tools.BotGoalReviewCheck
import io.zer0.muse.tools.BotGoalReviewDecision
import io.zer0.muse.tools.BotGoalReviewReturn
import io.zer0.muse.tools.BotGoalReviewVerdict
import io.zer0.muse.tools.DelegationContract.TeamWorkflow
import io.zer0.muse.tools.DelegationContract.TeamWorkflowNode
import io.zer0.muse.tools.DelegationPauseManager
import io.zer0.muse.tools.ExplicitDelegationTarget
import io.zer0.muse.tools.SessionPermissionMode
import io.zer0.muse.tools.SkillDelegateAgentImpl
import io.zer0.muse.tools.SubagentRunner
import io.zer0.muse.tools.ToolApprovalPolicy
import io.zer0.muse.tools.ToolConfigStore
import io.zer0.muse.tools.WorkflowJournal
import io.zer0.muse.tools.WorkspaceDocumentTool
import io.zer0.muse.tools.WorkspaceTool
import io.zer0.muse.workspace.WorkspaceManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.Base64
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class BotGoalTeamEndToEndTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private lateinit var context: Context
    private lateinit var db: MuseDb
    private lateinit var repository: AgentBotRepository
    private lateinit var sessions: SessionRepository
    private lateinit var publication: PublicationService
    private lateinit var mailbox: AgentDmRepository
    private lateinit var workspace: WorkspaceManager
    private lateinit var staging: StagedArtifactStore
    private lateinit var historyDir: File
    private lateinit var schedulerJob: Job

    private val team = AgentTeam(
        id = "research-team",
        name = "Research team",
        memberIds = listOf(PRICE, FEATURES, REVIEWER),
        workflow = TeamWorkflow(
            nodes = listOf(
                TeamWorkflowNode(id = "price", assistantId = PRICE, mode = TeamWorkflowNode.Mode.PARALLEL),
                TeamWorkflowNode(id = "features", assistantId = FEATURES, mode = TeamWorkflowNode.Mode.PARALLEL),
            ),
        ),
    )
    private val teamConfig = MultiAgentConfig(teams = listOf(team))
    private val provider = ProviderConfig(
        id = "offline-models",
        displayName = "Offline models",
        models = listOf(PRICE, FEATURES, REVIEWER).map { id -> Model(id, id, providerId = "offline-models") },
        allowMissingApiKey = true,
    )
    private val receiptCount = AtomicInteger()

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, MuseDb::class.java)
            .addCallback(object : RoomDatabase.Callback() {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    db.execSQL(MessageFtsDdl.createSql(useFts5 = false))
                }
            })
            .allowMainThreadQueries()
            .build()
        repository = AgentBotRepository(
            taskDao = db.botTaskDao(),
            runDao = db.taskRunDao(),
            stepDao = db.taskStepDao(),
            eventDao = db.botEventDao(),
            approvalDao = db.approvalRequestDao(),
            publicationDao = db.publicationOutboxDao(),
            bindingDao = db.botBindingDao(),
            database = db,
        )
        sessions = SessionRepository(
            sessionDao = db.sessionDao(),
            messageDao = db.messageDao(),
            database = db,
            context = context,
            messageImageStore = MessageImageStore(temporaryFolder.newFolder("images")),
        )
        publication = PublicationService(db, repository, sessions)
        mailbox = AgentDmRepository(db.agentMessageDao(), db)
        workspace = WorkspaceManager(context)
        staging = StagedArtifactStore(temporaryFolder.newFolder("staging"))
        historyDir = temporaryFolder.newFolder("workflow")
        schedulerJob = SupervisorJob()
    }

    @After
    fun tearDown() {
        runBlocking { schedulerJob.cancelAndJoin() }
        db.close()
    }

    @Test
    fun reviewedReworkPublishesOneVerifiedMarkdownReportInTheOriginalConversation() = runBlocking {
        val fixture = publishedDraft()
        val otherSession = sessions.createAgentSession(OWNER)
        assertNull(accept(fixture.copy(scope = fixture.scope.copy(sessionId = otherSession))))
        assertNull(accept(fixture.copy(plan = fixture.plan.copy(revision = fixture.plan.revision + 1))))

        val (first, second) = coroutineScope {
            List(2) { async(Dispatchers.Default) { requireNotNull(accept(fixture)) } }.awaitAll()
        }
        val task = first.task
        assertEquals(task.taskId, second.task.taskId)
        assertEquals(first.message.id, second.message.id)
        assertEquals(1, receiptCount.get())
        assertEquals(3, db.messageDao().countBySession(fixture.scope.sessionId))
        assertEquals(listOf(task.taskId), db.botTaskDao().observeByScope(OWNER, fixture.scope.sessionId).first().map { it.taskId })
        val accepted = requireNotNull(repository.loadAcceptedGoalPlan(task))
        assertEquals(fixture.plan, accepted.plan)
        assertEquals(REVIEWER, accepted.reviewerId)
        assertEquals(REPORT_PATH, accepted.workspaceMarkdownPath)
        assertEquals(AgentGoalStatus.ACTIVE, db.agentGoalDao().getById(accepted.goalId)?.status)

        val script = ReviewScript(rework = true)
        scheduler(script).tick()
        awaitReview(task, script)
        val run = repository.listRuns(task.taskId).single()
        assertEquals(3, mailbox.getInbox(OWNER).count { it.taskId == task.taskId })
        for ((sender, packet) in script.expectedReplies()) {
            assertEquals(packet.text, mailbox.getTeamReply(packet.attemptId, sender, OWNER))
        }
        assertNull(readReport(task.originSessionId))
        assertNull(publicationEvent(task, run))
        assertTrue(repository.observeGoalPlans(fixture.scope).first().single().steps.none { it.state == BotGoalStepState.VERIFIED })

        val other = requireNotNull(
            AgentConversationFacade(repository).acceptUserInput(OWNER, otherSession, "Separate conversation", sessions = sessions),
        )
        repository.ensureBinding(OWNER, otherSession)
        script.releaseAccept.complete(Unit)
        assertEquals(BotTaskStatus.SUCCEEDED, awaitSettlement(task).status)
        val goal = requireNotNull(db.agentGoalDao().getById(accepted.goalId))
        assertEquals(AgentGoalStatus.ACHIEVED, goal.status)
        assertEquals(100, goal.progress)
        val observed = repository.observeGoalPlans(fixture.scope).first().single()
        assertEquals(run.runId, observed.runId)
        assertEquals(listOf(BotGoalStepState.VERIFIED, BotGoalStepState.VERIFIED), observed.steps.map { it.state })

        val report = requireNotNull(readReport(task.originSessionId))
        val applier = BotResultApplier(repository, staging, BotReviewWorker(), workspaceManager = workspace)
        assertEquals(report, applier.readTaskOutput(task.originSessionId, REPORT_PATH, maxChars = 2_000))
        assertTrue(report.contains(PRICE_REVISED))
        assertTrue(report.contains(FEATURE_REPLY))
        assertFalse(report.contains(PRICE_FIRST))
        val event = requireNotNull(publicationEvent(task, run))
        val decision = requireNotNull(ReviewDecision.decode(event.payloadRef))
        assertEquals(setOf(REPORT_PATH), decision.generatedFileRefs)
        val publisher = AgentBotResultPublisher(context, publication)
        val notificationSettings = mockk<SettingsRepository>()
        every { notificationSettings.notificationPolicyFlow } returns flowOf("never")
        AgentBotBackgroundDriver(context, repository, BotInboxProcessor(repository), publisher, notificationSettings).tick()
        assertTrue(requireNotNull(db.botEventDao().getById(event.eventId)).consumedAt > 0)
        val firstDelivery = sessions.getRecentMessages(task.originSessionId, 20)
            .single { it.role == MessageRole.ASSISTANT && it.parentMessageId == task.requestMessageId }
        assertTrue(firstDelivery.content.contains(REPORT_PATH))
        assertEquals(listOf(other.messageId), sessions.getRecentMessages(otherSession, 20).map { it.id.toString() })

        val reopenedScheduler = scheduler(script)
        reopenedScheduler.reconcileAfterRestart()
        reopenedScheduler.tick()
        assertEquals(AgentBotResultPublisher.Outcome.PUBLISHED, publisher.dispatch(event, OWNER, task.originSessionId))
        val replayedDelivery = sessions.getRecentMessages(task.originSessionId, 20)
            .single { it.role == MessageRole.ASSISTANT && it.parentMessageId == task.requestMessageId }
        assertEquals(firstDelivery.id, replayedDelivery.id)
        assertEquals(report, readReport(task.originSessionId))
        assertEquals(listOf(run.runId), repository.listRuns(task.taskId).map { it.runId })
        assertEquals(mapOf(PRICE to 2, FEATURES to 1, REVIEWER to 2), script.calls.groupingBy { it }.eachCount())
    }

    @Test
    fun revokingReviewerWhileTheModelIsInFlightSuppressesItsOtherwiseValidAcceptance() = runBlocking {
        val fixture = publishedDraft()
        val task = requireNotNull(accept(fixture)).task
        val accepted = requireNotNull(repository.loadAcceptedGoalPlan(task))
        val script = ReviewScript(rework = false)
        scheduler(script).tick()
        awaitReview(task, script)
        val run = repository.listRuns(task.taskId).single()
        assertEquals(2, mailbox.getInbox(OWNER).count { it.taskId == task.taskId })

        val reviewer = requireNotNull(db.assistantDao().getById(REVIEWER))
        db.assistantDao().upsert(reviewer.copy(enabled = false))
        script.releaseAccept.complete(Unit)
        assertEquals(BotTaskStatus.NEEDS_USER, awaitSettlement(task).status)
        assertNull(publicationEvent(task, run))
        assertNull(readReport(task.originSessionId))
        assertEquals(AgentGoalStatus.PAUSED, db.agentGoalDao().getById(accepted.goalId)?.status)
        assertTrue(repository.observeGoalPlans(fixture.scope).first().single().steps.none { it.state == BotGoalStepState.VERIFIED })
        assertEquals(mapOf(PRICE to 1, FEATURES to 1, REVIEWER to 1), script.calls.groupingBy { it }.eachCount())
    }

    @Test
    fun reviewerRejectionDeliversItsReasonAndRemedyOnce() = runBlocking {
        val fixture = publishedDraft()
        val other = sessions.createAgentSession(OWNER)
        val task = requireNotNull(accept(fixture)).task
        val script = ReviewScript(rework = false, rejects = true)
        scheduler(script).tick()
        awaitReview(task, script)
        script.releaseAccept.complete(Unit)
        assertEquals(BotTaskStatus.FAILED, awaitSettlement(task).status)
        val run = repository.listRuns(task.taskId).single()
        assertNull(publicationEvent(task, run))
        assertNull(readReport(task.originSessionId))
        val rejection = requireNotNull(repository.latestTaskEvent(task.taskId, run.runId, BotEventKind.REVIEW_READY))
        val publisher = AgentBotResultPublisher(context, publication)
        val stale = rejection.copy(eventId = "unrelated-review-event")
        assertEquals(AgentBotResultPublisher.Outcome.REFUSED, publisher.dispatch(stale, OWNER, task.originSessionId))
        repeat(2) {
            assertEquals(AgentBotResultPublisher.Outcome.PUBLISHED, publisher.dispatch(rejection, OWNER, task.originSessionId))
        }
        val delivered = sessions.getRecentMessages(task.originSessionId, 20)
            .single { it.role == MessageRole.ASSISTANT && it.parentMessageId == task.requestMessageId }
        assertTrue(delivered.content.contains(REJECTION_REASON))
        assertTrue(delivered.content.contains(REJECTION_REMEDY))
        assertFalse(delivered.content.contains(PRICE_FIRST))
        assertTrue(sessions.getRecentMessages(other, 20).isEmpty())
    }

    @Test
    fun optionalConditionIsRecordedButNeverCountsAsCompletedWork() = runBlocking {
        verifyConditionalGoal(required = false)
    }

    @Test
    fun skippedRequiredStepCannotBeSettledAsSuccessful() = runBlocking {
        verifyConditionalGoal(required = true)
    }

    private suspend fun verifyConditionalGoal(required: Boolean) {
        val configured = checkNotNull(team.workflow).nodes
        val conditional = configured[1].copy(mode = TeamWorkflowNode.Mode.CONDITIONAL, dependsOn = listOf("price"))
        val selected = team.copy(workflow = TeamWorkflow(nodes = listOf(configured[0], conditional)))
        val config = teamConfig.copy(teams = listOf(selected))
        val text = PLAN_TEXT.replace(
            "Include the updated price table and feature observations",
            if (required) "Compare local search" else "Document the subscription tier",
        )
        val fixture = publishedDraft(text)
        val task = requireNotNull(accept(fixture, selected, config)).task
        val script = ReviewScript(rework = false, expectsSkip = true)
        scheduler(script, config).tick()
        awaitReview(task, script)
        script.releaseAccept.complete(Unit)
        assertEquals(if (required) BotTaskStatus.NEEDS_USER else BotTaskStatus.SUCCEEDED, awaitSettlement(task).status)
        val observed = repository.observeGoalPlans(fixture.scope).first().single()
        assertEquals(BotGoalStepState.SKIPPED, observed.steps[1].state)
        assertEquals(0, script.calls.count { it == FEATURES })
        val accepted = requireNotNull(repository.loadAcceptedGoalPlan(task))
        val goal = requireNotNull(db.agentGoalDao().getById(accepted.goalId))
        assertEquals(if (required) 0 else 50, goal.progress)
    }

    private data class DraftFixture(val scope: BotGoalScope, val plan: BotGoalPlan)

    private suspend fun publishedDraft(text: String = PLAN_TEXT): DraftFixture {
        db.assistantDao().insertAll(
            listOf(AssistantEntity(OWNER, "Origin")) + listOf(PRICE, FEATURES, REVIEWER).map { id ->
                AssistantEntity(id, id, modelId = id, providerId = provider.id)
            },
        )
        val sessionId = sessions.createAgentSession(OWNER)
        repository.ensureBinding(OWNER, sessionId)
        val input = requireNotNull(
            AgentConversationFacade(repository).acceptUserInput(OWNER, sessionId, "Propose a comparison plan.", sessions = sessions),
        )
        val published = publication.publish(
            botId = OWNER,
            originSessionId = sessionId,
            causeEventIds = input.messageId,
            requestRevision = input.requestRevision,
            taskRevision = 1,
            items = listOf(PublicationService.Item(PublicationKind.TEXT, text)),
            modelId = "origin-plan-model",
            requireSourceAnchor = true,
        )
        val proposal = requireNotNull(db.messageDao().getById(sessionId, published.messageIds.single()))
        val plan = requireNotNull(BotGoalPlanDraft.read(proposal.id, proposal.content)).plan
        return DraftFixture(BotGoalScope(OWNER, sessionId, "default", ProcessWriteGate.generation), plan)
    }

    private suspend fun accept(
        fixture: DraftFixture,
        selected: AgentTeam = team,
        config: MultiAgentConfig = teamConfig,
    ): AgentBotRepository.GoalPlanAcceptance<Int>? =
        repository.acceptGoalPlan(
            sessions = sessions,
            scope = fixture.scope,
            plan = fixture.plan,
            selection = BotGoalTeamSelection(ExplicitDelegationTarget.team(selected, config, selected.name), REVIEWER),
            currentConfig = { config },
            makeMessage = { draft -> "Execute ${draft.plan.title}\n${draft.workspaceMarkdownPath.orEmpty()}" },
            scopeCurrent = { true },
            writeReceipt = { _, _ -> receiptCount.incrementAndGet() },
        )

    private fun scheduler(script: ReviewScript, config: MultiAgentConfig = teamConfig): BotTaskScheduler {
        val settings = mockk<SettingsRepository>()
        every { settings.multiAgentConfigFlow } returns flowOf(config)
        every { settings.providersFlow } returns flowOf(listOf(provider))
        every { settings.activeProviderIdFlow } returns flowOf(provider.id)
        every { settings.selectedModelIdFlow } returns flowOf(null)
        every { settings.defaultSessionPermissionModeFlow } returns flowOf(SessionPermissionMode.ASK)
        coEvery { settings.getChatPreferences() } returns ChatPreferences()
        val policies = mockk<ToolConfigStore>()
        coEvery { policies.getConfiguredPolicy("delegate_agent") } returns ToolApprovalPolicy.ALWAYS_ALLOW
        coEvery { policies.getConfiguredPolicy(WorkspaceTool.NAME_WRITE) } returns ToolApprovalPolicy.ALWAYS_ALLOW
        coEvery { policies.getConfiguredPolicy(WorkspaceDocumentTool.NAME) } returns ToolApprovalPolicy.ALWAYS_ALLOW
        val chat = mockk<ChatService>()
        coEvery {
            chat.completeText(
                messages = any(),
                model = any(),
                temperature = any(),
                maxTokens = any(),
                tools = isNull(),
                reasoningLevel = any(),
                providerConfig = provider,
                mode = ChatRequestMode.CHAT,
                requireCurrentBinding = true,
                beforeDispatch = any(),
                singleAttempt = true,
            )
        } coAnswers {
            val model = arg<Model>(1)
            val messages = arg<List<UIMessage>>(0)
            val roles = messages.map(UIMessage::role)
            script.modelTrace += "${model.id} entered with roles $roles"
            runCatching {
                arg<suspend () -> Unit>(13).invoke()
                script.modelTrace += "${model.id} authorized for dispatch"
                if (model.id == REVIEWER) {
                    check(roles == listOf(MessageRole.SYSTEM, MessageRole.USER))
                }
                val text = if (messages.first().content.contains("只回答 YES 或 NO")) {
                    "NO"
                } else {
                    script.reply(model.id, messages.last().content)
                }
                script.modelTrace += "${model.id} returned completion"
                ChatCompletion(text, finishReason = "stop")
            }.onFailure { failure ->
                script.modelTrace += "${model.id} stopped with ${failure.javaClass.simpleName}"
            }.getOrThrow()
        }
        val assistants = AssistantRepository(db.assistantDao(), context)
        val delegate = SkillDelegateAgentImpl(
            context = context,
            chatService = chat,
            assistantRepository = assistants,
            multiAgentConfigProvider = { config },
            llmAggregator = null,
            pauseManager = DelegationPauseManager(),
            delegationChainTracker = null,
            agentDmRepository = mailbox,
            deferredResultStore = null,
            subagentThreadStore = null,
            agentConcurrencyLimiter = AgentConcurrencyLimiter(),
            journal = WorkflowJournal(historyDir, LocalTestCipher),
            agentBotRepository = repository,
            settings = settings,
        )
        return BotTaskScheduler(
            repository = repository,
            runner = mockk<SubagentRunner>(),
            scope = CoroutineScope(schedulerJob + Dispatchers.Default),
            dependencies = BotTaskSchedulerDependencies(
                execution = BotTaskSchedulerDependencies.Execution(context = context),
                artifacts = BotTaskSchedulerDependencies.Artifacts(staging = staging, workspaceManager = workspace),
                integrations = BotTaskSchedulerDependencies.Integrations(
                    delegationExecutor = { request -> delegate.delegateAgent(request) },
                    delegationConfig = settings.multiAgentConfigFlow,
                ),
                models = BotTaskSchedulerDependencies.Models(
                    configStore = settings,
                    assistantRepository = assistants,
                    toolConfigStore = policies,
                ),
            ),
        )
    }

    private suspend fun awaitSettlement(task: BotTaskEntity): BotTaskEntity = withTimeout(15_000) {
        db.botTaskDao().observeByScope(task.botId, task.originSessionId).first { tasks ->
            tasks.any { it.taskId == task.taskId && (BotTaskStatus.isTerminal(it.status) || it.status == BotTaskStatus.NEEDS_USER) }
        }.single { it.taskId == task.taskId }
    }

    private suspend fun awaitReview(task: BotTaskEntity, script: ReviewScript) = coroutineScope {
        val earlySettlement = async { awaitSettlement(task) }
        try {
            withTimeout(15_000) {
                select<Unit> {
                    script.acceptEntered.onAwait { }
                    earlySettlement.onAwait { settled ->
                        error("Task reached ${settled.status} before a review acceptance request. ${reviewDiagnostics(task, script)}")
                    }
                }
            }
        } catch (timeout: TimeoutCancellationException) {
            throw IllegalStateException("Timed out before a review acceptance request. ${reviewDiagnostics(task, script)}", timeout)
        } finally {
            earlySettlement.cancelAndJoin()
        }
    }

    private suspend fun reviewDiagnostics(task: BotTaskEntity, script: ReviewScript): String {
        val rootRuns = repository.listRuns(task.taskId)
        val teamRuns = repository.listRunsByParentTask(task.taskId)
        val senders = mailbox.getInbox(task.botId).filter { it.taskId == task.taskId }.map { it.fromAgentId }
        val steps = rootRuns.flatMap { run ->
            db.botEventDao().goalPlanSteps(task.taskId, run.runId).map { event ->
                val record = AppJson.decodeFromString(BotGoalStepRecord.serializer(), event.payloadRef)
                "${record.index}=${record.state}"
            }
        }
        return "Model trace ${script.modelTrace}. Root runs ${rootRuns.map(TaskRunEntity::status)}. " +
            "Team runs ${teamRuns.map(TaskRunEntity::status)}. Member reply senders $senders. Step receipts $steps."
    }

    private suspend fun publicationEvent(task: BotTaskEntity, run: TaskRunEntity) =
        db.botEventDao().latestOfKind(task.taskId, run.runId, BotEventKind.TASK_PUBLICATION_READY)

    private suspend fun readReport(sessionId: String): String? =
        workspace.readGeneratedFile(REPORT_PATH, workspace.sessionMountIds(sessionId))?.decodeToString()

    private data class ModelCandidate(val nodeId: String, val attemptId: String, val text: String)

    private class ReviewScript(
        private val rework: Boolean,
        private val rejects: Boolean = false,
        private val expectsSkip: Boolean = false,
    ) {
        val calls = ConcurrentLinkedQueue<String>()
        val modelTrace = ConcurrentLinkedQueue<String>()
        val acceptEntered = CompletableDeferred<Unit>()
        val releaseAccept = CompletableDeferred<Unit>()
        private val returned = CompletableDeferred<ModelCandidate>()
        private val reviewed = CompletableDeferred<List<ModelCandidate>>()
        private val priceCalls = AtomicInteger()

        suspend fun reply(model: String, prompt: String): String {
            calls += model
            return when (model) {
                PRICE -> if (priceCalls.getAndIncrement() == 0) PRICE_FIRST else PRICE_REVISED
                FEATURES -> FEATURE_REPLY
                REVIEWER -> review(prompt)
                else -> error("Unexpected model $model")
            }
        }

        suspend fun expectedReplies(): List<Pair<String, ModelCandidate>> =
            listOf(PRICE to returned.await()) + reviewed.await().map { row ->
                (if (row.nodeId == "price") PRICE else FEATURES) to row
            }

        private suspend fun review(prompt: String): String {
            val packet = Json.parseToJsonElement(prompt.substringAfterLast("\nEvidence packet:\n")).jsonObject
            val digest = packet.getValue("candidateDigest").jsonPrimitive.content
            val candidates = packet.getValue("candidates").jsonArray.map { element ->
                val row = element.jsonObject
                ModelCandidate(
                    row.getValue("nodeId").jsonPrimitive.content,
                    row.getValue("attemptId").jsonPrimitive.content,
                    row.getValue("text").jsonPrimitive.content,
                )
            }
            val price = candidates.single { it.nodeId == "price" }
            val skipIds = packet.getValue("skipped").jsonArray.map { it.jsonObject.getValue("nodeId").jsonPrimitive.content }
            check(skipIds == if (expectsSkip) listOf("features") else emptyList())
            val decision = if (rework && packet.getValue("reworkAvailable").jsonPrimitive.boolean) {
                check(price.text == PRICE_FIRST)
                check(returned.complete(price))
                BotGoalReviewDecision(
                    verdict = BotGoalReviewVerdict.RETURN_FOR_REWORK,
                    candidateDigest = digest,
                    summary = "The price comparison needs its date.",
                    returns = listOf(BotGoalReviewReturn(price.nodeId, price.attemptId, "Include the comparison date.")),
                )
            } else {
                check(price.text == if (rework) PRICE_REVISED else PRICE_FIRST)
                val checks = packet.getValue("criteria").jsonArray.indices.flatMap { index ->
                    candidates.map { row -> BotGoalReviewCheck(index, row.nodeId, row.attemptId, row.text) }
                }
                val accept = if (rejects) {
                    BotGoalReviewDecision(
                        BotGoalReviewVerdict.REJECT, digest, REJECTION_REASON,
                        checks = listOf(checks.first()), remedy = REJECTION_REMEDY,
                    )
                } else {
                    BotGoalReviewDecision(BotGoalReviewVerdict.ACCEPT, digest, "Evidence verified.", checks = checks)
                }
                check(reviewed.complete(candidates))
                check(acceptEntered.complete(Unit))
                releaseAccept.await()
                accept
            }
            return AppJson.encodeToString(BotGoalReviewDecision.serializer(), decision)
        }
    }

    private object LocalTestCipher : SecureKeyCipher {
        override suspend fun encrypt(plain: String): String = Base64.getEncoder().encodeToString(plain.encodeToByteArray())

        override suspend fun decrypt(stored: String): String = Base64.getDecoder().decode(stored).decodeToString()
    }

    private companion object {
        const val OWNER = "goal-owner"
        const val PRICE = "price-researcher"
        const val FEATURES = "feature-researcher"
        const val REVIEWER = "independent-reviewer"
        const val REPORT_PATH = "research/comparison.md"
        const val PRICE_FIRST = "The initial price table includes the subscription tier."
        const val PRICE_REVISED = "The corrected price table names November 30 as the comparison date."
        const val FEATURE_REPLY = "The feature comparison covers local notes and document search."
        const val REJECTION_REASON = "The report lacks comparison dates."
        const val REJECTION_REMEDY = "Add dated price figures before sending a new plan."

        val PLAN_TEXT = """
            Here is the requested plan.
            ```bot-goal-plan
            {
                "schema": 1,
                "title": "Comparison report",
                "objective": "Compare two fictional apps",
                "scope": "Subscription tiers and local search",
                "steps": ["Compare subscription tiers", "Compare local search"],
                "deliverable": "A reviewed Markdown report",
                "acceptance": ["Include the updated price table and feature observations"],
                "workspaceMarkdownPath": "$REPORT_PATH"
            }
            ```
        """.trimIndent()
    }
}
