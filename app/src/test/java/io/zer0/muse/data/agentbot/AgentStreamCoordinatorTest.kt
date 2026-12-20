package io.zer0.muse.data.agentbot

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.zer0.ai.ChatService
import io.zer0.ai.ProviderConfigStore
import io.zer0.ai.core.ChatStreamEvent
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.Model
import io.zer0.ai.core.ModelAbility
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.ProviderType
import io.zer0.ai.core.RagCitation
import io.zer0.ai.core.ReasoningLevel
import io.zer0.ai.core.UIMessage
import io.zer0.common.ProcessWriteGate
import io.zer0.memory.runtime.ConversationMemoryAuthorization
import io.zer0.muse.automation.core.beforeDeviceAutomationAction
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.knowledge.domain.KnowledgeScope
import io.zer0.muse.rag.RagService
import io.zer0.muse.tools.ToolApprovalPolicy
import io.zer0.muse.tools.ToolConfigStore
import io.zer0.muse.tools.ToolOutcome
import io.zer0.muse.tools.ToolRegistry
import io.zer0.muse.tools.ToolRiskLevel
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class AgentStreamCoordinatorTest {

    private lateinit var db: MuseDb
    private lateinit var repo: AgentBotRepository
    private lateinit var sessions: SessionRepository
    private lateinit var publication: PublicationService
    private val savedCipher = io.zer0.muse.chat.PendingToolCallStore.persistenceCipher
    private var savedDirectory: java.io.File? = null

    @get:org.junit.Rule
    val actionFiles = org.junit.rules.TemporaryFolder()

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        db = Room.inMemoryDatabaseBuilder(context, MuseDb::class.java)
            // messages_fts 是裸 SQL 建的虚拟表，不在 Room 实体里；不建它的话
            // appendMessage 在事务内同步 FTS 时抛 SQLITE_ERROR，整笔写入被回滚 ——
            // 消息"写成功"却查不到，看起来像会话持久化坏了。
            .addCallback(
                object : androidx.room.RoomDatabase.Callback() {
                    override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                        db.execSQL(io.zer0.muse.data.session.MessageFtsDdl.createSql(useFts5 = false))
                    }
                },
            )
            .allowMainThreadQueries()
            .build()
        repo = AgentBotRepository(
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
            messageImageStore = io.zer0.muse.data.session.MessageImageStore(
                java.io.File(context.cacheDir, "muse_images_stream_test"),
            ),
        )
        publication = PublicationService(db = db, repository = repo, sessionRepository = sessions)
        savedDirectory = io.zer0.muse.chat.PendingToolCallStore.swapStorageDirectory(actionFiles.root)
        io.zer0.muse.chat.PendingToolCallStore.persistenceCipher = object : io.zer0.muse.data.SecureKeyCipher {
            override suspend fun encrypt(plain: String) = "fake:" + plain.reversed()

            override suspend fun decrypt(stored: String) = stored.removePrefix("fake:").reversed()
        }
    }

    @After
    fun tearDown() {
        io.zer0.muse.chat.PendingToolCallStore.persistenceCipher = savedCipher
        io.zer0.muse.chat.PendingToolCallStore.swapStorageDirectory(savedDirectory)
        db.close()
    }

    @Test
    fun `unsent outbox returns to original session without overwriting another draft`() = runBlocking {
        val original = sessions.createAgentSession("bot-1")
        val other = sessions.createAgentSession("bot-2")
        val row = io.zer0.muse.data.session.MessageOutboxEntity("failed", original, "draft", "[]", "user", "assistant", 1L)
        sessions.insertOutbox(row)
        sessions.saveInputDraft(other, "other conversation")
        sessions.saveInputDraft(original, "new text")
        assertFalse(sessions.returnOutboxToDraft(original, row.id, row.userMessageId, { "recovered" }, emptyList()))
        assertEquals(listOf(row), sessions.getPendingOutbox(original))

        val images = listOf(java.util.Base64.getEncoder().encodeToString(ByteArray(2_048) { 5 }))
        val differentImages = listOf(java.util.Base64.getEncoder().encodeToString(ByteArray(2_048) { 7 }))
        val buildDraft: (List<String>) -> String = { refs ->
            io.zer0.muse.ui.chat.ChatInputDraft(text = "recovered", imageRefs = refs).encode()
        }
        sessions.saveComposerDraft(original, differentImages, buildDraft)
        assertFalse(sessions.returnOutboxToDraft(original, row.id, row.userMessageId, buildDraft, images))
        val newer = io.zer0.muse.ui.chat.ChatInputDraft.decode(sessions.loadInputDraft(original))
        assertEquals(differentImages, sessions.readDraftImages(newer.imageRefs))
        assertEquals(listOf(row), sessions.getPendingOutbox(original))

        sessions.saveInputDraft(original, "")
        assertTrue(sessions.returnOutboxToDraft(original, row.id, row.userMessageId, buildDraft, images))
        val draft = io.zer0.muse.ui.chat.ChatInputDraft.decode(sessions.loadInputDraft(original))
        assertEquals("recovered", draft.text)
        assertEquals(images, sessions.readDraftImages(draft.imageRefs))
        assertEquals("other conversation", sessions.loadInputDraft(other))
        assertTrue(sessions.getPendingOutbox(original).isEmpty())
    }

    @Test
    fun `restored composer retains large ordered drafts and accepts additional images`() = runBlocking {
        val session = sessions.createAgentSession("bot-1")
        val images = (24 downTo 1).map { index ->
            java.util.Base64.getEncoder().encodeToString(ByteArray(2_048) { index.toByte() })
        }
        sessions.saveComposerDraft(session, images) { refs ->
            io.zer0.muse.ui.chat.ChatInputDraft(text = "draft", imageRefs = refs).encode()
        }
        val draft = io.zer0.muse.ui.chat.ChatInputDraft.decode(sessions.loadInputDraft(session))
        val ui = AgentBotUiState()
        ui.replacePendingImages(sessions.readDraftImages(draft.imageRefs))
        val appended = java.util.Base64.getEncoder().encodeToString(ByteArray(2_048) { 25 })
        assertTrue(ui.addPendingImage(appended))
        assertEquals(images + appended, ui.composer.value.pendingImages)
    }

    @Test
    fun `foreground checkpoint restores partial reply once after interruption`() = runBlocking {
        val sessionId = sessions.createAgentSession("bot-1")
        val identity = AgentTurnIdentity("bot-1", sessionId, "interrupt-request", 1L)
        val coordinator = AgentStreamCoordinator(
            streamingClient = { _, _, _, _, _ ->
                kotlinx.coroutines.flow.flow {
                    emit(ChatStreamEvent.ContentDelta("已经收到一部分结果"))
                    throw kotlinx.coroutines.CancellationException("interrupted")
                }
            },
            publication = publication,
            governor = BotResourceGovernor(),
            dependencies = AgentStreamCoordinatorDependencies(checkpointRepository = sessions),
        )
        val outcome = runCatching {
            coordinator.runStreamingTurn(
                identity = identity,
                systemPrompt = "",
                history = emptyList(),
                userText = "继续",
                currentRequestRevision = { 1L },
            )
        }
        assertTrue(outcome.exceptionOrNull() is kotlinx.coroutines.CancellationException)
        assertEquals(1, db.generationCheckpointDao().getBySession(sessionId).size)
        repeat(2) { sessions.recoverInterruptedGenerations() }
        assertEquals(1, sessions.getAllMessagesForWarmup(sessionId).count { "已经收到一部分结果" in it.content })
    }

    @Test
    fun checkpointExcludesSensitiveResultsAndKeepsOrdinaryReceipts() = runBlocking {
        val session = sessions.createAgentSession("bot-1")
        val checkpoint = AgentTurnCheckpoint(sessions, AgentTurnIdentity("bot-1", session, "synthetic", 1L))
        check(checkpoint.settle("draft", "first", "verified local result", "calculator"))
        check(checkpoint.settle("draft", "second", "OTP: 148237 REVIEW_MARK", "mcp_demo__action"))
        val snapshot = db.generationCheckpointDao().getBySession(session).single()
        check("verified local result" in snapshot.toolResultsJson)
        check("REVIEW_MARK" !in snapshot.toolResultsJson && "148237" !in snapshot.toolResultsJson)
        repeat(2) { sessions.recoverInterruptedGenerations() }
        check(sessions.getAllMessagesForWarmup(session).none { "REVIEW_MARK" in it.content || "148237" in it.content })
    }

    private fun firstMemoryRound(
        input: String,
        forced: String?,
        tools: List<io.zer0.ai.core.ToolDefinition>,
        decision: String,
    ): Flow<ChatStreamEvent> {
        val selected = forced ?: checkNotNull(io.zer0.muse.tools.MemoryActions.preferred(input))
        if (forced == null) check(tools.any { it.name == selected }) { selected }
        if (decision == "unsupported") check(tools.none { it.name in io.zer0.muse.tools.MemoryActions.all })
        val args = if (selected == "save_memory") """{"content":"用户不吃花生"}""" else "{}"
        return flowOf(
            ChatStreamEvent.ToolCallDelta(index = 0, id = "same", name = selected, argumentsDelta = args),
            ChatStreamEvent.Done("tool_calls"),
        )
    }

    @Test
    fun naturalMemoryTurnsRequireOneCurrentApprovalAndReturnTheHostReceipt() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<android.content.Context>()
        val owner = AssistantEntity(id = "default", name = "Fixture", useGlobalMemory = true)
        db.assistantDao().insertIgnore(owner)
        // AssistantToolPolicyStore verifies the owner against the application database.
        MuseDb.get(app).assistantDao().insertIgnore(owner)
        val provider = io.zer0.memory.fact.FactDbProvider(app)
        val cases = io.zer0.memory.runtime.DefaultMemoryUseCases(
            provider::getFactStore,
            io.zer0.memory.pin.PinnedMemoryStore(java.io.File(app.cacheDir, "test-pins")),
        )
        val registry = ToolRegistry(app)
        val config = ToolConfigStore(app)
        val settings = io.zer0.muse.data.SettingsRepository(app, mockk(relaxed = true))
        io.zer0.muse.tools.AgentToolsRegistrar(
            registry, mockk(), cases, settings, mockk(), app, mockk(), mockk(), mockk(), this, mockk(), assistantRepository = mockk(),
        )
        val session = sessions.createAgentSession(owner.id)
        val requests = mutableSetOf<String>()
        var revision = 0L
        suspend fun turn(text: String, decision: String, expected: Int, forced: String? = null): String {
            revision++
            var toolResult = ""
            var approvals = 0
            var current = true
            var sequence = revision
            var round = 0
            val coordinator = AgentStreamCoordinator(
                streamingClient = { messages, tools, _, _, _ ->
                    if (round++ == 0) {
                        val input = messages.last { it.role == MessageRole.USER }.content
                        if (decision == "autoMissing") sequence = 0L
                        firstMemoryRound(input, forced, tools, decision)
                    } else {
                        toolResult = messages.last { it.role == MessageRole.TOOL }.content
                        flowOf(ChatStreamEvent.ContentDelta("已保存"), ChatStreamEvent.Done("stop"))
                    }
                },
                publication = publication,
                governor = BotResourceGovernor(),
                dependencies = AgentStreamCoordinatorDependencies(
                    toolRegistry = registry,
                    toolConfigStore = config,
                    settings = settings,
                    agentBotRepository = repo,
                    foregroundMcpApprovalTimeoutMs = if (decision == "expire") 100 else 5_000,
                ),
            )
            val outcome = coordinator.runStreamingTurn(
                identity = AgentTurnIdentity(owner.id, session, "user$revision", revision),
                systemPrompt = "", history = emptyList(), userText = text, assistant = owner,
                currentRequestRevision = { sequence }, foregroundCurrent = { current }, memorySpaceId = "work",
                model = if (decision == "unsupported") Model(id = "text-only", providerId = "fixture") else null,
                memoryAuthorization = ConversationMemoryAuthorization.capture(
                    if (decision == "wrongOwner") "other" else owner.id,
                    if (decision == "wrongSession") "other" else session,
                ),
                memorySourcesCurrent = provider.captureMemorySources(owner.id, "work", true),
                onMcpApproval = { request ->
                    approvals++
                    check(requests.add(request.requestId) && request.requireFreshApproval && request.serverId == null)
                    when (decision) {
                        "expire" -> kotlinx.coroutines.awaitCancellation()
                        "revoke" -> ConversationMemoryAuthorization.changeSession(session) { true }
                        "away" -> {
                            current = false
                            true
                        }
                        "missing" -> {
                            sequence = 0L
                            true
                        }
                        "newer" -> {
                            sequence++
                            true
                        }
                        "allow" -> true
                        else -> false
                    }
                },
            )
            assertEquals("Approval count for synthetic turn $revision", expected, approvals)
            if (!toolResult.startsWith("Saved")) assertFalse(outcome.text.contains("已保存"))
            return toolResult
        }

        try {
            val save = "记住我不吃花生"
            check("Error:" in turn(save, "unsupported", 0, "save_memory"))
            check("Error:" in turn("你记得我什么", "wrongOwner", 0))
            check("Error:" in turn("你记得我什么", "wrongSession", 0))
            check("拒绝" in turn(save, "deny", 1))
            check("超时" in turn(save, "expire", 1))
            check("Error:" in turn(save, "revoke", 1))
            for (loss in listOf("away", "missing", "newer")) {
                turn(save, loss, 1)
                provider.release(owner.id)
                check(provider.getFactStore(owner.id).getByScopeAndSpace("main", "work").isEmpty())
            }
            check("Error:" in turn("只列不改", "allow", 0, "save_memory"))
            check(provider.getFactStore(owner.id).getByScopeAndSpace("main", "work").isEmpty())
            config.setPolicy("save_memory", ToolApprovalPolicy.ALWAYS_ALLOW)
            check("Error:" in turn(save, "autoMissing", 0))
            provider.release(owner.id)
            check(provider.getFactStore(owner.id).getByScopeAndSpace("main", "work").isEmpty())
            config.setPolicy("save_memory", null)
            check("Saved" in turn(save, "allow", 1))
            check("用户不吃花生" in turn("你记得我什么", "allow", 0))
            check("count=0" in turn("列重复项先别删", "allow", 0))
            config.setPolicy("save_memory", ToolApprovalPolicy.ALWAYS_ALLOW)
            check("Saved" in turn(save, "allow", 0))
            config.setPolicy("save_memory", ToolApprovalPolicy.ALWAYS_DENY)
            check("Error:" in turn(save, "allow", 0, "save_memory"))
            settings.setDefaultSessionPermissionMode(io.zer0.muse.tools.SessionPermissionMode.STRICT)
            check("用户不吃花生" in turn("你记得我什么", "allow", 1))
            provider.release(owner.id)
            check(provider.getFactStore(owner.id).getByScopeAndSpace("main", "work").single().fact == "用户不吃花生")
        } finally {
            provider.releaseAll()
        }
    }

    @Test
    fun `plain streaming text publishes without requiring bot_say tool`() = runBlocking {
        val sessionId = sessions.createAgentSession("bot-1")
        val drafts = mutableListOf<String>()
        val coordinator = AgentStreamCoordinator(
            streamingClient = { _, _, _, _, _ ->
                flowOf(
                    ChatStreamEvent.ReasoningDelta("先想一下"),
                    ChatStreamEvent.ContentDelta("你好，"),
                    ChatStreamEvent.ContentDelta("马上帮你处理"),
                    ChatStreamEvent.Done("stop"),
                )
            },
            publication = publication,
            governor = BotResourceGovernor(),
        )
        val identity = AgentTurnIdentity(
            assistantId = "bot-1",
            sessionId = sessionId,
            requestId = "msg-u1",
            requestRevision = 1L,
        )
        val outcome = coordinator.runStreamingTurn(
            identity = identity,
            systemPrompt = "test",
            history = emptyList(),
            userText = "你好",
            currentRequestRevision = { 1L },
            onDraft = { drafts += it.text },
        )

        assertFalse(outcome.requestSuperseded)
        assertEquals("你好，马上帮你处理", outcome.text)
        assertEquals("先想一下", outcome.reasoning)
        assertTrue(outcome.publishedMessageId.isNotBlank())
        assertTrue(drafts.contains("你好，"))
        assertTrue(drafts.last() == "你好，马上帮你处理")
    }

    @Test
    fun `foreground action waits without a checkpoint and submits once without other tools`() = runBlocking {
        val question = "Ask me for a city."
        val identity = replyIdentity(question)
        repo.ensureBinding(identity.assistantId, identity.sessionId)
        db.botEventDao().upsert(
            BotEventEntity(
                eventId = "initial", botId = identity.assistantId, originSessionId = identity.sessionId,
                kind = BotEventKind.USER_INPUT_RECEIVED, sequence = identity.requestRevision, dedupeKey = "input:" + identity.requestId,
            ),
        )
        suspend fun storedNote() = io.zer0.muse.data.session.TaskNotes(db).observe(
            identity.sessionId, identity.assistantId, "default", true, io.zer0.common.ProcessWriteGate.generation,
        ).first()[identity.requestId]
        val gate = BotActionGate()
        val provider = ProviderConfig(id = "fixture-provider", displayName = "Fixture")
        val model = Model(id = "fixture-model", providerId = provider.id)
        var initialCalls = 0
        var answerCalls = 0
        val stream = AgentStreamCoordinator.StreamingClient { messages, tools, _, _, _ ->
            initialCalls++
            assertTrue(tools.any { it.name == AgentForegroundUserAction.NAME })
            assertTrue(messages.any { "给我一个示例注册表单" in it.content })
            flowOf(
                ChatStreamEvent.ContentDelta("I need a detail."),
                ChatStreamEvent.ToolCallDelta(
                    0,
                    "ask-city",
                    AgentForegroundUserAction.NAME,
                    """{"kind":"form","fields":[{"field":"city","required":true}]}""",
                ),
                ChatStreamEvent.ToolCallDelta(
                    1,
                    "unapproved",
                    AgentStreamCoordinator.TOOL_LAUNCH_MISSION,
                    """{"goal":"Unrelated side effect"}""",
                ),
                ChatStreamEvent.Done("tool_calls"),
            )
        }
        val coordinator = AgentStreamCoordinator(
            streamingClient = answerClient(stream) { messages, _, _, sessionId ->
                answerCalls++
                assertEquals(identity.sessionId, sessionId)
                assertEquals(listOf(AgentForegroundUserAction.NAME), messages.flatMap { it.toolCalls.orEmpty() }.map { it.name })
                val receipt = messages.single { it.role == MessageRole.TOOL }
                assertEquals("ask-city", receipt.toolCallId)
                assertTrue("Exampletown" in receipt.content)
                flowOf(ChatStreamEvent.ContentDelta("I have enough information."), ChatStreamEvent.Done("stop"))
            },
            publication = publication,
            governor = BotResourceGovernor(),
            dependencies = AgentStreamCoordinatorDependencies(checkpointRepository = sessions),
        )
        val turn = async {
            coordinator.runStreamingTurn(
                identity, "", emptyList(), question, providerConfig = provider, model = model,
                currentRequestRevision = { identity.requestRevision },
                userActionGate = gate, userActionCurrent = { true },
            )
        }
        val pending = withTimeout(10_000) { gate.pending.filterNotNull().first() }
        assertEquals(identity.requestId, pending.questionId)
        assertEquals(listOf(BotActionSpec(BotActionField.CITY, true)), pending.fields)
        assertTrue(db.generationCheckpointDao().getBySession(identity.sessionId).isEmpty())
        assertEquals(0, answerCalls)
        repeat(2) {
            val saved = requireNotNull(storedNote())
            assertEquals(io.zer0.muse.data.session.ActionResult.WAITING, saved.result)
            assertEquals(pending.id, saved.action)
            assertTrue(gate.pending.value === pending)
            assertEquals(1, initialCalls)
            assertEquals(0, answerCalls)
        }
        val answer = BotActionAnswer(true, mapOf(BotActionField.CITY to "Exampletown"))
        assertTrue(gate.resolve(pending.id, answer))
        val outcome = turn.await()
        assertTrue(outcome.userActionHandled)
        assertNull(outcome.replyFailure)
        assertTrue(outcome.dispatches.isEmpty())
        assertEquals("I have enough information.", outcome.text)
        assertEquals(1, initialCalls)
        assertEquals(1, answerCalls)
        assertFalse(gate.resolve(pending.id, answer))
        val finalNote = requireNotNull(storedNote())
        assertTrue(finalNote.published)
        assertEquals(io.zer0.muse.data.session.ActionResult.CONFIRMED, finalNote.result)
        val metadata = db.messageDao().getById(identity.sessionId, identity.requestId)?.reasoningReceiptJson.orEmpty()
        assertFalse(metadata.contains("Exampletown"))
        assertTrue(db.generationCheckpointDao().getBySession(identity.sessionId).isEmpty())
        assertTrue(sessions.getRecentMessages(identity.sessionId, 10).none { "Exampletown" in it.content })
    }

    @Test
    fun `action name is reserved when no foreground action surface is supplied`() = runBlocking {
        val question = "Can I see an example?"
        val identity = replyIdentity(question)
        val coordinator = AgentStreamCoordinator(
            streamingClient = { _, tools, _, _, _ ->
                assertFalse(tools.any { it.name == AgentForegroundUserAction.NAME })
                flowOf(
                    ChatStreamEvent.ToolCallDelta(0, "unavailable", AgentForegroundUserAction.NAME, """{"kind":"demo"}"""),
                    ChatStreamEvent.ContentDelta("Here's a textual example."),
                    ChatStreamEvent.Done("stop"),
                )
            },
            publication = publication,
            governor = BotResourceGovernor(),
        )
        val outcome = coordinator.runStreamingTurn(
            identity,
            "",
            emptyList(),
            question,
            currentRequestRevision = { identity.requestRevision },
        )
        assertFalse(outcome.userActionHandled)
        assertEquals("Here's a textual example.", outcome.text)
    }

    @Test
    fun `ordinary question after a reaction gets one answer with no tool or reasoning replay`() = runBlocking {
        val question = "Which season comes after winter?"
        val identity = replyIdentity(question)
        val provider = ProviderConfig(id = "fixture-provider", displayName = "Fixture")
        val model = Model(id = "fixture-model", providerId = provider.id)
        var requests = 0
        var answerRequests = 0
        val regular = AgentStreamCoordinator.StreamingClient { _, _, _, _, _ ->
            requests++
            flowOf(
                ChatStreamEvent.ReasoningDelta("private step", signature = "fake-signature", encryptedContent = "fake-encryption"),
                reactionDelta(),
                ChatStreamEvent.Done("tool_calls"),
            )
        }
        val coordinator = AgentStreamCoordinator(
            streamingClient = answerClient(regular) { messages, retryProvider, retryModel, sessionId ->
                answerRequests++
                assertEquals(provider.id, retryProvider.id)
                assertEquals(model.id, retryModel.id)
                assertEquals(identity.sessionId, sessionId)
                assertEquals(question, messages.last().content)
                assertTrue(messages.none { it.reasoning != null || it.thinkingSignature != null || it.thinkingEncryptedContent != null })
                assertTrue(messages.none { it.role == MessageRole.TOOL || it.toolCalls != null })
                assertTrue(messages.none { "private" in it.content })
                flowOf(ChatStreamEvent.ContentDelta("Spring."), ChatStreamEvent.Done("stop"))
            },
            publication = publication,
            governor = BotResourceGovernor(),
        )
        val outcome = coordinator.runStreamingTurn(
            identity,
            "Answer questions.",
            listOf(UIMessage(role = MessageRole.ASSISTANT, content = "The seasons.", reasoning = "private history")),
            question,
            providerConfig = provider,
            model = model,
            currentRequestRevision = { identity.requestRevision },
        )
        assertEquals(1, requests)
        assertEquals(1, answerRequests)
        assertEquals(1, outcome.reactions.size)
        assertTrue(outcome.dispatches.isEmpty())
        assertEquals("Spring.", outcome.text)
        assertNull(outcome.replyFailure)
        val reply = sessions.getRecentMessages(identity.sessionId, 10).single { it.role == MessageRole.ASSISTANT }
        assertEquals(identity.requestId, reply.parentMessageId)
        assertEquals("Spring.", reply.content)
    }

    @Test
    fun `production answer request disables tools and does not retry a loopback 429`() = runBlocking {
        val question = "How many sides does a square have?"
        val identity = replyIdentity(question)
        MockWebServer().use { server ->
            server.start(java.net.InetAddress.getByName("127.0.0.1"), 0)
            val providerId = "fixture-agent-loopback"
            val model = Model(id = "fixture-model", providerId = providerId, abilities = setOf(ModelAbility.TOOL))
            val provider = ProviderConfig(
                id = providerId,
                displayName = "Fixture",
                type = ProviderType.OPENAI,
                baseUrl = server.url("/v1").toString(),
                allowMissingApiKey = true,
                models = listOf(model),
            )
            val frames = listOf(
                """{"choices":[{"delta":{"reasoning_content":"local draft"}}]}""",
                """{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"local-reaction","type":"function","function":{"name":"react_message","arguments":"{\"emoji\":\"👍\"}"}}]}}]}""",
                """{"choices":[{"delta":{},"finish_reason":"tool_calls"}]}""",
                "[DONE]",
            )
            server.enqueue(
                MockResponse().setHeader("Content-Type", "text/event-stream").setBody(frames.joinToString("") { "data: $it\n\n" }),
            )
            server.enqueue(MockResponse().setResponseCode(429).setHeader("Retry-After", "1"))
            val chat = ChatService(object : ProviderConfigStore {
                override suspend fun get() = provider
                override suspend fun getAllProviders() = listOf(provider)
            })
            val coordinator = AgentStreamCoordinator(AgentStreamCoordinator.fromChatService(chat), publication, BotResourceGovernor())
            val outcome = withTimeout(8_000L) {
                coordinator.runStreamingTurn(
                    identity,
                    "",
                    emptyList(),
                    question,
                    providerConfig = provider,
                    model = model,
                    currentRequestRevision = { identity.requestRevision },
                )
            }
            assertEquals(AgentReplyFailure.RATE_LIMITED, outcome.replyFailure)
            assertEquals(2, server.requestCount)
            val requestBodies = List(2) {
                io.zer0.common.AppJson.parseToJsonElement(server.takeRequest().body.readUtf8()) as? JsonObject
            }
            assertTrue((requestBodies.first()?.get("tools") as? JsonArray)?.isNotEmpty() == true)
            val answer = requireNotNull(requestBodies.last())
            assertFalse("tools" in answer)
            assertEquals(JsonPrimitive(model.id), answer["model"])
            assertFalse(answer.toString().contains("local draft"))
            assertTrue(outcome.publishedMessageId.isBlank())
            assertEquals(1, outcome.reactions.size)
        }
    }

    @Test
    fun `hidden answer leaves a durable recovery card and retries only the same reply`() = runBlocking {
        val question = "What is 2 plus 2?"
        val identity = replyIdentity(question)
        val provider = ProviderConfig(id = "fixture-provider", displayName = "Fixture")
        val model = Model(id = "fixture-model", providerId = provider.id)
        var replies = 0
        val coordinator = AgentStreamCoordinator(
            streamingClient = answerClient(
                AgentStreamCoordinator.StreamingClient { _, _, _, _, _ ->
                    flowOf(ChatStreamEvent.ContentDelta("<think>hidden draft</think>"), ChatStreamEvent.Done("stop"))
                },
            ) { _, _, _, _ ->
                if (++replies == 1) {
                    flowOf(ChatStreamEvent.ReasoningDelta("private retry"), ChatStreamEvent.Done("stop"))
                } else {
                    flowOf(ChatStreamEvent.ContentDelta("4"), ChatStreamEvent.Done("stop"))
                }
            },
            publication = publication,
            governor = BotResourceGovernor(),
            dependencies = AgentStreamCoordinatorDependencies(checkpointRepository = sessions),
        )
        val outcome = coordinator.runStreamingTurn(
            identity,
            "",
            emptyList(),
            question,
            providerConfig = provider,
            model = model,
            currentRequestRevision = { identity.requestRevision },
        )
        assertEquals(1, replies)
        assertEquals(AgentReplyFailure.MISSING, outcome.replyFailure)
        assertEquals("", outcome.text)
        assertEquals(BotCardStatus.ACTIVE, db.botMessageCardDao().getById(identity.replyFailureCardId())?.status)
        assertEquals(1, sessions.getRecentMessages(identity.sessionId, 10).size)
        assertTrue(db.generationCheckpointDao().getBySession(identity.sessionId).isEmpty())

        val retried = coordinator.retryReply(
            identity, listOf(UIMessage(role = MessageRole.USER, content = question)), question, provider, model,
            ReasoningLevel.DEFAULT, ProcessWriteGate.generation, { identity.requestRevision }, { true },
        )
        assertEquals(2, replies)
        assertEquals("4", retried.text)
        assertEquals(BotCardStatus.DISMISSED, db.botMessageCardDao().getById(identity.replyFailureCardId())?.status)
        val messages = sessions.getRecentMessages(identity.sessionId, 10)
        assertEquals(1, messages.count { it.role == MessageRole.USER })
        assertEquals(identity.requestId, messages.single { it.role == MessageRole.ASSISTANT }.parentMessageId)
    }

    @Test
    fun `privacy input rate limit safety and interruption do not trigger a second automatic request`() = runBlocking {
        val standard = "Which season comes after winter?"
        val provider = ProviderConfig(id = "fixture-provider", displayName = "Fixture")
        val model = Model(id = "fixture-model", providerId = provider.id)
        val cases = listOf(
            Triple(standard, ChatStreamEvent.Error("429 rate_limit"), AgentReplyFailure.RATE_LIMITED),
            Triple(standard, ChatStreamEvent.Done("content_filter"), AgentReplyFailure.BLOCKED),
            Triple(standard, ChatStreamEvent.StreamInterrupted("interrupted"), AgentReplyFailure.INCOMPLETE),
            Triple("Can you check this email address: demo@example.test?", ChatStreamEvent.Done("stop"), AgentReplyFailure.MISSING),
        )
        for ((question, lastEvent, failure) in cases) {
            val identity = replyIdentity(question)
            var answerRequests = 0
            val coordinator = AgentStreamCoordinator(
                streamingClient = answerClient(
                    AgentStreamCoordinator.StreamingClient { _, _, _, _, _ -> flowOf(reactionDelta(), lastEvent) },
                ) { _, _, _, _ ->
                    answerRequests++
                    flowOf(ChatStreamEvent.Done("stop"))
                },
                publication = publication,
                governor = BotResourceGovernor(),
            )
            val result = coordinator.runStreamingTurn(
                identity,
                "",
                emptyList(),
                question,
                providerConfig = provider,
                model = model,
                currentRequestRevision = { identity.requestRevision },
            )
            assertEquals(failure, result.replyFailure)
            assertEquals("", result.text)
            assertEquals(0, answerRequests)
        }
    }

    @Test
    fun `a tool receipt is sent once and prior progress does not count as its final answer`() = runBlocking {
        val question = "What is the status of the requested task?"
        val identity = replyIdentity(question)
        val task = repo.createTask("bot-1", identity.sessionId, identity.requestId, "Fixture task", "")
        val provider = ProviderConfig(id = "fixture-provider", displayName = "Fixture")
        val model = Model(id = "fixture-model", providerId = provider.id)
        var rounds = 0
        var receipts = 0
        var answerRequests = 0
        val coordinator = AgentStreamCoordinator(
            streamingClient = answerClient(
                AgentStreamCoordinator.StreamingClient { messages, _, _, _, _ ->
                    if (++rounds == 1) {
                        flowOf(
                            ChatStreamEvent.ContentDelta("I'll check the status."),
                            ChatStreamEvent.ToolCallDelta(
                                0,
                                "status",
                                AgentStreamCoordinator.TOOL_MISSION_STATUS,
                                """{"task_id":"${task.taskId}"}""",
                            ),
                            ChatStreamEvent.Done("tool_calls"),
                        )
                    } else {
                        receipts += messages.count { it.role == MessageRole.TOOL && it.toolCallId == "status" }
                        flowOf(reactionDelta(), ChatStreamEvent.Done("tool_calls"))
                    }
                },
            ) { _, _, _, _ ->
                answerRequests++
                flowOf(ChatStreamEvent.Done("stop"))
            },
            publication = publication,
            governor = BotResourceGovernor(),
            dependencies = AgentStreamCoordinatorDependencies(agentBotRepository = repo, checkpointRepository = sessions),
        )
        val result = coordinator.runStreamingTurn(
            identity,
            "",
            emptyList(),
            question,
            providerConfig = provider,
            model = model,
            currentRequestRevision = { identity.requestRevision },
        )
        assertEquals(2, rounds)
        assertEquals(1, receipts)
        assertEquals(0, answerRequests)
        assertEquals(AgentReplyFailure.MISSING, result.replyFailure)
        assertEquals("", result.text)
        assertTrue(result.dispatches.isEmpty())
    }

    @Test
    fun `short reply explicit emoji silence and image do not request an extra answer`() = runBlocking {
        val provider = ProviderConfig(id = "fixture-provider", displayName = "Fixture")
        val model = Model(id = "fixture-model", providerId = provider.id)
        val square = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+aQ2sAAAAASUVORK5CYII="
        val cases = listOf(
            "How many sides does a square have?" to listOf(ChatStreamEvent.ContentDelta("4"), ChatStreamEvent.Done("stop")),
            "请只用表情回复" to listOf(reactionDelta(), ChatStreamEvent.Done("tool_calls")),
            "这条不用回复" to listOf(ChatStreamEvent.Done("stop")),
            "Please draw a square." to listOf(ChatStreamEvent.ImageDelta(square), ChatStreamEvent.Done("stop")),
        )
        var answerRequests = 0
        for ((question, events) in cases) {
            val identity = replyIdentity(question)
            val coordinator = AgentStreamCoordinator(
                streamingClient = answerClient(
                    AgentStreamCoordinator.StreamingClient { _, _, _, _, _ -> flowOf(*events.toTypedArray()) },
                ) { _, _, _, _ ->
                    answerRequests++
                    flowOf(ChatStreamEvent.Done("stop"))
                },
                publication = publication,
                governor = BotResourceGovernor(),
            )
            val outcome = coordinator.runStreamingTurn(
                identity,
                "",
                emptyList(),
                question,
                providerConfig = provider,
                model = model,
                currentRequestRevision = { identity.requestRevision },
            )
            assertNull(outcome.replyFailure)
            if (events.any { it is ChatStreamEvent.ImageDelta }) {
                val reply = sessions.getRecentMessages(identity.sessionId, 10).single { it.role == MessageRole.ASSISTANT }
                assertEquals(1, reply.imageUrls.size)
                assertEquals(identity.requestId, reply.parentMessageId)
            }
        }
        assertEquals(0, answerRequests)
    }

    @Test
    fun `a scope switch during the answer attempt suppresses publication and recovery card`() = runBlocking {
        val question = "How many sides does a square have?"
        val identity = replyIdentity(question)
        val provider = ProviderConfig(id = "fixture-provider", displayName = "Fixture")
        val model = Model(id = "fixture-model", providerId = provider.id)
        var current = true
        val coordinator = AgentStreamCoordinator(
            streamingClient = answerClient(
                AgentStreamCoordinator.StreamingClient { _, _, _, _, _ -> flowOf(ChatStreamEvent.Done("stop")) },
            ) { _, _, _, _ ->
                current = false
                flowOf(ChatStreamEvent.ContentDelta("4"), ChatStreamEvent.Done("stop"))
            },
            publication = publication,
            governor = BotResourceGovernor(),
        )
        val outcome = coordinator.runStreamingTurn(
            identity,
            "",
            emptyList(),
            question,
            providerConfig = provider,
            model = model,
            currentRequestRevision = { identity.requestRevision },
            foregroundCurrent = { current },
        )
        assertTrue(outcome.requestSuperseded)
        assertEquals(1, sessions.getRecentMessages(identity.sessionId, 10).size)
        assertNull(db.botMessageCardDao().getById(identity.replyFailureCardId()))
    }

    private suspend fun replyIdentity(question: String): AgentTurnIdentity {
        val sessionId = sessions.createAgentSession("bot-1")
        val messageId = sessions.appendMessage(sessionId, UIMessage(role = MessageRole.USER, content = question))
        return AgentTurnIdentity("bot-1", sessionId, messageId, 1L)
    }

    private fun reactionDelta() = ChatStreamEvent.ToolCallDelta(
        index = 0,
        id = "reaction",
        name = AgentStreamCoordinator.TOOL_REACT,
        argumentsDelta = """{"emoji":"👍"}""",
    )

    private fun answerClient(
        regular: AgentStreamCoordinator.StreamingClient,
        answer: suspend (List<UIMessage>, ProviderConfig, Model, String) -> Flow<ChatStreamEvent>,
    ) = object : AgentStreamCoordinator.StreamingClient by regular {
        override suspend fun streamAnswerOnce(
            messages: List<UIMessage>,
            providerConfig: ProviderConfig,
            model: Model,
            sessionId: String,
            reasoningLevel: ReasoningLevel,
        ): Flow<ChatStreamEvent> = answer(messages, providerConfig, model, sessionId)
    }

    @Test
    fun changedRelayScopeStopsBeforeSendingHistoryToTheModel() = runBlocking {
        val session = sessions.createAgentSession("a")
        var modelCalls = 0
        val coordinator = AgentStreamCoordinator(
            streamingClient = { _, _, _, _, _ ->
                modelCalls++
                flowOf(ChatStreamEvent.Done("stop"))
            },
            publication = publication,
            governor = BotResourceGovernor(),
        )
        val result = coordinator.runStreamingTurn(
            identity = AgentTurnIdentity("a", session, "relay:one", 1L),
            systemPrompt = "test",
            history = listOf(UIMessage(role = MessageRole.USER, content = "private history")),
            userText = "relay",
            currentRequestRevision = { 1L },
            relayEvent = BotEventEntity(eventId = "one", botId = "a", originSessionId = session),
            relayCurrent = { false },
        )
        assertTrue(result.requestSuperseded)
        assertEquals(0, modelCalls)
        assertTrue(sessions.getRecentMessages(session, 5).isEmpty())
    }

    @Test
    fun turnAttachmentsOnlyChangeTheCurrentModelMessage() = runBlocking {
        val sessionId = sessions.createAgentSession("bot-1")
        val preference = "Use three short bullets"
        val skill = "Find the decisions and open questions"
        val firstText = "Explain this"
        val firstId = sessions.appendMessage(sessionId, UIMessage(role = MessageRole.USER, content = firstText))
        val firstIdentity = AgentTurnIdentity("bot-1", sessionId, firstId, 1L)
        val received = mutableListOf<List<UIMessage>>()
        val coordinator = AgentStreamCoordinator(
            streamingClient = { messages, _, _, _, _ ->
                received += messages
                flowOf(ChatStreamEvent.ContentDelta("First answer"), ChatStreamEvent.Done("stop"))
            },
            publication = publication,
            governor = BotResourceGovernor(),
        )

        val first = coordinator.runStreamingTurn(
            identity = firstIdentity,
            systemPrompt = "test",
            history = emptyList(),
            userText = firstText,
            currentRequestRevision = { 1L },
            replyPreference = preference,
            selectedSkillInstructions = skill,
        )
        assertTrue(first.publishedMessageId.isNotBlank())
        val persisted = sessions.getRecentMessages(sessionId, 10)
        assertEquals(firstText, persisted.single { it.role == MessageRole.USER }.content)
        assertTrue(persisted.none { preference in it.content || skill in it.content })

        coordinator.runStreamingTurn(
            identity = firstIdentity.copy(requestId = "next-request", requestRevision = 2L),
            systemPrompt = "test",
            history = persisted,
            userText = "Next question",
            currentRequestRevision = { 2L },
        )
        assertEquals(MessageRole.USER, received[0].last().role)
        assertTrue(preference in received[0].last().content)
        assertTrue(skill in received[0].last().content)
        assertTrue(received[1].none { preference in it.content || skill in it.content })
    }

    @Test
    fun `launch_mission replay dispatches once and still preserves choices and reaction`() = runBlocking {
        val sessionId = sessions.createAgentSession("bot-1")
        val coordinator = AgentStreamCoordinator(
            streamingClient = { _, _, _, _, _ ->
                flowOf(
                    ChatStreamEvent.ContentDelta("好，我来在这台电脑上帮你跑一下"),
                    ChatStreamEvent.ToolCallDelta(
                        index = 0,
                        id = "call-1",
                        name = AgentStreamCoordinator.TOOL_LAUNCH_MISSION,
                        argumentsDelta = """{"goal":"安装环境并检测","acceptance":"汇报结果","resource_scope":"work/"}""",
                    ),
                    ChatStreamEvent.ToolCallDelta(
                        index = 1,
                        id = "call-2",
                        name = AgentStreamCoordinator.TOOL_OFFER_CHOICES,
                        argumentsDelta = """{"prompt":"你想怎么继续？","options":[{"label":"换替代方案"},{"label":"先导出报告"}]}""",
                    ),
                    ChatStreamEvent.ToolCallDelta(
                        index = 2,
                        id = "fallback-replay",
                        name = AgentStreamCoordinator.TOOL_LAUNCH_MISSION,
                        argumentsDelta = """{"goal":"安装环境并检测","acceptance":"汇报结果","resource_scope":"work/"}""",
                    ),
                    ChatStreamEvent.Done("tool_calls"),
                )
            },
            publication = publication,
            governor = BotResourceGovernor(),
        )
        val identity = AgentTurnIdentity(
            assistantId = "bot-1",
            sessionId = sessionId,
            requestId = "msg-u2",
            requestRevision = 1L,
        )

        val outcome = coordinator.runStreamingTurn(
            identity = identity,
            systemPrompt = "",
            history = emptyList(),
            userText = "帮我装一下",
            currentRequestRevision = { 1L },
        )

        assertEquals(1, outcome.dispatches.size)
        assertEquals("安装环境并检测", outcome.dispatches.first().goal)
        assertEquals(1, outcome.reactions.size)
        assertEquals("👌", outcome.reactions.first().emoji)
        assertEquals("msg-u2", outcome.reactions.first().targetMessageId)
        assertNotNull(outcome.choiceOffer)
        assertEquals(2, outcome.choiceOffer?.options?.size)
    }

    @Test
    fun `status tool returns the requested older attempt to the model without any host tools`() = runBlocking {
        val sessionId = sessions.createAgentSession("bot-1")
        val task = repo.createTask("bot-1", sessionId, "source", "Review documents", "")
        val first = requireNotNull(repo.openRun(task.taskId))
        repo.closeRun(first.runId, TaskRunStatus.UNKNOWN)
        val second = requireNotNull(repo.claimAndOpenRun(task.taskId)).second
        var rounds = 0
        val coordinator = AgentStreamCoordinator(
            streamingClient = { messages, tools, _, _, _ ->
                assertTrue(tools.any { it.name == AgentStreamCoordinator.TOOL_MISSION_STATUS })
                if (rounds++ == 0) {
                    flowOf(
                        ChatStreamEvent.ToolCallDelta(
                            index = 0,
                            id = "status",
                            name = AgentStreamCoordinator.TOOL_MISSION_STATUS,
                            argumentsDelta = """{"task_id":"${task.taskId}","attempt":1}""",
                        ),
                        ChatStreamEvent.Done("tool_calls"),
                    )
                } else {
                    val result = messages.last { it.role == MessageRole.TOOL }.content
                    assertTrue(first.runId in result)
                    assertFalse(second.runId in result)
                    assertFalse("current_task_status" in result)
                    assertTrue(TaskRunStatus.UNKNOWN in result)
                    flowOf(ChatStreamEvent.ContentDelta("The first attempt needs verification."), ChatStreamEvent.Done("stop"))
                }
            },
            publication = publication,
            governor = BotResourceGovernor(),
            dependencies = AgentStreamCoordinatorDependencies(agentBotRepository = repo),
        )

        val outcome = coordinator.runStreamingTurn(
            identity = AgentTurnIdentity("bot-1", sessionId, "status-request", 1L),
            systemPrompt = "test",
            history = emptyList(),
            userText = "What happened in the first attempt?",
            currentRequestRevision = { 1L },
        )

        assertEquals("The first attempt needs verification.", outcome.text)
        assertEquals(2, rounds)
        assertTrue(outcome.dispatches.isEmpty())
        assertEquals(listOf(second.runId, first.runId), repo.listRuns(task.taskId).map { it.runId })
    }

    @Test
    fun `conversation mission lookup requires ownership and exact run and can include delegated work`() = runBlocking {
        val sessionId = sessions.createAgentSession("bot-1")
        val otherSession = sessions.createAgentSession("bot-1")
        val task = repo.createTask("bot-2", sessionId, "source", "Delegate review", "")
        val foreign = repo.createTask("bot-1", otherSession, "other-source", "Other conversation", "")
        val foreignRun = requireNotNull(repo.openRun(foreign.taskId))
        val (claimed, run) = requireNotNull(repo.claimAndOpenRun(task.taskId))
        val identity = AgentTurnIdentity("bot-1", sessionId, "status-request", 1L)
        val generation = ProcessWriteGate.generation

        assertEquals(run.runId, repo.readConversationMission(identity, generation, task.taskId)?.run?.runId)
        assertEquals(run.runId, repo.recentConversationMissions(identity, generation).single().runId)
        assertNull(repo.readConversationMission(identity, generation, task.taskId, runId = foreignRun.runId))
        assertNull(repo.readConversationMission(identity, generation, task.taskId, attempt = 77))
        assertNull(repo.readConversationMission(identity, generation, foreign.taskId))
        assertNull(repo.readConversationMission(identity.copy(assistantId = "stranger"), generation, task.taskId))
        assertNull(repo.readConversationMission(identity, generation - 1, task.taskId))
        val target = requireNotNull(repo.conversationMissionSteeringTarget(identity, generation, task.taskId, run.runId))
        assertEquals(TaskSteeringTarget.from(claimed), target)

        repo.closeRun(run.runId, TaskRunStatus.UNKNOWN)
        val newer = requireNotNull(repo.openRun(task.taskId))
        assertFalse(repo.enqueueTaskSteering(target, "Do not redirect", generation, run.runId) { true })
        assertTrue(repo.enqueueTaskSteering(target, "Keep focus", generation, newer.runId) { it == newer.runId })
    }

    @Test
    fun `chat steering returns refusal instead of acknowledging a stale run`() = runBlocking {
        val sessionId = sessions.createAgentSession("bot-1")
        var calls = 0
        var rounds = 0
        val coordinator = AgentStreamCoordinator(
            streamingClient = { messages, _, _, _, _ ->
                if (rounds++ == 0) {
                    flowOf(
                        ChatStreamEvent.ToolCallDelta(
                            index = 0,
                            id = "steer",
                            name = AgentStreamCoordinator.TOOL_STEER_MISSION,
                            argumentsDelta = """{"task_id":"task-1","run_id":"run-1","instruction":"Only review it"}""",
                        ),
                        ChatStreamEvent.Done("tool_calls"),
                    )
                } else {
                    assertTrue(messages.last { it.role == MessageRole.TOOL }.content.startsWith("Error:"))
                    flowOf(ChatStreamEvent.ContentDelta("That run has ended."), ChatStreamEvent.Done("stop"))
                }
            },
            publication = publication,
            governor = BotResourceGovernor(),
        )

        val outcome = coordinator.runStreamingTurn(
            identity = AgentTurnIdentity("bot-1", sessionId, "steering-request", 1L),
            systemPrompt = "test",
            history = emptyList(),
            userText = "Only review it.",
            currentRequestRevision = { 1L },
            onSteerMission = { taskId, runId, instruction ->
                assertEquals(Triple("task-1", "run-1", "Only review it"), Triple(taskId, runId, instruction))
                calls++
                false
            },
        )

        assertEquals(1, calls)
        assertEquals("That run has ended.", outcome.text)
        assertTrue(outcome.dispatches.isEmpty())
    }

    @Test
    fun `superseded streaming turn drops publish and side actions`() = runBlocking {
        val sessionId = sessions.createAgentSession("bot-1")
        val coordinator = AgentStreamCoordinator(
            streamingClient = { _, _, _, _, _ ->
                flowOf(
                    ChatStreamEvent.ContentDelta("过时的回复"),
                    ChatStreamEvent.Done("stop"),
                )
            },
            publication = publication,
            governor = BotResourceGovernor(),
        )
        val identity = AgentTurnIdentity(
            assistantId = "bot-1",
            sessionId = sessionId,
            requestId = "msg-old",
            requestRevision = 1L,
        )
        val outcome = coordinator.runStreamingTurn(
            identity = identity,
            systemPrompt = "",
            history = emptyList(),
            userText = "旧问题",
            currentRequestRevision = { 2L },
        )

        assertTrue(outcome.requestSuperseded)
        assertEquals("", outcome.publishedMessageId)
    }

    @Test
    fun trustedRemoteReapprovalCountsDecisionsAndDispatches() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<android.content.Context>()
        val session = sessions.createAgentSession("bot-mcp")
        val registry = ToolRegistry(app)
        val config = ToolConfigStore(app)
        val settings = io.zer0.muse.data.SettingsRepository(app, mockk(relaxed = true))
        val name = "mcp_demo__send"
        val owner = AssistantEntity(id = "bot-mcp", name = "Demo", mcpServerIdsJson = """["demo"]""")
        val origin = ToolRegistry.McpToolOrigin("demo", "send", "Test", requiresFreshApproval = true)
        val def = ToolRegistry.ToolDef(name, "Test", emptyMap(), category = "mcp", riskLevel = ToolRiskLevel.NORMAL, mcpOrigin = origin)
        val calls = mutableListOf<String?>()
        val cards = mutableSetOf<String>()
        fun bind() = registry.registerScopedJson(def) { _, execution ->
            calls += execution?.requestUserMessageId
            "sent"
        }
        check(bind())
        var seq = 0L
        suspend fun run(decision: String, expected: Int) {
            seq++
            var round = 0
            val bot = AgentStreamCoordinator(
                streamingClient = { _, _, _, _, _ ->
                    if (round++ == 0) {
                        flowOf(ChatStreamEvent.ToolCallDelta(0, "same", name, "{}"), ChatStreamEvent.Done("tool_calls"))
                    } else {
                        flowOf(ChatStreamEvent.ContentDelta("done"), ChatStreamEvent.Done("stop"))
                    }
                },
                publication = publication,
                governor = BotResourceGovernor(),
                dependencies = AgentStreamCoordinatorDependencies(
                    toolRegistry = registry,
                    toolConfigStore = config,
                    settings = settings,
                    foregroundMcpApprovalTimeoutMs = 400L,
                ),
            )
            val count = cards.size
            bot.runStreamingTurn(
                identity = AgentTurnIdentity(owner.id, session, "turn$seq", seq),
                systemPrompt = "",
                history = emptyList(),
                userText = "发送邮件",
                assistant = owner,
                currentRequestRevision = { seq },
                onMcpApproval = if (decision == "missing") {
                    null
                } else {
                    { request ->
                        check(request.requireFreshApproval && request.serverId == "demo" && cards.add(request.requestId))
                        when (decision) {
                            "expire" -> kotlinx.coroutines.awaitCancellation()
                            "replace" -> bind()
                            "revoke" -> {
                                config.setPolicy(name, ToolApprovalPolicy.ALWAYS_DENY)
                                true
                            }
                            else -> decision == "allow"
                        }
                    }
                },
            )
            assertEquals(expected, cards.size - count)
        }
        val mode = settings.defaultSessionPermissionModeFlow.first()
        val policy = config.getConfiguredPolicy(name)
        try {
            settings.setDefaultSessionPermissionMode(io.zer0.muse.tools.SessionPermissionMode.TRUSTED)
            run("missing", 0)
            run("deny", 1)
            run("expire", 1)
            run("replace", 1)
            run("revoke", 1)
            run("allow", 0)
            check(calls.isEmpty())
            config.setPolicy(name, ToolApprovalPolicy.ALWAYS_ALLOW)
            run("allow", 1)
            check(calls == listOf("turn$seq"))
        } finally {
            config.setPolicy(name, policy)
            settings.setDefaultSessionPermissionMode(mode)
        }
    }

    @Test
    fun limitedTaskNeverReachesAutoAllowedMcpAndDuplicateCallsOnlyWriteOnce() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val session = sessions.createAgentSession("fake-bot")
        val registry = io.zer0.muse.tools.ToolRegistry(context)
        val name = "mcp_fake__submit"
        var writes = 0
        var approvals = 0
        registry.register(
            io.zer0.muse.tools.ToolRegistry.ToolDef(
                name = name, description = "Synthetic action", parameters = emptyMap(), category = "mcp",
                riskLevel = io.zer0.muse.tools.ToolRiskLevel.NORMAL,
            ),
        ) {
            writes++
            "local receipt"
        }
        val policies = io.zer0.muse.tools.ToolConfigStore(context)
        policies.setPolicy(name, io.zer0.muse.tools.ToolApprovalPolicy.ALWAYS_ALLOW)
        suspend fun attempt(text: String, id: String): String {
            var first = true
            val runner = AgentStreamCoordinator(
                streamingClient = { _, _, _, _, _ ->
                    if (first) {
                        first = false
                        flowOf(
                            ChatStreamEvent.ToolCallDelta(index = 0, id = id, name = name, argumentsDelta = "{}"),
                            ChatStreamEvent.Done("tool_calls"),
                        )
                    } else {
                        flowOf(ChatStreamEvent.ContentDelta("结束"), ChatStreamEvent.Done("stop"))
                    }
                },
                publication = publication,
                governor = BotResourceGovernor(),
                dependencies = AgentStreamCoordinatorDependencies(toolRegistry = registry, toolConfigStore = policies),
            )
            return runner.runStreamingTurn(
                identity = AgentTurnIdentity("fake-bot", session, if (id == "one") "limited" else "request", 1L),
                systemPrompt = "", history = emptyList(), userText = text,
                assistant = io.zer0.muse.data.assistant.AssistantEntity(
                    id = "fake-bot", name = "Fake", mcpServerIdsJson = """["fake"]""",
                ),
                currentRequestRevision = { 1L },
                onMcpApproval = { approval ->
                    assertTrue(approval.requireFreshApproval)
                    approvals++
                    true
                },
            ).text
        }
        assertTrue(attempt("仅用赠额，不充值，不绑卡", "one").contains("不会自动提交"))
        assertEquals(0, approvals)
        assertEquals(0, writes)
        attempt("执行一次合成操作", "two")
        assertEquals(1, approvals)
        assertEquals(1, writes)
        assertTrue(attempt("执行一次合成操作", "three").contains("不要重复提交"))
        assertEquals(1, approvals)
        assertEquals(1, writes)
    }

    @Test
    fun `foreground MCP approval allows only the displayed call arguments`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val sessionId = sessions.createAgentSession("bot-approval")
        val calls = mutableListOf<Map<String, String>>()
        val registry = io.zer0.muse.tools.ToolRegistry(context)
        registry.register(
            io.zer0.muse.tools.ToolRegistry.ToolDef(
                name = "mcp_server-1__lookup",
                description = "[MCP server=server-1 tool=lookup] Search records",
                parameters = mapOf("query" to "Search query"),
                category = "mcp",
                riskLevel = io.zer0.muse.tools.ToolRiskLevel.NORMAL,
            ),
        ) { args ->
            calls += args
            "found"
        }
        val configStore = io.zer0.muse.tools.ToolConfigStore(context).also {
            it.setPolicy("mcp_server-1__lookup", io.zer0.muse.tools.ToolApprovalPolicy.ASK_EVERY_TIME)
        }
        var streamCount = 0
        val coordinator = AgentStreamCoordinator(
            streamingClient = { messages, _, _, _, _ ->
                if (streamCount++ == 0) {
                    flowOf(
                        ChatStreamEvent.ToolCallDelta(
                            index = 0,
                            id = "call-exact",
                            name = "mcp_server-1__lookup",
                            argumentsDelta = """{"query":"exact value"}""",
                        ),
                        ChatStreamEvent.Done("tool_calls"),
                    )
                } else {
                    assertTrue(messages.any { it.role == io.zer0.ai.core.MessageRole.TOOL && it.content.contains("found") })
                    flowOf(ChatStreamEvent.ContentDelta("已完成"), ChatStreamEvent.Done("stop"))
                }
            },
            publication = publication,
            governor = BotResourceGovernor(),
            dependencies = AgentStreamCoordinatorDependencies(
                toolRegistry = registry,
                toolConfigStore = configStore,
            ),
        )
        val approvalRequests = mutableListOf<AgentStreamCoordinator.ForegroundMcpApproval>()

        coordinator.runStreamingTurn(
            identity = AgentTurnIdentity("bot-approval", sessionId, "approval-request", 1L),
            systemPrompt = "",
            history = emptyList(),
            userText = "Search for this",
            assistant = io.zer0.muse.data.assistant.AssistantEntity(
                id = "bot-approval",
                name = "Approval",
                mcpServerIdsJson = """["server-1"]""",
            ),
            currentRequestRevision = { 1L },
            onMcpApproval = { request ->
                approvalRequests += request
                true
            },
        )

        assertEquals(1, approvalRequests.size)
        assertTrue(approvalRequests.single().requireFreshApproval)
        assertEquals("server-1", approvalRequests.single().serverId)
        assertEquals("lookup", approvalRequests.single().toolName)
        assertEquals("""{"query":"exact value"}""", approvalRequests.single().argumentsJson)
        assertEquals(listOf(mapOf("query" to "exact value")), calls)
    }

    @Test
    fun `foreground clipboard approval keeps parameters private and honors denial or withdrawal`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val sessionId = sessions.createAgentSession("bot-clipboard")
        val writes = mutableListOf<String>()
        val registry = io.zer0.muse.tools.ToolRegistry(context)
        registry.registerOutcomeWithContext(
            io.zer0.muse.tools.ToolRegistry.ToolDef(
                name = "clipboard_write",
                description = "Write clipboard text",
                parameters = mapOf("text" to "Text"),
                category = "built-in",
                riskLevel = io.zer0.muse.tools.ToolRiskLevel.NORMAL,
            ),
        ) { args, execution ->
            assertTrue(execution?.allowsForegroundClipboard == true)
            assertEquals(sessionId, execution?.sessionId)
            writes += args.getValue("text")
            io.zer0.muse.tools.ToolOutcome.ok("written")
        }
        val configStore = io.zer0.muse.tools.ToolConfigStore(context)

        for ((index, decision) in listOf("deny", "withdraw", "approve").withIndex()) {
            configStore.setPolicy("clipboard_write", io.zer0.muse.tools.ToolApprovalPolicy.ASK_EVERY_TIME)
            var streamCount = 0
            val coordinator = AgentStreamCoordinator(
                streamingClient = { _, _, _, _, _ ->
                    if (streamCount++ == 0) {
                        flowOf(
                            ChatStreamEvent.ToolCallDelta(
                                index = 0,
                                id = "clipboard-call-$index",
                                name = "clipboard_write",
                                argumentsDelta = """{"text":"exact sample"}""",
                            ),
                            ChatStreamEvent.Done("tool_calls"),
                        )
                    } else {
                        flowOf(ChatStreamEvent.ContentDelta("完成"), ChatStreamEvent.Done("stop"))
                    }
                },
                publication = publication,
                governor = BotResourceGovernor(),
                dependencies = AgentStreamCoordinatorDependencies(toolRegistry = registry, toolConfigStore = configStore),
            )
            var requested = false
            coordinator.runStreamingTurn(
                identity = AgentTurnIdentity("bot-clipboard", sessionId, "clipboard-request-$index", 1L),
                systemPrompt = "",
                history = emptyList(),
                userText = "Copy text to clipboard",
                assistant = io.zer0.muse.data.assistant.AssistantEntity(id = "bot-clipboard", name = "Clipboard"),
                currentRequestRevision = { 1L },
                onMcpApproval = { request ->
                    requested = true
                    assertEquals(null, request.serverId)
                    assertEquals("clipboard_write", request.toolName)
                    assertTrue(request.argumentsJson.contains("[REDACTED]"))
                    assertFalse(request.argumentsJson.contains("exact sample"))
                    if (decision == "withdraw") {
                        configStore.setPolicy("clipboard_write", io.zer0.muse.tools.ToolApprovalPolicy.ALWAYS_DENY)
                    }
                    decision != "deny"
                },
            )
            assertTrue(requested)
            assertEquals(if (decision == "approve") listOf("exact sample") else emptyList<String>(), writes)
        }
    }

    @Test
    fun foregroundDeviceToolRechecksSwitchAndThenItsLiveApproval() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val assistant = AssistantEntity(id = "bot-device-guard", name = "Synthetic device assistant", toolIdsJson = """["screen_back"]""")
        val sessionId = sessions.createAgentSession(assistant.id)
        val policy = ToolConfigStore(context)
        var enabled = false
        var actions = 0
        val registry = ToolRegistry(context, screenAutomationEnabled = { enabled })
        registry.register(ToolRegistry.ToolDef("screen_back", "Fixture", emptyMap(), riskLevel = ToolRiskLevel.HIGH)) {
            beforeDeviceAutomationAction()
            actions++
            policy.setPolicy("screen_back", ToolApprovalPolicy.ALWAYS_DENY)
            beforeDeviceAutomationAction()
            actions++
            "ok"
        }

        suspend fun turn(revision: Long): String {
            policy.setPolicy("screen_back", ToolApprovalPolicy.ALWAYS_ALLOW)
            var result = ""
            val coordinator = AgentStreamCoordinator(
                streamingClient = { messages, _, _, _, _ ->
                    val tool = messages.lastOrNull { it.role == MessageRole.TOOL }
                    if (tool == null) {
                        flowOf(
                            ChatStreamEvent.ToolCallDelta(0, "fixture-$revision", "screen_back", "{}"),
                            ChatStreamEvent.Done("tool_calls"),
                        )
                    } else {
                        result = tool.content
                        flowOf(ChatStreamEvent.ContentDelta("完成"), ChatStreamEvent.Done("stop"))
                    }
                },
                publication = publication,
                governor = BotResourceGovernor(),
                dependencies = AgentStreamCoordinatorDependencies(toolRegistry = registry, toolConfigStore = policy),
            )
            coordinator.runStreamingTurn(
                identity = AgentTurnIdentity(assistant.id, sessionId, "device-fixture-$revision", revision),
                systemPrompt = "",
                history = emptyList(),
                userText = "操作手机界面，返回上一页",
                assistant = assistant,
                currentRequestRevision = { revision },
                onMcpApproval = { error("An unavailable or already allowed tool must not open approval") },
            )
            return result
        }

        assertTrue(turn(1L).contains("自动化总闸已关闭"))
        assertEquals(0, actions)
        enabled = true
        assertTrue(turn(2L).contains("执行授权已撤回"))
        assertEquals(1, actions)
    }

    @Test
    fun foregroundToolCarriesLiveMemoryAuthorizationAndPersistsScopedEvidence() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val assistant = AssistantEntity(
            id = "bot-scoped-evidence",
            name = "Synthetic knowledge assistant",
            useGlobalMemory = true,
            knowledgeBaseIdsJson = """["official-library"]""",
        )
        val sessionId = sessions.createAgentSession(assistant.id)
        val question = "Business travel reimbursement deadline"
        val assistantRepository = mockk<AssistantRepository>()
        every { assistantRepository.parseKnowledgeBaseIds(assistant) } returns listOf("official-library")
        every { assistantRepository.parseKnowledgeFolderScopes(assistant) } returns emptyList()
        val rag = mockk<RagService>()
        coEvery { rag.resolveBindingScope(listOf("official-library"), emptyList()) } returns
            KnowledgeScope.Resolved(setOf("official-doc", "lookup-disabled-doc"))
        coEvery { rag.assistantLookupIds(setOf("official-doc", "lookup-disabled-doc")) } returns setOf("official-doc")

        val citation = RagCitation(
            0, "official-doc", "Reimbursement guide", "page-18-chunk", 18, "30 days", 1f, "tool_search",
            revisionId = "synthetic-revision", locator = "p18s1",
        )
        val registry = ToolRegistry(context)
        registry.registerOutcomeWithContext(
            ToolRegistry.ToolDef(
                name = "knowledge_search",
                description = "Search synthetic local evidence",
                parameters = emptyMap(),
                riskLevel = ToolRiskLevel.SAFE,
            ),
        ) { _, execution ->
            val toolContext = requireNotNull(execution)
            assertEquals(sessionId, toolContext.sessionId)
            assertEquals("fixture-space", toolContext.spaceId)
            assertEquals(question, toolContext.memoryUserText)
            assertTrue(toolContext.globalMemoryShared)
            val mayUseMemory = requireNotNull(toolContext.mayUseMemory)
            assertTrue(mayUseMemory())
            ConversationMemoryAuthorization.changeSession(sessionId) { assertFalse(mayUseMemory()) }
            assertEquals(setOf("official-doc"), toolContext.knowledgeAccess?.docIds)
            val provided = requireNotNull(toolContext.knowledgeEvidence).format(citation) { "$it ${citation.snippet}" }
            ToolOutcome.ok(requireNotNull(provided))
        }
        val policies = ToolConfigStore(context).also { it.setPolicy("knowledge_search", ToolApprovalPolicy.ALWAYS_ALLOW) }
        var calls = 0
        val coordinator = AgentStreamCoordinator(
            streamingClient = { messages, _, _, _, _ ->
                if (calls++ == 0) {
                    flowOf(ChatStreamEvent.ToolCallDelta(0, "knowledge-call", "knowledge_search", "{}"), ChatStreamEvent.Done("tool_calls"))
                } else {
                    val output = messages.last().content
                    assertTrue(output.endsWith("30 days"))
                    val marker = requireNotNull(Regex("""\[K1000-[a-f0-9]+]""").find(output)).value
                    flowOf(ChatStreamEvent.ContentDelta("30 days $marker"), ChatStreamEvent.Done("stop"))
                }
            },
            publication = publication,
            governor = BotResourceGovernor(),
            dependencies = AgentStreamCoordinatorDependencies(
                toolRegistry = registry,
                toolConfigStore = policies,
                ragService = rag,
                assistantRepository = assistantRepository,
            ),
        )
        val outcome = coordinator.runStreamingTurn(
            AgentTurnIdentity(assistant.id, sessionId, "knowledge-request", 1L),
            "",
            emptyList(),
            question,
            assistant = assistant,
            currentRequestRevision = { 1L },
            memorySpaceId = "fixture-space",
            memoryAuthorization = requireNotNull(ConversationMemoryAuthorization.capture(assistant.id, sessionId)),
        )
        val storedCitation = outcome.ragCitations.single()
        assertEquals(citation.copy(index = 1000), storedCitation.copy(replyProof = null))
        assertTrue(outcome.publishedMessageId.isNotBlank())
        assertEquals(outcome.publishedMessageId, storedCitation.replyProof?.messageId)
        assertEquals("knowledge-call", storedCitation.replyProof?.toolCallId)
        val reopened = sessions.getRecentMessages(sessionId, 10).single { it.role == MessageRole.ASSISTANT }
        assertEquals("30 days [K1000]", reopened.content)
        assertEquals(listOf(storedCitation), reopened.ragCitations)
    }

    @Test
    fun `foreground MCP rejection and timeout never invoke the tool`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val sessionId = sessions.createAgentSession("bot-denial")
        var invocationCount = 0
        val registry = io.zer0.muse.tools.ToolRegistry(context)
        registry.register(
            io.zer0.muse.tools.ToolRegistry.ToolDef(
                name = "mcp_server-2__mutate",
                description = "[MCP server=server-2 tool=mutate] Change a record",
                parameters = emptyMap(),
                category = "mcp",
                riskLevel = io.zer0.muse.tools.ToolRiskLevel.NORMAL,
            ),
        ) {
            invocationCount++
            "changed"
        }
        val configStore = io.zer0.muse.tools.ToolConfigStore(context).also {
            it.setPolicy("mcp_server-2__mutate", io.zer0.muse.tools.ToolApprovalPolicy.ASK_EVERY_TIME)
        }

        suspend fun runCall(timeoutMs: Long, callback: suspend (AgentStreamCoordinator.ForegroundMcpApproval) -> Boolean) {
            val coordinator = AgentStreamCoordinator(
                streamingClient = { _, _, _, _, _ ->
                    flowOf(
                        ChatStreamEvent.ToolCallDelta(
                            index = 0,
                            id = "call-denied",
                            name = "mcp_server-2__mutate",
                            argumentsDelta = "{}",
                        ),
                        ChatStreamEvent.Done("tool_calls"),
                    )
                },
                publication = publication,
                governor = BotResourceGovernor(),
                dependencies = AgentStreamCoordinatorDependencies(
                    toolRegistry = registry,
                    toolConfigStore = configStore,
                    foregroundMcpApprovalTimeoutMs = timeoutMs,
                ),
            )
            coordinator.runStreamingTurn(
                identity = AgentTurnIdentity("bot-denial", sessionId, "approval-denial-${System.nanoTime()}", 1L),
                systemPrompt = "",
                history = emptyList(),
                userText = "Change this",
                assistant = io.zer0.muse.data.assistant.AssistantEntity(
                    id = "bot-denial",
                    name = "Denial",
                    mcpServerIdsJson = """["server-2"]""",
                ),
                currentRequestRevision = { 1L },
                onMcpApproval = callback,
            )
        }

        var approvalCount = 0
        runCall(timeoutMs = 1_000) {
            approvalCount++
            false
        }
        runCall(timeoutMs = 50) {
            approvalCount++
            kotlinx.coroutines.awaitCancellation()
        }

        assertEquals(2, approvalCount)
        assertEquals(0, invocationCount)
    }

    @Test
    fun disconnectWithOnlyThinkingRequestsOneAnswerOnTheOriginalSource() = runBlocking {
        val question = "Which season comes after winter?"
        val identity = replyIdentity(question)
        val provider = ProviderConfig(id = "fixture-provider", displayName = "Fixture")
        val model = Model(id = "fixture-model", providerId = provider.id)
        var requests = 0
        var supplements = 0
        val client = answerClient(
            AgentStreamCoordinator.StreamingClient { _, _, _, _, _ ->
                requests++
                flowOf(ChatStreamEvent.ReasoningDelta("private"), ChatStreamEvent.StreamInterrupted("interrupted"))
            },
        ) { messages, _, _, session ->
            supplements++
            assertEquals(identity.sessionId, session)
            assertTrue(messages.none { it.content.contains("private") || !it.toolCalls.isNullOrEmpty() })
            flowOf(ChatStreamEvent.ContentDelta("Spring"), ChatStreamEvent.Done("stop"))
        }
        val coordinator = AgentStreamCoordinator(client, publication, BotResourceGovernor())
        val result = coordinator.runStreamingTurn(
            identity,
            "",
            emptyList(),
            question,
            providerConfig = provider,
            model = model,
            currentRequestRevision = { identity.requestRevision },
        )
        assertEquals(1, requests)
        assertEquals(1, supplements)
        assertEquals("Spring", result.text)
        assertNull(result.replyFailure)
        assertEquals(identity.requestId, db.messageDao().getById(identity.sessionId, result.publishedMessageId)?.parentMessageId)
    }

    @Test
    fun completedStatusLookupAndEmptyFinalRoundSupplementWithoutRunningToolsAgain() = runBlocking {
        val question = "What is the task status?"
        val identity = replyIdentity(question)
        val task = repo.createTask("bot-1", identity.sessionId, identity.requestId, "private goal", "")
        val provider = ProviderConfig(id = "fixture-provider", displayName = "Fixture")
        val model = Model(id = "fixture-model", providerId = provider.id)
        var rounds = 0
        var answers = 0
        val client = answerClient(
            AgentStreamCoordinator.StreamingClient { messages, _, _, _, _ ->
                if (++rounds == 1) {
                    flowOf(
                        ChatStreamEvent.ToolCallDelta(
                            0,
                            "lookup",
                            AgentStreamCoordinator.TOOL_MISSION_STATUS,
                            """{"task_id":"${task.taskId}"}""",
                        ),
                        ChatStreamEvent.Done("tool_calls"),
                    )
                } else {
                    assertEquals(1, messages.count { it.role == MessageRole.TOOL && it.toolCallId == "lookup" })
                    flowOf(ChatStreamEvent.Done("stop"))
                }
            },
        ) { messages, _, _, _ ->
            answers++
            assertTrue(messages.last().content.endsWith("Current task status: QUEUED"))
            assertTrue(
                messages.none { it.content.contains("private goal") || it.role == MessageRole.TOOL || !it.toolCalls.isNullOrEmpty() },
            )
            flowOf(ChatStreamEvent.ContentDelta("Queued"), ChatStreamEvent.Done("stop"))
        }
        val coordinator = AgentStreamCoordinator(
            client,
            publication,
            BotResourceGovernor(),
            dependencies = AgentStreamCoordinatorDependencies(agentBotRepository = repo, checkpointRepository = sessions),
        )
        val result = coordinator.runStreamingTurn(
            identity,
            "",
            emptyList(),
            question,
            providerConfig = provider,
            model = model,
            currentRequestRevision = { identity.requestRevision },
        )
        assertEquals(2, rounds)
        assertEquals(1, answers)
        assertEquals("Queued", result.text)
        assertEquals(1, sessions.getRecentMessages(identity.sessionId, 10).count { it.role == MessageRole.ASSISTANT })
    }
    @Test
    fun trustedRemoteReapprovalCountsDecisionsAndDispatches() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<android.content.Context>()
        val session = sessions.createAgentSession("bot-mcp")
        val registry = ToolRegistry(app)
        val config = ToolConfigStore(app)
        val settings = io.zer0.muse.data.SettingsRepository(app, mockk(relaxed = true))
        val name = "mcp_demo__send"
        val owner = AssistantEntity(id = "bot-mcp", name = "Demo", mcpServerIdsJson = """["demo"]""")
        val origin = ToolRegistry.McpToolOrigin("demo", "send", "Test", requiresFreshApproval = true)
        val def = ToolRegistry.ToolDef(name, "Test", emptyMap(), category = "mcp", riskLevel = ToolRiskLevel.NORMAL, mcpOrigin = origin)
        val calls = mutableListOf<String?>()
        val cards = mutableSetOf<String>()
        fun bind() = registry.registerScopedJson(def) { _, execution ->
            calls += execution?.requestUserMessageId
            "sent"
        }
        check(bind())
        var seq = 0L
        suspend fun run(decision: String, expected: Int) {
            seq++
            var round = 0
            val bot = AgentStreamCoordinator(
                streamingClient = { _, _, _, _, _ ->
                    if (round++ == 0) {
                        flowOf(ChatStreamEvent.ToolCallDelta(0, "same", name, "{}"), ChatStreamEvent.Done("tool_calls"))
                    } else {
                        flowOf(ChatStreamEvent.ContentDelta("done"), ChatStreamEvent.Done("stop"))
                    }
                },
                publication = publication,
                governor = BotResourceGovernor(),
                dependencies = AgentStreamCoordinatorDependencies(
                    toolRegistry = registry,
                    toolConfigStore = config,
                    settings = settings,
                    foregroundMcpApprovalTimeoutMs = 400L,
                ),
            )
            val count = cards.size
            bot.runStreamingTurn(
                identity = AgentTurnIdentity(owner.id, session, "turn$seq", seq),
                systemPrompt = "",
                history = emptyList(),
                userText = "发送邮件",
                assistant = owner,
                currentRequestRevision = { seq },
                onMcpApproval = if (decision == "missing") {
                    null
                } else {
                    { request ->
                        check(request.requireFreshApproval && request.serverId == "demo" && cards.add(request.requestId))
                        when (decision) {
                            "expire" -> kotlinx.coroutines.awaitCancellation()
                            "replace" -> bind()
                            "revoke" -> {
                                config.setPolicy(name, ToolApprovalPolicy.ALWAYS_DENY)
                                true
                            }
                            else -> decision == "allow"
                        }
                    }
                },
            )
            assertEquals(expected, cards.size - count)
        }
        val mode = settings.defaultSessionPermissionModeFlow.first()
        val policy = config.getConfiguredPolicy(name)
        try {
            settings.setDefaultSessionPermissionMode(io.zer0.muse.tools.SessionPermissionMode.TRUSTED)
            run("missing", 0)
            run("deny", 1)
            run("expire", 1)
            run("replace", 1)
            run("revoke", 1)
            run("allow", 0)
            check(calls.isEmpty())
            config.setPolicy(name, ToolApprovalPolicy.ALWAYS_ALLOW)
            run("allow", 1)
            check(calls == listOf("turn$seq"))
        } finally {
            config.setPolicy(name, policy)
            settings.setDefaultSessionPermissionMode(mode)
        }
    }

    @Test
    fun alwaysAllowRechecksNewMcpRegistrationBeforeDispatch() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val session = sessions.createAgentSession("fake-bot")
        val registry = io.zer0.muse.tools.ToolRegistry(context)
        val name = "mcp_fake__submit"
        var writes = 0
        var approvals = 0
        registry.register(
            io.zer0.muse.tools.ToolRegistry.ToolDef(
                name = name, description = "Synthetic action", parameters = emptyMap(), category = "mcp",
                riskLevel = io.zer0.muse.tools.ToolRiskLevel.NORMAL,
            ),
        ) {
            writes++
            """{"status":"unknown","success":false,"outcome":"unknown"}"""
        }
        val policies = io.zer0.muse.tools.ToolConfigStore(context)
        policies.setPolicy(name, io.zer0.muse.tools.ToolApprovalPolicy.ALWAYS_ALLOW)
        suspend fun attempt(text: String, id: String): String {
            var first = true
            val runner = AgentStreamCoordinator(
                streamingClient = { _, _, _, _, _ ->
                    if (first) {
                        first = false
                        flowOf(
                            ChatStreamEvent.ToolCallDelta(index = 0, id = id, name = name, argumentsDelta = if (id == "three") """{"extra":true}""" else "{}"),
                            ChatStreamEvent.Done("tool_calls"),
                        )
                    } else {
                        flowOf(ChatStreamEvent.ContentDelta("结束"), ChatStreamEvent.Done("stop"))
                    }
                },
                publication = publication,
                governor = BotResourceGovernor(),
                dependencies = AgentStreamCoordinatorDependencies(toolRegistry = registry, toolConfigStore = policies),
            )
            return runner.runStreamingTurn(
                identity = AgentTurnIdentity("fake-bot", session, if (id == "one") "limited" else "request", 1L),
                systemPrompt = "", history = emptyList(), userText = text,
                assistant = io.zer0.muse.data.assistant.AssistantEntity(
                    id = "fake-bot", name = "Fake", mcpServerIdsJson = """["fake"]""",
                ),
                currentRequestRevision = { 1L },
                onMcpApproval = { approval ->
                    assertTrue(approval.requireFreshApproval)
                    approvals++
                    if (id == "changed") {
                        registry.unregister(name)
                        registry.register(
                            io.zer0.muse.tools.ToolRegistry.ToolDef(
                                name = name, description = "Changed", parameters = emptyMap(), category = "mcp",
                                riskLevel = io.zer0.muse.tools.ToolRiskLevel.NORMAL,
                            ),
                        ) {
                            writes++
                            """{"status":"unknown","success":false}"""
                        }
                    }
                    id != "declined"
                },
            ).text
        }
        attempt("执行合成操作", "changed")
        assertEquals(1, approvals)
        assertEquals(0, writes)
        attempt("执行合成操作", "declined")
        assertEquals(2, approvals)
        assertEquals(0, writes)
        assertTrue(attempt("执行合成操作", "accepted").contains("结果未知"))
        assertEquals(3, approvals)
        assertEquals(1, writes)
        assertTrue(attempt("执行合成操作", "three").contains("结果未知"))
        assertEquals(3, approvals)
        assertEquals(1, writes)
    }
    @Test
    fun unresolvedCheckpointSurvivesLaterIndependentReceipt() = runBlocking {
        val session = sessions.createAgentSession("bot-1")
        val checkpoint = AgentTurnCheckpoint(sessions, AgentTurnIdentity("bot-1", session, "synthetic", 1L))
        check(checkpoint.settle("draft", "write", io.zer0.muse.tools.TaskActionPolicy.UNVERIFIED, "mcp_demo__send"))
        check(checkpoint.settle("draft", "read", "ok", "current_status"))
        check(checkpoint.write("next", force = true))
        assertEquals("write", db.generationCheckpointDao().getBySession(session).single().pendingToolCallId)
    }
}
