package io.zer0.muse.data.agentbot

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.room.withTransaction
import io.zer0.muse.util.withAppLanguage
import okhttp3.RequestBody.Companion.toRequestBody
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.session.MessageEntity
import io.zer0.muse.data.session.MessageFtsDdl
import io.zer0.muse.data.session.MessageImageStore
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.session.SessionRepository
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.knowledge.KnowledgeBaseEntity
import io.zer0.muse.data.knowledge.KnowledgeDocEntity
import io.zer0.muse.data.session.MessageOutboxEntity
import io.zer0.muse.knowledge.retrieval.KnowledgeDocumentSelection
import io.zer0.muse.rag.RagService
import io.zer0.muse.tools.DelegationContract
import io.zer0.muse.tools.ExplicitDelegation
import io.zer0.muse.tools.ExplicitDelegationOrigin
import io.zer0.muse.tools.ExplicitDelegationTarget
import io.zer0.muse.ui.agentbot.AgentBotViewModel
import io.zer0.muse.ui.chat.FirstSendRecoveryPlan
import io.zer0.muse.ui.knowledge.readKnowledgeReaderSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import kotlin.reflect.full.callSuspend
import kotlin.reflect.full.declaredMemberFunctions
import kotlin.reflect.jvm.isAccessible
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class MessageHandoffLedgerTest {
    @get:Rule val temp = TemporaryFolder()
    private lateinit var db: MuseDb
    private lateinit var sessions: SessionRepository
    private lateinit var repo: AgentBotRepository
    private lateinit var scope: BotGoalScope
    private lateinit var source: MessageEntity
    private val bot = "worker-" + UUID.randomUUID()

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        BotLiveFeatures.initialize(context)
        db = Room.inMemoryDatabaseBuilder(context, MuseDb::class.java)
            .addCallback(object : RoomDatabase.Callback() {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    db.execSQL(MessageFtsDdl.createSql(useFts5 = false))
                }
            })
            .allowMainThreadQueries().build()
        sessions = SessionRepository(
            sessionDao = db.sessionDao(), messageDao = db.messageDao(), database = db,
            context = context, messageImageStore = MessageImageStore(temp.newFolder("images")),
        )
        repo = repository()
        runBlocking {
            db.assistantDao().insertAll(listOf(AssistantEntity("author", "Author"), AssistantEntity(bot, "Worker")))
            val original = sessions.createSession("author")
            val target = sessions.createAgentSession(bot)
            repo.ensureBinding(bot, target)
            scope = BotGoalScope(bot, target, "default", ProcessWriteGate.generation)
            source = MessageEntity("old:key", original, "USER", "same text", createdAt = 10, seq = 1, commitSeq = 1)
            db.messageDao().upsert(source)
        }
    }

    @After
    fun tearDown() {
        BotLiveFeatures.setEnabled(bot, false)
        db.close()
    }

    private fun repository() = AgentBotRepository(
        taskDao = db.botTaskDao(),
        runDao = db.taskRunDao(),
        stepDao = db.taskStepDao(),
        eventDao = db.botEventDao(),
        approvalDao = db.approvalRequestDao(),
        publicationDao = db.publicationOutboxDao(),
        bindingDao = db.botBindingDao(),
        database = db,
    )

    private suspend fun submit(origin: MessageHandoffOrigin) = AgentConversationFacade(repo).acceptUserInput(
        botId = bot,
        originSessionId = scope.sessionId,
        text = "same request",
        messageId = origin.requestId,
        sessions = sessions,
        handoff = origin,
        readOnlyReply = true,
        recordConversationFollowUp = false,
    )

    @Test
    fun legacyAliasIsRecomputedEvenWhenAnotherSessionOccupiesTheFirstUuid() = runBlocking {
        val conflict = UUID.nameUUIDFromBytes("saved:0:${source.id}".encodeToByteArray()).toString()
        db.messageDao().upsert(source.copy(id = conflict, sessionId = scope.sessionId))
        val display = sessions.handoffDisplayId(source.id)
        assertNotEquals(conflict, display)
        assertEquals(source, sessions.handoffSource(source.sessionId, display, source.createdAt, scope.generation))
        assertNull(sessions.handoffSource(source.sessionId, conflict, source.createdAt, scope.generation))
        assertNull(sessions.handoffSource(source.sessionId, display, source.createdAt + 1, scope.generation))
        db.messageDao().upsert(source.copy(superseded = true))
        assertNull(sessions.handoffSource(source.sessionId, display, source.createdAt, scope.generation))
    }

    @Test
    fun sameBodyOnTwoSourcesAndAReopenedLedgerDoNotMergeOrReplay() = runBlocking {
        val ledger = checkNotNull(repo.handoffs)
        val second = source.copy(id = "other:key", seq = 2, commitSeq = 2)
        db.messageDao().upsert(second)
        val a = checkNotNull(ledger.capture(scope, source.sessionId, source.id))
        val b = checkNotNull(ledger.capture(scope, source.sessionId, second.id))
        assertNotEquals(a.requestId, b.requestId)
        assertEquals(FirstSendRecoveryPlan.SendFirstMessageOnly(a.requestId, scope.sessionId), ledger.firstSendRecovery(scope, a))
        checkNotNull(submit(a))
        assertNull(submit(a))
        checkNotNull(submit(b))
        repo.pruneEvents(retentionMs = -1)
        val reopened = checkNotNull(repository().handoffs)
        assertEquals(FirstSendRecoveryPlan.Complete, reopened.firstSendRecovery(scope, a))
        assertEquals(a, reopened.verified(scope, a.requestId)?.origin)
        assertEquals(b, reopened.verified(scope, b.requestId)?.origin)
        assertEquals(2, db.messageDao().countBySession(scope.sessionId))
        assertTrue(repo.listTasks(bot).isEmpty())
        assertNull(reopened.verified(scope.copy(botId = "author"), a.requestId))
        db.messageDao().upsert(source.copy(parentGroupId = "other"))
        assertNull(reopened.verified(scope, a.requestId))
        assertEquals(FirstSendRecoveryPlan.VerifyFirst, reopened.firstSendRecovery(scope, a))
        assertEquals(b, reopened.verified(scope, b.requestId)?.origin)
        db.sessionDao().softDelete(source.sessionId, 101)
        assertNull(reopened.verified(scope, b.requestId))
    }

    @Test
    fun onePlanOneTaskWithRunRecheckAndPermissionRevocation() = runBlocking {
        val ledger = checkNotNull(repo.handoffs)
        val origin = checkNotNull(ledger.capture(scope, source.sessionId, source.id))
        val accepted = checkNotNull(submit(origin))
        val draft = """
            ```bot-goal-plan
            {"schema":1,"title":"Plan","objective":"Report","scope":"Local","steps":["Read"],
            "deliverable":"Report","acceptance":["One report"]}
            ```
        """.trimIndent()
        val published = PublicationService(db, repo, sessions).publish(
            botId = bot,
            originSessionId = scope.sessionId,
            causeEventIds = accepted.messageId,
            requestRevision = accepted.requestRevision,
            taskRevision = 0,
            items = listOf(PublicationService.Item(PublicationKind.TEXT, draft)),
            modelId = "fixture",
            requireSourceAnchor = true,
        )
        val proposalId = published.messageIds.single()
        val plan = checkNotNull(BotGoalPlanDraft.read(proposalId, draft)).plan
        var receipts = 0
        suspend fun confirm() = repo.acceptGoalPlan(
            sessions,
            scope,
            plan,
            null,
            currentConfig = { null },
            makeMessage = { "Execute" },
            scopeCurrent = { true },
            writeReceipt = { _, _ -> ++receipts },
        )
        assertNull(confirm())
        BotLiveFeatures.setEnabled(bot, true)
        val task = checkNotNull(confirm()).task
        assertEquals(task.taskId, confirm()?.task?.taskId)
        assertEquals(1, receipts)
        val run = checkNotNull(repo.openRun(task.taskId))
        repo.pruneEvents(retentionMs = -1)
        val fresh = checkNotNull(repository().handoffs)
        val route = checkNotNull(fresh.destination(origin, scope.generation))
        assertEquals(proposalId, route.proposalId)
        assertEquals(task.taskId, route.taskId)
        assertEquals(run.runId, route.runId)
        for (status in listOf(BotTaskStatus.UNKNOWN, BotTaskStatus.CANCELLED)) {
            db.botTaskDao().upsert(task.copy(status = status))
            assertEquals(status, fresh.destination(origin, scope.generation)?.status)
        }
        assertEquals(1, repo.listTasks(bot).size)
        assertEquals(route.taskId, fresh.observe(source.sessionId).first()[source.id]?.single()?.taskId)
        BotLiveFeatures.setEnabled(bot, false)
        assertNull(fresh.destination(origin, scope.generation))
        BotLiveFeatures.setEnabled(bot, true)
        assertNull(repo.loadAcceptedGoalPlan(task))
        assertNull(fresh.destination(origin, scope.generation))
        assertTrue(fresh.observe(source.sessionId).first().isEmpty())
        db.messageDao().upsert(source.copy(superseded = true))
        assertNull(fresh.destination(origin, scope.generation))
        assertFalse(repo.goalPlanSourceState(task) == BotGoalPlanSourceState.VERIFIED)
    }

    @Test
    fun assistantConversationCannotBeUsedAsAnotherAssistantsSource() = runBlocking {
        val privateSession = sessions.createAgentSession("author")
        db.messageDao().upsert(source.copy(id = "private", sessionId = privateSession))
        assertNull(checkNotNull(repo.handoffs).capture(scope, privateSession, "private"))
    }

    private fun scopedRepository(space: suspend () -> String) = AgentBotRepository(
        AgentBotRepositoryDaos(db.botTaskDao(), db.taskRunDao(), db.taskStepDao(), db.botEventDao(),
            db.approvalRequestDao(), db.publicationOutboxDao(), db.botBindingDao()),
        AgentBotRepositoryRuntime(database = db, currentSpaceId = space),
    )

    private fun selection(owner: String) = ExplicitDelegation(
        ExplicitDelegationTarget(DelegationContract.DelegationRequest.TargetType.ASSISTANT, "other", "Worker"),
        "calculate", "A", owner,
    )

    @Test
    fun chatKeepsOutboxOnWrongSpaceAndConsumesExactlyOnceInOriginalSpace() = runBlocking {
        val origin = ExplicitDelegationOrigin("author", source.sessionId, "t", "b", source.id, "A")
        val row = MessageOutboxEntity("queue", source.sessionId, "calculate", userMessageId = source.id,
            assistantMessageId = "next", createdAt = 1)
        db.messageOutboxDao().upsert(row)
        var space = "B"
        val storage = scopedRepository { space }
        suspend fun commit() = storage.acceptExplicitChatDelegation(origin, selection("author"), row.id, scope.generation)
        assertNull(commit())
        assertEquals(row, db.messageOutboxDao().getById(row.id))
        assertTrue(storage.listTasks("author").isEmpty())
        space = "A"
        val task = checkNotNull(commit())
        assertEquals("A", task.executionSpaceId())
        assertNull(commit())
        val accepted = checkNotNull(storage.loadExplicitDelegation(task))
        assertTrue(storage.mayExecuteExplicitDelegation(accepted))
        space = "B"
        assertFalse(storage.mayExecuteExplicitDelegation(accepted))
        assertEquals(1, storage.listTasks("author").size)
    }

    @Test
    fun privateChatRollsBackInputWhenSpaceChangesAfterAdmission() = runBlocking {
        val arrived = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var space = "A"
        var reads = 0
        val storage = scopedRepository {
            val snapshot = space
            if (++reads == 1) { arrived.complete(Unit); release.await() }
            snapshot
        }
        val id = UUID.randomUUID().toString()
        val job = async {
            runCatching {
                AgentConversationFacade(storage).acceptUserInput(bot, scope.sessionId, "calculate", id, sessions,
                    explicitDelegation = selection(bot))
            }.getOrNull()
        }
        withTimeout(5000) { arrived.await() }
        space = "B"
        release.complete(Unit)
        assertNull(job.await())
        assertNull(db.messageDao().getById(scope.sessionId, id))
        assertNull(db.botEventDao().findByDedupeKey("input:$id"))
        assertTrue(storage.listTasks(bot).isEmpty())
        space = "A"
        checkNotNull(AgentConversationFacade(storage).acceptUserInput(bot, scope.sessionId, "calculate", id, sessions,
            explicitDelegation = selection(bot)))
        assertEquals("A", storage.listTasks(bot).single().executionSpaceId())
    }

    private suspend fun withDocument(block: suspend (KnowledgeDocEntity, String, AgentBotViewModel) -> Unit) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val doc = KnowledgeDocEntity("paper", "Notes", content = "PRIVATE!SELECTED!TAIL", fileType = "txt")
        db.knowledgeBaseDao().upsert(KnowledgeBaseEntity(doc.kbId, "Local"))
        db.knowledgeDocDao().upsert(doc)
        val version = checkNotNull(readKnowledgeReaderSource(db, doc.id, context)).version
        val assistants = AssistantRepository(db.assistantDao(), context)
        val rag = mockk<RagService>()
        every { rag.knowledgeDb } returns db
        coEvery { rag.resolveSelectedKnowledge(any(), any()) } coAnswers {
            firstArg<io.zer0.muse.knowledge.retrieval.KnowledgeReadAccess>().narrowTo(listOf(doc.id))
        }
        startKoin { modules(module { single { rag }; single { assistants }; single<Context> { context } }) }
        try {
            val view = AgentBotViewModel(
                repo, AgentConversationFacade(repo), mockk(relaxed = true), mockk(relaxed = true),
                PublicationService(db, repo, sessions), mockk(relaxed = true), mockk(relaxed = true),
                mockk(relaxed = true), sessions, mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true),
                assistantRepository = assistants, knowledgeDocDao = db.knowledgeDocDao(), appContext = context,
            )
            fun set(name: String, value: String) {
                view.javaClass.getDeclaredField(name).apply { isAccessible = true }.set(view, value)
            }
            set("currentBotId", bot)
            set("currentSessionId", scope.sessionId)
            block(doc, version, view)
        } finally {
            stopKoin()
        }
    }

    private suspend fun AgentBotViewModel.expanded(text: String): String? =
        AgentBotViewModel::class.declaredMemberFunctions.single { it.name == "expandGoalPlanQuestionMaterials" }
            .apply { isAccessible = true }.callSuspend(this, text) as? String

    @Test
    fun onlyReaderRangeIsIncludedEvenAlongsideWholeDocumentLabel() = runBlocking {
        withDocument { doc, version, view ->
            val label = KnowledgeDocumentSelection.passageLabel(doc, 8, 16, version)
            val question = checkNotNull(view.expanded(label + KnowledgeDocumentSelection.label(doc)))
            assertTrue(question.contains("SELECTED"))
            assertFalse(question.contains("PRIVATE") || question.contains("TAIL") || question.contains("[kb:"))
            assertTrue(checkNotNull(view.expanded(KnowledgeDocumentSelection.label(doc))).contains(doc.content))
            assertEquals("plain", view.expanded("plain"))
        }
    }

    @Test
    fun invalidReaderRangeOrNewVersionCancelsTheWholeQuestion() = runBlocking {
        withDocument { doc, version, view ->
            val label = KnowledgeDocumentSelection.passageLabel(doc, 8, 16, version)
            assertNull(view.expanded(KnowledgeDocumentSelection.passageLabel(doc, 16, 8, version)))
            assertNull(view.expanded(KnowledgeDocumentSelection.passageLabel(doc, 8, 100, version)))
            assertTrue(checkNotNull(view.expanded(label)).contains("SELECTED"))
            db.knowledgeDocDao().upsert(doc.copy(content = "PRIVATE!REPLACED!TAIL", updatedAt = doc.updatedAt + 1))
            assertNull(view.expanded(label))
        }
    }

    @Test
    fun changedMaterialRemovesEntryAndRejectsItsOldClick() = runBlocking {
        withDocument { doc, version, _ ->
            val label = KnowledgeDocumentSelection.passageLabel(doc, 8, 16, version)
            db.messageDao().upsert(source.copy(content = label))
            val ledger = checkNotNull(repo.handoffs)
            val origin = checkNotNull(ledger.capture(scope, source.sessionId, source.id))
            checkNotNull(submit(origin))
            assertEquals(origin, ledger.observe(source.sessionId).first()[source.id]?.single()?.origin)
            db.knowledgeDocDao().upsert(doc.copy(content = "PRIVATE!REPLACED!TAIL", updatedAt = doc.updatedAt + 1))
            assertNull(ledger.destination(origin, scope.generation))
            assertTrue(ledger.observe(source.sessionId).first().isEmpty())
            assertNull(ledger.capture(scope, source.sessionId, source.id))
        }
    }
    @Test
    fun continuousObservationDropsRevokedAttachmentAndRejectsOldClick() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val workspace = io.zer0.muse.workspace.WorkspaceManager(context)
        val bindings = io.zer0.muse.workspace.WorkspaceSessionBindingStore(context)
        val fixture = temp.newFile("local.txt").apply { writeText("offline") }
        val realPath = "attachments/fixture.txt"
        val controlled = mockk<io.zer0.muse.workspace.WorkspaceManager>()
        coEvery { controlled.sessionMountIds(any()) } coAnswers { workspace.sessionMountIds(firstArg()) }
        coEvery { controlled.resolveExisting(eq(realPath), any()) } coAnswers {
            if (secondArg<Set<String>?>()?.isEmpty() == true) null else fixture.absolutePath
        }
        coEvery { controlled.readBytes(eq(realPath), any()) } coAnswers {
            if (secondArg<Set<String>?>()?.isEmpty() == true) null else fixture.readBytes()
        }
        val payload = io.zer0.muse.data.session.MessageAttachmentPayload(
            listOf(io.zer0.ai.core.AttachmentRef(name = "local.txt", workspacePath = realPath)),
        )
        db.messageDao().upsert(source.copy(attachmentsJson = payload.encode()))
        startKoin { modules(module { single { controlled } }) }
        try {
            val ledger = checkNotNull(repo.handoffs)
            val origin = checkNotNull(ledger.capture(scope, source.sessionId, source.id))
            checkNotNull(submit(origin))
            val updates = kotlinx.coroutines.channels.Channel<Map<String, List<HandoffDestination>>>(8)
            val watcher = async { ledger.observe(source.sessionId).collect { updates.send(it) } }
            try {
                val first = withTimeout(5000) { updates.receive() }
                assertEquals(origin, first[source.id]?.single()?.origin)
                assertTrue(bindings.replaceScope(scope.sessionId, emptySet()))
                assertNull(ledger.destination(origin, scope.generation))
                val removed = kotlinx.coroutines.withTimeoutOrNull(3000) { updates.receive() }
                assertTrue(removed != null && removed.isEmpty())
                assertTrue(bindings.replaceScope(scope.sessionId, null))
                assertEquals(origin, withTimeout(5000) { updates.receive() }[source.id]?.single()?.origin)
                assertTrue(bindings.replaceScope(source.sessionId, emptySet()))
                assertTrue(withTimeout(5000) { updates.receive() }.isEmpty())
            } finally {
                watcher.cancel()
                watcher.join()
            }
        } finally {
            stopKoin()
        }
    }

    private enum class RouteChange { ADDRESS, DISABLED, MODEL, REGRANT, NONE }

    @Test fun planRejectsEditedEndpointAfterQueue() = planDispatch(RouteChange.ADDRESS)
    @Test fun planRejectsDisabledProviderAfterQueue() = planDispatch(RouteChange.DISABLED)
    @Test fun planRejectsNewModelAfterQueue() = planDispatch(RouteChange.MODEL)
    @Test fun planRejectsRegrantedRouteAfterQueue() = planDispatch(RouteChange.REGRANT)
    @Test fun planWithUnchangedRouteStillDispatches() = planDispatch(RouteChange.NONE)

    private fun planDispatch(change: RouteChange) = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val model = io.zer0.ai.core.Model("local", providerId = "fixture")
        val alternative = model.copy(id = "other")
        var provider = io.zer0.ai.core.ProviderConfig(
            "fixture", "Local", models = listOf(model, alternative), apiKey = "synthetic",
        )
        var selected = model
        val store = object : io.zer0.ai.ProviderConfigStore {
            override suspend fun get() = provider
            override suspend fun getPreferredModel() = selected
            override suspend fun getAllProviders() = listOf(provider)
        }
        val chat = io.zer0.ai.ChatService(store)
        val view = AgentBotViewModel(
            repo, AgentConversationFacade(repo), mockk(relaxed = true), mockk(relaxed = true),
            PublicationService(db, repo, sessions), mockk(relaxed = true), mockk(relaxed = true),
            mockk(relaxed = true), sessions, mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true),
            assistantRepository = AssistantRepository(db.assistantDao(), context), configStore = store,
            knowledgeDocDao = db.knowledgeDocDao(), appContext = context, liveChatService = chat,
        )
        val accepted = checkNotNull(AgentConversationFacade(repo).acceptUserInput(
            bot, scope.sessionId, "draft", sessions = sessions, readOnlyReply = true, recordConversationFollowUp = false,
        ))
        val identity = AgentTurnIdentity(bot, scope.sessionId, accepted.messageId, accepted.requestRevision)
        val input = io.zer0.muse.ui.agentbot.BotLiveChatInput(
            io.zer0.muse.ui.agentbot.BotLiveChatScope(bot, scope.sessionId, scope.spaceId, scope.generation),
            "draft", emptyList(), BotLiveIntent(BotLiveIntentKind.CHAT, readOnly = true, planOnly = true),
        )
        for ((name, value) in mapOf("currentBotId" to bot, "currentSessionId" to scope.sessionId, "activeForegroundTurnIdentity" to identity)) {
            view.javaClass.getDeclaredField(name).apply { isAccessible = true }.set(view, value)
        }
        val entered = CompletableDeferred<Unit>()
        val occupied = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var sent = 0
        val local = io.zer0.ai.decorator.RateLimitDecorator(object : io.zer0.ai.core.Provider {
            override val id = "fixture"
            override val displayName = id
            override fun streamChat(request: io.zer0.ai.core.ChatRequest) = kotlinx.coroutines.flow.emptyFlow<io.zer0.ai.core.ChatStreamEvent>()
            override suspend fun completeText(request: io.zer0.ai.core.ChatRequest): io.zer0.ai.core.ChatCompletion {
                if (request.messages.isEmpty()) {
                    occupied.complete(Unit)
                    release.await()
                } else {
                    sent++
                }
                return io.zer0.ai.core.ChatCompletion(text = "")
            }
        }, 0, 1)
        io.mockk.mockkObject(io.zer0.ai.ProviderRegistry)
        try {
            every { io.zer0.ai.ProviderRegistry.create(any()) } answers { entered.complete(Unit); local }
            val hold = async { local.completeText(io.zer0.ai.core.ChatRequest(emptyList(), model)) }
            occupied.await()
            val job = async {
                AgentBotViewModel::class.declaredMemberFunctions.single { it.name == "answerLiveChatQuestion" }
                    .apply { isAccessible = true }.callSuspend(view, identity, input, "draft", emptyList<String>(), 0L, 0L, emptyMap<String, String>())
            }
            try {
                withTimeout(8000) { entered.await() }
                when (change) {
                    RouteChange.ADDRESS -> provider = provider.copy(baseUrl = "https://other.invalid")
                    RouteChange.DISABLED -> provider = provider.copy(enabled = false)
                    RouteChange.MODEL -> selected = alternative
                    RouteChange.REGRANT -> {
                        provider = provider.copy(enabled = false)
                        io.zer0.muse.data.ProviderConfigChangeBus.notifyChanged()
                        provider = provider.copy(enabled = true)
                        io.zer0.muse.data.ProviderConfigChangeBus.notifyChanged()
                    }
                    RouteChange.NONE -> Unit
                }
            } finally {
                release.complete(Unit)
            }
            hold.await()
            job.await()
            assertEquals(if (change == RouteChange.NONE) 1 else 0, sent)
        } finally {
            io.mockk.unmockkObject(io.zer0.ai.ProviderRegistry)
        }
    }
    @Test fun selectedPlanAloneIncludesShortTitleAndProgressWhenAnotherTaskIsActive() =
        statusReply("词典样本比较", "风筝研究", BotGoalPlanSourceState.VERIFIED, "词典样本比较")

    @Test fun singlePlanDoesNotEchoTitle() =
        statusReply("词典样本比较", null, BotGoalPlanSourceState.VERIFIED, null)

    @Test fun sensitivePlanUsesOriginalCandidateNumber() =
        statusReply("检查密码", "风筝研究", BotGoalPlanSourceState.VERIFIED, "#2")

    @Test fun duplicatePlanUsesOriginalCandidateNumber() =
        statusReply("Same", "same", BotGoalPlanSourceState.VERIFIED, "#2")

    @Test fun unavailablePlanDoesNotExposeProgressOrTitle() =
        statusReply("词典样本比较", "风筝研究", BotGoalPlanSourceState.NEEDS_RECHECK, null)

    private fun statusReply(title: String, other: String?, sourceState: BotGoalPlanSourceState, expected: String?) = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>().withAppLanguage("zh")
        val selection = BotTaskEntity("selected", bot, scope.sessionId, "source", goal = "private original request")
        val plan = BotGoalPlanRun(
            BotGoalPlan("goal", 1, title, listOf("a", "b"), "src"), selection, "g", "run",
            BotGoalControlState.RUNNING, listOf("a", "b").mapIndexed { i, name ->
                BotGoalStepProgress(i, name, BotGoalStepState.PENDING, null)
            }, sourceState = sourceState,
        )
        val repository = mockk<AgentBotRepository>(relaxed = true)
        every { repository.observeGoalPlans(scope) } returns kotlinx.coroutines.flow.flowOf(listOf(plan))
        val view = AgentBotViewModel(
            repository, AgentConversationFacade(repo), mockk(relaxed = true), mockk(relaxed = true),
            PublicationService(db, repo, sessions), mockk(relaxed = true), mockk(relaxed = true),
            mockk(relaxed = true), sessions, mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true),
            appContext = context,
        )
        val accepted = checkNotNull(AgentConversationFacade(repo).acceptUserInput(
            bot, scope.sessionId, "private query", sessions = sessions, readOnlyReply = true, recordConversationFollowUp = false,
        ))
        val identity = AgentTurnIdentity(bot, scope.sessionId, accepted.messageId, accepted.requestRevision)
        val rows = if (other == null) emptyList() else {
            val task = selection.copy(taskId = "other", goal = other)
            val binding = BotLiveBinding(task.taskId, bot, scope.sessionId, "other-source", "other-run", 1, scope.spaceId, scope.generation)
            listOf(io.zer0.muse.ui.agentbot.BotLiveRow(task,
                BotLiveState(binding, 1, "fixture", BotLivePhase.RUNNING, 1, 0, 0, 0, 0, null, 0, false, 1, 0, null, 1)))
        }
        val input = io.zer0.muse.ui.agentbot.BotLiveChatInput(
            io.zer0.muse.ui.agentbot.BotLiveChatScope(bot, scope.sessionId, scope.spaceId, scope.generation),
            "private query", rows, BotLiveIntent(BotLiveIntentKind.STATUS, targetTaskId = selection.taskId, readOnly = true),
        )
        for ((name, value) in mapOf("currentBotId" to bot, "currentSessionId" to scope.sessionId, "botActionScreenActive" to true)) {
            view.javaClass.getDeclaredField(name).apply { isAccessible = true }.set(view, value)
        }
        AgentBotViewModel::class.declaredMemberFunctions.single { it.name == "replyWithLiveStatus" }
            .apply { isAccessible = true }.callSuspend(view, identity, input, selection.taskId, false)
        val answer = view.transcript.value.last().text
        assertFalse(answer.contains("private") || other != null && answer.contains(other))
        if (sourceState == BotGoalPlanSourceState.NEEDS_RECHECK) {
            assertFalse(answer.contains("0/2"))
            assertEquals(context.getString(io.zer0.muse.R.string.agent_task_details_unavailable), answer)
        } else assertTrue(answer, answer.contains("0/2"))
        if (expected == "#2") {
            assertTrue(answer, answer.startsWith(context.getString(io.zer0.muse.R.string.bot98_ack_status_number, 2)))
            assertFalse(answer.contains(title))
        } else if (expected != null) {
            assertTrue(answer, answer.startsWith(expected))
        } else assertFalse(answer.contains(title))
    }

    @Test fun roomWriterCanFinishWhileAttachmentSubmissionWaitsForRealPathLock() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val real = io.zer0.muse.workspace.WorkspaceManager(context)
        val path = "handoff-" + UUID.randomUUID() + ".txt"
        real.rootDir.mkdirs()
        real.rootDir.resolve(path).writeText("fixture")
        val locks = checkNotNull(real.javaClass.getDeclaredField("pathLocks").apply { isAccessible = true }
            .get(real) as? io.zer0.muse.workspace.WorkspacePathLock)
        val requested = CompletableDeferred<Unit>()
        var armed = false
        val access = mockk<io.zer0.muse.workspace.WorkspaceManager>()
        coEvery { access.sessionMountIds(any()) } coAnswers { real.sessionMountIds(firstArg()) }
        coEvery { access.readBytes(eq(path), any()) } coAnswers {
            if (armed) requested.complete(Unit)
            real.readBytes(path, secondArg())
        }
        val payload = io.zer0.muse.data.session.MessageAttachmentPayload(
            listOf(io.zer0.ai.core.AttachmentRef(name = "fixture.txt", workspacePath = path)),
        )
        db.messageDao().upsert(source.copy(attachmentsJson = payload.encode()))
        startKoin { modules(module { single { access } }) }
        try {
            val origin = checkNotNull(repo.handoffs?.capture(scope, source.sessionId, source.id))
            val start = CompletableDeferred<Unit>()
            val submission = async(kotlinx.coroutines.Dispatchers.IO) { start.await(); submit(origin) }
            val writer = async(kotlinx.coroutines.Dispatchers.IO) {
                requested.await()
                db.withTransaction { db.messageDao().getById(source.sessionId, source.id) }
            }
            val observed = locks.withLock(io.zer0.muse.workspace.WorkspaceMount.MAIN_ID, path, path) {
                armed = true
                start.complete(Unit)
                withTimeout(5000) { requested.await() }
                kotlinx.coroutines.withTimeoutOrNull(2000) { writer.await() }
            }
            assertTrue(withTimeout(5000) { submission.await() } != null)
            writer.await()
            assertEquals(source.id, observed?.id)
        } finally {
            stopKoin()
        }
    }

    @Test fun changedBindingDuringCommitRollsBackEvenAfterRegrant() = runBlocking {
        val ledger = checkNotNull(repo.handoffs)
        val origin = checkNotNull(ledger.capture(scope, source.sessionId, source.id))
        var changes = 0
        val bindings = io.zer0.muse.workspace.WorkspaceSessionBindingStore(ApplicationProvider.getApplicationContext<Context>())
        val outcome = runCatching {
            AgentConversationFacade(repo).acceptUserInput(
                bot, scope.sessionId, "same request", origin.requestId, sessions,
                handoff = origin, readOnlyReply = true, recordConversationFollowUp = false,
                beforeNativeControl = {
                    if (++changes == 1) {
                        check(bindings.replaceScope(scope.sessionId, emptySet()))
                        check(bindings.replaceScope(scope.sessionId, null))
                    }
                    true
                },
            )
        }
        assertTrue(changes > 0)
        assertNull(outcome.getOrNull())
        assertNull(db.messageDao().getById(scope.sessionId, origin.requestId))
        assertNull(ledger.request(origin.requestId))
    }
    private suspend fun runningPlan(): Pair<BotTaskEntity, TaskRunEntity> {
        val ledger = checkNotNull(repo.handoffs)
        val origin = checkNotNull(ledger.capture(scope, source.sessionId, source.id))
        val accepted = checkNotNull(submit(origin))
        val draft = """
            ```bot-goal-plan
            {"schema":1,"title":"Plan","objective":"Report","scope":"Local","steps":["Read"],
            "deliverable":"Report","acceptance":["One report"]}
            ```
        """.trimIndent()
        val published = PublicationService(db, repo, sessions).publish(
            botId = bot,
            originSessionId = scope.sessionId,
            causeEventIds = accepted.messageId,
            requestRevision = accepted.requestRevision,
            taskRevision = 0,
            items = listOf(PublicationService.Item(PublicationKind.TEXT, draft)),
            modelId = "fixture",
            requireSourceAnchor = true,
        )
        val proposalId = published.messageIds.single()
        val plan = checkNotNull(BotGoalPlanDraft.read(proposalId, draft)).plan
        var receipts = 0
        suspend fun confirm() = repo.acceptGoalPlan(
            sessions,
            scope,
            plan,
            null,
            currentConfig = { null },
            makeMessage = { "Execute" },
            scopeCurrent = { true },
            writeReceipt = { _, _ -> ++receipts },
        )
        assertNull(confirm())
        BotLiveFeatures.setEnabled(bot, true)
        val task = checkNotNull(confirm()).task
        assertEquals(task.taskId, confirm()?.task?.taskId)
        assertEquals(1, receipts)
        val run = checkNotNull(repo.openRun(task.taskId))
        val running = task.copy(status = BotTaskStatus.RUNNING)
        db.botTaskDao().upsert(running)
        assertTrue(repo.mayExecuteGoalPlan(running, run, scope.generation))
        return running to run
    }

    @Test fun persistedStopDuringSlowRouteCheckPreventsSecondWriteWithoutJobCancellation() = runBlocking {
        val (task, run) = runningPlan()
        val controller = io.zer0.muse.tools.BotGoalDispatchGate(
            awaitPermit = { false },
            mayDispatch = { repo.mayExecuteGoalPlan(task, run, scope.generation) },
        )
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var checks = 0
        var admissions = 0
        val gate = io.zer0.ai.decorator.CheckedDispatch(
            admit = { controller.checkBeforeDispatch(); admissions++ },
            beforeWrite = { controller.checkBeforeWrite() },
        ) {
            if (++checks == 3) {
                entered.complete(Unit)
                release.await()
            }
        }
        val model = io.zer0.ai.core.Model("local", providerId = "local")
        val config = io.zer0.ai.core.ProviderConfig("local", "Local", models = listOf(model), apiKey = "synthetic")
        val chat = io.zer0.ai.ChatService(object : io.zer0.ai.ProviderConfigStore {
            override suspend fun get() = config
            override suspend fun getAllProviders() = listOf(config)
        })
        val bytes = okio.Buffer()
        var denied = false
        val transport = object : io.zer0.ai.core.ProviderHttpSupport(config) {
            override val id = "local"
            override val displayName = id
            override fun streamChat(request: io.zer0.ai.core.ChatRequest) = kotlinx.coroutines.flow.emptyFlow<io.zer0.ai.core.ChatStreamEvent>()
            override suspend fun completeText(request: io.zer0.ai.core.ChatRequest): io.zer0.ai.core.ChatCompletion {
                val body = generationBody(request, "safe".toRequestBody())
                body.writeTo(bytes)
                denied = runCatching { body.writeTo(bytes) }.exceptionOrNull() is IllegalStateException
                return io.zer0.ai.core.ChatCompletion(text = "complete")
            }
        }
        io.mockk.mockkObject(io.zer0.ai.ProviderRegistry)
        try {
            every { io.zer0.ai.ProviderRegistry.create(any()) } returns transport
            val job = async {
                controller.run(io.zer0.muse.tools.AgentConcurrencyLimiter()) {
                    chat.completeText(listOf(io.zer0.ai.core.UIMessage(role = io.zer0.ai.core.MessageRole.USER, content = "fixture")),
                        model, mode = io.zer0.ai.core.ChatRequestMode.CHAT, beforeDispatch = gate, singleAttempt = true)
                }
            }
            try {
                withTimeout(5000) { entered.await() }
                checkNotNull(repo.changeGoalPlanControl(scope, task.taskId, run.runId, BotGoalControlCommand.STOP) { true })
                assertFalse(repo.mayExecuteGoalPlan(task, run, scope.generation))
                assertTrue(job.isActive)
            } finally {
                release.complete(Unit)
            }
            assertEquals("complete", job.await()?.text)
            assertEquals(1, admissions)
            assertEquals("safe", bytes.readUtf8())
            assertTrue(denied)
        } finally {
            io.mockk.unmockkObject(io.zer0.ai.ProviderRegistry)
        }
    }
}
