package io.zer0.muse.tools

import android.content.Context
import io.zer0.ai.ChatService
import io.zer0.ai.core.ChatStreamEvent
import io.zer0.ai.core.Model
import io.zer0.ai.core.ModelAbility
import io.zer0.ai.core.ToolDefinition
import io.zer0.muse.schedule.ChatGenerationManager
import io.zer0.muse.ui.chat.ChatGenerationState
import io.zer0.muse.ui.chat.ChatSessionState
import io.zer0.muse.ui.chat.ChatStateStore
import io.zer0.muse.ui.chat.ChatToolLoopHostBridge
import io.zer0.muse.ui.chat.ChatToolLoopRunner
import io.zer0.muse.ui.chat.ChatViewModel
import io.zer0.muse.ui.chat.StreamRunState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.ReasoningLevel
import io.zer0.ai.core.ToolCall
import io.zer0.ai.core.ToolCallSanitizer
import io.zer0.ai.core.UIMessage
import io.zer0.muse.R
import io.zer0.muse.chat.PendingToolCallStore
import io.zer0.muse.data.SecureKeyCipher
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.chat.ConversationTree
import io.zer0.muse.data.chat.rewrite.MessageCommit
import io.zer0.muse.data.chat.rewrite.MessageCommitResult
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.data.skill.SkillRepository
import io.zer0.muse.ui.chat.ChatErrorType
import io.zer0.muse.ui.chat.ChatStateAccessor
import io.zer0.muse.ui.chat.ChatTaskCardCoordinator
import io.zer0.muse.ui.chat.ChatUiState
import io.zer0.muse.ui.chat.InMemoryChatStateAccessor
import io.zer0.muse.ui.taskcard.TaskStepStatus
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.max
import kotlin.uuid.Uuid

/**
 * R-TEST-10: ToolOrchestrator 工具执行真实路径测试。
 *
 * 覆盖工具回填、执行预算、审批、超时与并行执行。
 * 通过 mock ToolRegistry + fake ToolLoopHost 注入,不依赖 ChatViewModel。
 */
class ToolOrchestratorRunLoopTest {
    @get:Rule val files = TemporaryFolder()
    private val checkpointField = PendingToolCallStore::class.java.getDeclaredField("fileRef").apply { isAccessible = true }
    private var priorCheckpoint: File? = null
    private lateinit var priorCipher: SecureKeyCipher

    private lateinit var registry: ToolRegistry
    private lateinit var skillRepository: SkillRepository
    private lateinit var skillExecutor: SkillExecutor
    private lateinit var assistantRepository: AssistantRepository
    private lateinit var sessionRepository: SessionRepository
    private lateinit var context: Context
    private lateinit var accessor: ChatStateAccessor
    private lateinit var coordinator: ChatTaskCardCoordinator

    @Before
    fun setUp() {
        registry = mockk(relaxed = true)
        coEvery { registry.screenAutomationBlock(any()) } coAnswers { callOriginal() }
        skillRepository = mockk(relaxed = true)
        skillExecutor = mockk(relaxed = true)
        every { skillExecutor.getActivePlans() } returns emptyMap()
        assistantRepository = mockk(relaxed = true)
        sessionRepository = mockk(relaxed = true)
        context = mockk(relaxed = true)
        priorCheckpoint = checkpointField.get(PendingToolCallStore) as? File
        priorCipher = PendingToolCallStore.persistenceCipher
        every { context.applicationContext } returns context
        every { context.filesDir } returns files.root
        PendingToolCallStore.persistenceCipher = mockk {
            coEvery { encrypt(any()) } answers { "fixture:" + firstArg<String>().reversed() }
            coEvery { decryptOrNull(any()) } answers { firstArg<String>().removePrefix("fixture:").reversed() }
        }
        PendingToolCallStore.init(context)
        every { context.getString(R.string.tool_budget_round_limit, any()) } returns "Reached the tool round limit."
        every { context.getString(R.string.tool_budget_call_limit) } returns "Reached the tool call limit for this reply."
        every { context.getString(R.string.tool_budget_call_skipped, any()) } returns "Tool skipped after reaching the call limit."

        val snapshot = mockk<ChatUiState>(relaxed = true)
        every { snapshot.isAgentMode } returns false
        every { snapshot.currentSessionId } returns "session-1"
        every { snapshot.agentSessionId } returns null
        accessor = mockk(relaxed = true)
        every { accessor.snapshot } returns snapshot

        coordinator = mockk(relaxed = true)
        // P5-6: mock 必须复用生产判定器 ToolResultJudge.isSuccess(20+ 失败前缀),
        // 不能用「只认 error/[超时]」的弱替身,否则测试与生产判定漂移。
        every { coordinator.isToolResultSuccess(any()) } answers {
            ToolResultJudge.isSuccess(firstArg())
        }
        every {
            coordinator.markTaskStepRunningIfNotPaused(any(), any(), any(), any())
        } returns true
    }

    @After
    fun restoreCheckpointStore() {
        PendingToolCallStore.persistenceCipher = priorCipher
        checkpointField.set(PendingToolCallStore, priorCheckpoint)
    }

    private fun orchestrator(
        timeoutMs: Long = 120_000L,
        parallelReadOnlyToolsEnabled: Boolean = true,
        executionLimits: ToolExecutionLimits = ToolExecutionLimits(),
    ) = ToolOrchestrator(
        toolRegistry = registry,
        skillRepository = skillRepository,
        skillExecutor = skillExecutor,
        assistantRepository = assistantRepository,
        sessionRepository = sessionRepository,
        context = context,
        toolTimeoutMs = timeoutMs,
        parallelReadOnlyToolsEnabled = parallelReadOnlyToolsEnabled,
        executionLimits = executionLimits,
    )

    private fun params(maxRounds: Int = 5, allowToolExecution: Boolean = true) = ToolLoopParams(
        sessionId = "session-1",
        initialAssistantId = Uuid.random(),
        baseHistorySize = 0,
        maxRounds = maxRounds,
        tools = emptyList(),
        skillMap = emptyMap(),
        model = null,
        providerConfig = null,
        temperature = null,
        maxTokens = null,
        reasoningLevel = ReasoningLevel.OFF,
        allowToolExecution = allowToolExecution,
    )

    private fun toolRound(toolCalls: List<ToolCall>): StreamRoundResult.Success = StreamRoundResult.Success(
        assistantMessage = UIMessage(
            role = MessageRole.ASSISTANT,
            content = "",
            toolCalls = toolCalls,
        ),
        hasToolCalls = toolCalls.isNotEmpty(),
        contentLength = 0,
        firstTokenTime = 0L,
    )

    private fun finalRound(): StreamRoundResult.Success = StreamRoundResult.Success(
        assistantMessage = UIMessage(role = MessageRole.ASSISTANT, content = "done"),
        hasToolCalls = false,
        contentLength = 0,
        firstTokenTime = 0L,
    )

    /** 参数被输出上限截断的一轮:assistant 带 toolCalls,但那些 arguments 是残缺 JSON。 */
    private fun truncatedToolRound(toolCalls: List<ToolCall>): StreamRoundResult.Success = StreamRoundResult.Success(
        assistantMessage = UIMessage(
            role = MessageRole.ASSISTANT,
            content = "",
            toolCalls = toolCalls,
        ),
        hasToolCalls = toolCalls.isNotEmpty(),
        contentLength = 0,
        firstTokenTime = 0L,
        toolCallsTruncated = true,
    )

    private class FakeToolLoopHost(
        private val results: ArrayDeque<StreamRoundResult>,
        private val decision: ToolApprovalState = ToolApprovalState.Auto,
        private val requiresUserApproval: Boolean = false,
        private val onApproval: (String) -> Unit = {},
    ) : ToolLoopHost {
        val calls = mutableListOf<StreamRoundParams>()

        override suspend fun streamRound(params: StreamRoundParams): StreamRoundResult {
            calls += params
            return results.removeFirst()
        }

        override suspend fun requestToolApproval(
            toolName: String,
            toolCallId: String,
            argsPreview: String,
            args: Map<String, Any?>,
        ): ToolApprovalState {
            onApproval(toolCallId)
            return decision
        }

        override suspend fun requestToolApproval(
            toolName: String,
            toolCallId: String,
            argsPreview: String,
            args: Map<String, Any?>,
            onWaitingForUser: suspend () -> Unit,
        ): ToolApprovalState {
            if (requiresUserApproval) onWaitingForUser()
            return requestToolApproval(toolName, toolCallId, argsPreview, args)
        }

        override fun onToolLoopError(type: ChatErrorType, message: String, recoverable: Boolean) = Unit
    }

    @Test
    fun progressOnlyOpeningKeepsTheGenerationAndDoesNotFakeAToolReceipt() = runBlocking {
        val opening = finalRound().copy(continueAfterOpening = true)
        val host = FakeToolLoopHost(ArrayDeque(listOf(opening, finalRound())))
        val result = orchestrator().runLoop(params(), mutableListOf(), host, accessor, coordinator)
        assertEquals(2, host.calls.size)
        assertEquals(host.calls.first().currentAssistantId, host.calls.last().currentAssistantId)
        assertTrue(host.calls.last().history.isEmpty())
        assertEquals(0, result.totalToolCallCount)
        val repeated = FakeToolLoopHost(ArrayDeque(listOf(opening, opening)))
        orchestrator().runLoop(params(), mutableListOf(), repeated, accessor, coordinator)
        assertEquals(2, repeated.calls.size)
        for (p in listOf(params(allowToolExecution = false), params(maxRounds = 1), params().copy(initialBuilderContent = "resume"))) {
            val stopped = FakeToolLoopHost(ArrayDeque(listOf(opening)))
            orchestrator().runLoop(p, mutableListOf(), stopped, accessor, coordinator)
            assertEquals(1, stopped.calls.size)
        }
    }

    @Test
    fun ordinaryRemoteReapprovalRequiresALiveDecisionAndCurrentRegistration() = runBlocking {
        registry = ToolRegistry(context)
        val name = "mcp_demo__send"
        val origin = ToolRegistry.McpToolOrigin("demo", "send", "Test", requiresFreshApproval = true)
        val def = ToolRegistry.ToolDef(name, "Test", emptyMap(), category = "mcp", riskLevel = ToolRiskLevel.NORMAL, mcpOrigin = origin)
        val writes = mutableListOf<String?>()
        fun register() = registry.registerScopedJson(def) { _, execution ->
            writes += execution?.requestUserMessageId
            "sent"
        }
        check(register())
        var sequence = 0
        suspend fun turn(decision: ToolApprovalState, wait: Boolean = true, replace: Boolean = false, active: Boolean = true) {
            val registered = registry.captureDefinitions()
            val snap = RouteTable.snapshot(registered.definitions, emptyList(), registered.registrations)
            val execution = ToolExecutionContext(
                "main",
                "work",
                "default",
                "session-1",
                requestUserMessageId = "turn" + ++sequence,
                toolPkgSourceCurrent = { active },
            )
            val p = params().copy(toolExecutionContext = execution, tools = snap.definitions, routeSnapshot = snap)
            var count = 0
            val host = FakeToolLoopHost(
                ArrayDeque(listOf(toolRound(listOf(ToolCall("call$sequence", name, "{}"))), finalRound())),
                decision,
                wait,
            ) {
                count++
                if (replace) check(register())
            }
            orchestrator().runLoop(p, mutableListOf(), host, accessor, coordinator)
            assertEquals(1, count)
        }
        turn(ToolApprovalState.Auto, wait = false)
        turn(ToolApprovalState.Approved(), wait = false)
        turn(ToolApprovalState.Approved(mapOf("target" to "different")))
        turn(ToolApprovalState.Denied(source = DenySource.TIMEOUT))
        turn(ToolApprovalState.Denied(source = DenySource.CANCELLED))
        turn(ToolApprovalState.Approved(), replace = true)
        turn(ToolApprovalState.Approved(), active = false)
        check(writes.isEmpty())
        turn(ToolApprovalState.Approved())
        check(writes == listOf("turn$sequence"))
    }

    @Test
    fun ordinaryChatReportsOnlyApprovedAndVerifiedMemoryWrites() = runBlocking {
        every { context.getString(R.string.common_done) } returns "verified"
        every { context.getString(R.string.agent_history_denied) } returns "declined"
        every { context.getString(R.string.memory_hub_add_cd) } returns "save"
        val name = "save_memory"
        val args = """{"content":"合成事实"}"""
        val execution = ToolExecutionContext("main", "work", "default", "session-1", memoryUserText = "记住合成事实")
        coEvery { registry.executeFromJson(name, args, any()) } returns "Saved to long-term memory (id: 7)."
        for (allow in listOf(false, true)) {
            val decision = if (allow) ToolApprovalState.Approved() else ToolApprovalState.Denied("declined", source = DenySource.USER)
            val host = FakeToolLoopHost(
                ArrayDeque(listOf(toolRound(listOf(ToolCall("memory$allow", name, args))), finalRound())),
                decision,
                requiresUserApproval = true,
            )
            val current = params().copy(toolExecutionContext = execution)
            val result = orchestrator().runLoop(current, mutableListOf(), host, accessor, coordinator)
            val text = checkNotNull(result.finalAssistantMessage).content
            assertTrue(text, if (allow) "verified" in text && "7" in text else "declined" in text && "verified" !in text)
        }
        coVerify(exactly = 1) { registry.executeFromJson(name, args, any()) }
    }

    @Test
    fun ordinaryRunnerSuppressesUnexpectedToolCallsFromATextOnlyModel() = runBlocking {
        registry = ToolRegistry(context)
        val counter = AtomicInteger()
        val callable = "calculator"
        val writeTools = listOf("write_file", "mcp_fixture__write")
        val candidates = listOf(callable) + writeTools
        for (name in candidates) {
            check(registry.registerScopedJson(ToolRegistry.ToolDef(name, name, emptyMap(), riskLevel = ToolRiskLevel.SAFE)) { _, _ ->
                counter.incrementAndGet()
                "ok"
            })
        }
        val registered = registry.captureDefinitions()
        val snapshot = RouteTable.snapshot(registered.definitions, emptyList(), registered.registrations)
        val chat = mockk<ChatToolLoopHostBridge>(relaxed = true)
        val store = ChatStateStore()
        val modelService = mockk<ChatService>()
        val manager = mockk<ChatGenerationManager>(relaxed = true)
        every { chat.stateStore } returns store
        every { chat.generationState } returns ChatGenerationState()
        every { chat.chatService } returns modelService
        every { chat.chatGenerationManager } returns manager
        every { chat.appContext } returns context
        every { chat.sessionRepository } returns sessionRepository
        every { chat.messageCommit } returns MessageCommit(sessionRepository)
        coEvery { sessionRepository.commitConversationMessage(any()) } returns MessageCommitResult.Committed
        every { chat.accessor } returns accessor
        every { chat.taskCardCoordinator } returns coordinator
        every { chat.toolOrchestrator } returns orchestrator()
        every { chat.currentSessionIdForApproval() } returns "session-1"
        every { chat.streamFlushIntervalMs(any()) } answers { ChatViewModel.streamFlushIntervalMs(firstArg<Int>()) }
        every { chat.collectStickyToolNames(any()) } returns emptySet()
        every { chat.sessionPermissionStore.allowedToolsThisSession(any()) } returns candidates.toSet()
        every { chat.updateAssistant(any(), any(), any(), any(), any(), any()) } answers {
            val id = firstArg<Uuid>()
            val content = secondArg<String>()
            store.messages.update { messages -> messages.map { if (it.id == id) it.copy(content = content) else it } }
        }
        coEvery { chat.settings.getToolLoopMaxRounds() } returns 3
        coEvery { chat.requestToolApprovalForSession(any(), any(), any(), any(), any(), any()) } returns ToolApprovalState.Auto
        coEvery { chat.mayDispatchDeviceTool("session-1", callable, any(), ToolApprovalState.Auto) } returns true

        for (toolCapable in listOf(false, true)) {
            val user = UIMessage(role = MessageRole.USER, content = "Use the calculator to add one and two.")
            val reply = UIMessage(role = MessageRole.ASSISTANT, content = "", parentGroupId = user.id.toString())
            val ui = ChatUiState(sessionState = ChatSessionState(currentSessionId = "session-1"))
            val state = StreamRunState("session-1", reply.id, false, ui, listOf(user), "test-space").apply {
                effectiveModel = Model("fixture", providerId = "fixture", abilities = if (toolCapable) setOf(ModelAbility.TOOL) else emptySet())
                conversationHistory = mutableListOf(user)
                routeSnapshot = snapshot
                tools = snapshot.definitions
            }
            store.state.value = ui.copy(
                streamState = ui.streamState.copy(replyProcessGenerationId = state.generationIdentity.generationId),
            )
            store.messages.value = listOf(user, reply)
            every { manager.activeGenerations } returns MutableStateFlow(
                mapOf(
                    "session-1" to ChatGenerationManager.ActiveGeneration(
                        "session-1", reply.id.toString(), "Fixture", state.generationIdentity.generationId, state.turnId,
                    ),
                ),
            )
            val requests = mutableListOf<Pair<List<String>, String?>>()
            coEvery {
                modelService.streamChat(
                    any(), any(), any(), any(), any(), any(), any(), any(), any(), any(),
                    any(), any(), any(), any(), any(), any(), any(), any(), any(),
                )
            } coAnswers {
                requests += arg<List<ToolDefinition>>(4).map { it.name } to arg<String?>(5)
                when (requests.size) {
                    1 -> {
                        val returned = if (toolCapable) listOf(callable) else candidates + "save_memory"
                        flowOf(
                            *returned.mapIndexed { index, name -> ChatStreamEvent.ToolCallDelta(index, "call-$index", name, "{}") }.toTypedArray(),
                            ChatStreamEvent.Done("tool_calls"),
                        )
                    }
                    2 -> flowOf(ChatStreamEvent.ContentDelta("One plus two is three."), ChatStreamEvent.Done("stop"))
                    else -> error("Unexpected provider request after the final reply")
                }
            }

            // Keep the timeout on the test thread even if a runner child stops suspending.
            val completed = withTimeout(10_000L) {
                withContext(Dispatchers.Default) {
                    // Shadow writes are children of this run and finish before the next fixture.
                    val runScope = this
                    every { chat.coroutineScope } returns runScope
                    ChatToolLoopRunner(chat).run(state)
                }
            }
            assertTrue(completed)
            assertEquals(2, requests.size)
            val first = requests.first()
            if (toolCapable) {
                assertTrue(callable in first.first)
                assertEquals(1, counter.get())
            } else {
                assertEquals(emptyList<String>() to "none", first)
                assertEquals(0, counter.get())
                coVerify(exactly = 0) { chat.requestToolApprovalForSession(any(), any(), any(), any(), any(), any()) }
            }
        }
    }

    @Test
    fun providerFilterDoesNotFallbackToAnotherSearch() = runBlocking {
        val blocked = StreamRoundResult.Error(ChatErrorType.MODEL_ERROR, "filtered", providerBlocked = true)
        val host = FakeToolLoopHost(ArrayDeque(listOf(blocked, finalRound())))
        val result = orchestrator().runLoop(params().copy(nativeWebSearch = true), mutableListOf(), host, accessor, coordinator)
        assertFalse(result.success)
        assertTrue(result.error?.providerBlocked == true)
        assertEquals(1, host.calls.size)
    }

    @Test
    fun `calculator result is appended to history and loop completes`() = runBlocking {
        val host = FakeToolLoopHost(
            ArrayDeque(
                listOf(
                    toolRound(listOf(ToolCall("c1", "calculator", """{"expression":"1+2"}"""))),
                    finalRound(),
                ),
            ),
        )
        coEvery { registry.executeFromJson("calculator", any()) } coAnswers { "3" }

        val history = mutableListOf<UIMessage>()
        val result = orchestrator().runLoop(params(), history, host, accessor, coordinator)

        assertTrue(result.success)
        assertEquals(ToolLoopTerminationReason.COMPLETED, result.terminationReason)
        assertEquals(1, result.totalToolCallCount)
        assertEquals(1, history.count { it.role == MessageRole.TOOL })
        assertTrue(history.any { it.role == MessageRole.TOOL && it.content == "3" })
        coVerify(exactly = 1) { skillExecutor.clearSearchTurn(match { it.startsWith("session-1/") }) }
    }

    @Test
    fun `a reused reply follows its tool cards while its final text is streaming`() = runBlocking {
        val runParams = params().copy(reuseReplyAcrossToolRounds = true)
        val question = UIMessage(role = MessageRole.USER, content = "Calculate two results")
        val reply = UIMessage(id = runParams.initialAssistantId, role = MessageRole.ASSISTANT, content = "")
        var messages = listOf(question, reply)
        every { accessor.updateMessages(any()) } answers {
            messages = firstArg<(List<UIMessage>) -> List<UIMessage>>()(messages)
        }
        coEvery { registry.executeFromJson("calculator", any()) } coAnswers {
            if (secondArg<String>().contains("1+2")) "3" else "Error: invalid expression"
        }
        val tools = listOf(
            ToolCall("success", "calculator", """{"expression":"1+2"}"""),
            ToolCall("failure", "calculator", """{"expression":"("}"""),
        )
        val answer = reply.copy(content = "The first result is three.", mood = "Vibe: calm")
        val host = object : ToolLoopHost {
            override suspend fun streamRound(params: StreamRoundParams): StreamRoundResult {
                if (params.round == 1) return toolRound(tools)
                assertEquals(reply.id, params.currentAssistantId)
                accessor.updateMessages { list -> list.map { if (it.id == reply.id) answer else it } }
                val cards = messages.filter { it.toolCallInfo != null }
                assertEquals(setOf(true, false), cards.map { it.toolCallInfo?.isSuccess }.toSet())
                assertEquals(2, cards.map { it.id }.toSet().size)
                assertTrue(cards.all { it.parentMessageId == reply.id.toString() })
                assertEquals(listOf(question.id) + cards.map { it.id } + reply.id, messages.map { it.id })
                assertEquals(messages.map { it.id }, ConversationTree.build(messages).displayMessages.map { it.id })
                return finalRound().copy(assistantMessage = answer)
            }

            override suspend fun requestToolApproval(toolName: String, toolCallId: String, argsPreview: String, args: Map<String, Any?>) =
                ToolApprovalState.Approved()

            override fun onToolLoopError(type: ChatErrorType, message: String, recoverable: Boolean) = Unit
        }

        val result = orchestrator().runLoop(runParams, mutableListOf(question), host, accessor, coordinator)

        assertTrue(result.success)
        assertEquals(answer, result.finalAssistantMessage)
    }

    @Test
    fun `paused tool execution skips side effects and still requests final response`() = runBlocking {
        val executions = AtomicInteger(0)
        val host = FakeToolLoopHost(
            ArrayDeque(
                listOf(
                    toolRound(listOf(ToolCall("paused-1", "calculator", """{"expression":"1+2"}"""))),
                    finalRound(),
                ),
            ),
        )
        coEvery { registry.executeFromJson("calculator", any()) } coAnswers {
            executions.incrementAndGet()
            "must not run"
        }

        val history = mutableListOf<UIMessage>()
        val result = orchestrator().runLoop(
            params(allowToolExecution = false),
            history,
            host,
            accessor,
            coordinator,
        )

        assertTrue(result.success)
        assertEquals(0, executions.get())
        assertTrue(host.calls.last().forceFinalResponse)
        assertTrue(history.any { it.role == MessageRole.TOOL && it.content.contains("tool_execution_paused") })
    }

    @Test
    fun `single paused pending tool skips side effects after approval`() = runBlocking {
        val executions = AtomicInteger(0)
        val assistantId = Uuid.random()
        val uiAccessor = InMemoryChatStateAccessor()
        val realCoordinator = ChatTaskCardCoordinator(uiAccessor, registry)
        val host =
            FakeToolLoopHost(
                ArrayDeque(
                    listOf(
                        toolRound(listOf(ToolCall("paused-single", "calculator", """{"expression":"1+2"}"""))),
                        finalRound(),
                    ),
                ),
            ) { toolCallId ->
                assertEquals("paused-single", toolCallId)
                realCoordinator.toggleTaskStepPause(assistantId.toString(), "${assistantId}_0")
            }
        coEvery { registry.executeFromJson("calculator", any()) } coAnswers {
            executions.incrementAndGet()
            "must not run"
        }

        val history = mutableListOf<UIMessage>()
        val result =
            orchestrator().runLoop(
                params().copy(initialAssistantId = assistantId),
                history,
                host,
                uiAccessor,
                realCoordinator,
            )

        assertTrue(result.success)
        assertEquals(0, executions.get())
        assertTrue(history.any { it.role == MessageRole.TOOL && it.content.contains("tool_execution_paused") })
        assertEquals(TaskStepStatus.CANCELLED, uiAccessor.snapshot.taskCards.getValue(assistantId.toString()).steps.single().status)
        assertTrue(
            uiAccessor.snapshot.taskCards.getValue(assistantId.toString()).steps.single().result.contains("已暂停"),
        )
    }

    @Test
    fun `web search result is collected as citation url`() = runBlocking {
        val host = FakeToolLoopHost(
            ArrayDeque(
                listOf(
                    toolRound(listOf(ToolCall("w1", "web_search", """{"q":"kotlin"}"""))),
                    finalRound(),
                ),
            ),
        )
        coEvery { registry.executeFromJson("web_search", any()) } coAnswers { "URL: https://example.com/result" }

        val history = mutableListOf<UIMessage>()
        val result = orchestrator().runLoop(params(), history, host, accessor, coordinator)

        assertTrue(result.success)
        assertEquals(listOf("https://example.com/result"), result.citationUrls)
        assertTrue(history.any { it.role == MessageRole.TOOL })
    }

    @Test
    fun `tool timeout terminates execution with timeout message`() = runBlocking {
        val host = FakeToolLoopHost(
            ArrayDeque(
                listOf(
                    toolRound(listOf(ToolCall("t1", "calculator", """{"expression":"1"}"""))),
                    finalRound(),
                ),
            ),
        )
        coEvery { registry.executeFromJson("calculator", any()) } coAnswers {
            delay(500)
            "too late"
        }

        val history = mutableListOf<UIMessage>()
        val result = orchestrator(timeoutMs = 20L).runLoop(params(), history, host, accessor, coordinator)

        assertTrue(result.success)
        val toolMessage = history.first { it.role == MessageRole.TOOL }
        assertTrue(toolMessage.content.startsWith("[超时]"))
        assertTrue(toolMessage.content.contains("calculator"))
    }

    @Test
    fun `independent MCP call executes after three script failures`() = runBlocking {
        every { registry.parseArgumentsLenient(any()) } answers { parseToolArguments(firstArg<String>()) }
        val scripts = listOf("execute_javascript", "execute_node_script", "execute_python_script")
        val failedCalls = scripts.mapIndexed { i, tool ->
            ToolCall("script-$i", tool, """{"code":"fixture-$i"}""")
        }
        val mcpCall = ToolCall("mcp-list", "mcp_mgmt_list", "{}")
        failedCalls.forEach { call ->
            coEvery { registry.executeFromJson(call.name, call.arguments, any()) } coAnswers {
                // The mock rejects the fixture arguments before invoking a script handler.
                val receipt = checkNotNull(currentCoroutineContext()[ToolResultSemantics.Capture])
                check(receipt.toolName == call.name)
                receipt.outcome = ToolResultSemantics.Verdict.NOT_DISPATCHED
                """{"result":"","logs":[],"error":"invalid fixture arguments"}"""
            }
        }
        coEvery { registry.executeFromJson("mcp_mgmt_list", "{}", any()) } returns """{"servers":[]}"""
        val requests = listOf(
            failedCalls.map { toolRound(listOf(it)) } + toolRound(listOf(mcpCall)),
            listOf(toolRound(failedCalls + mcpCall)),
        )
        for ((index, rounds) in requests.withIndex()) {
            val sessionId = "script-mcp-session-$index"
            every { accessor.snapshot.currentSessionId } returns sessionId
            val host = FakeToolLoopHost(ArrayDeque(rounds + finalRound()))
            val approvals = mutableSetOf<String>()
            val approvalHost = object : ToolLoopHost by host {
                override suspend fun requestToolApproval(
                    toolName: String,
                    toolCallId: String,
                    argsPreview: String,
                    args: Map<String, Any?>,
                    onWaitingForUser: suspend () -> Unit,
                ): ToolApprovalState {
                    if (toolName == mcpCall.name && toolCallId == mcpCall.id) return ToolApprovalState.Auto
                    val call = failedCalls.single { it.name == toolName && it.id == toolCallId }
                    assertEquals(toolArgsToMap(parseToolArguments(call.arguments)), args)
                    assertTrue(approvals.add(toolCallId))
                    onWaitingForUser()
                    return ToolApprovalState.Approved()
                }
            }
            val history = mutableListOf<UIMessage>()
            // The serial and batched cases are independent chats and can reuse synthetic provider call IDs.
            val result = orchestrator().runLoop(
                params().copy(
                    sessionId = sessionId,
                    turnId = "script-mcp-$index",
                    toolExecutionContext = ToolExecutionContext(
                        scope = "main",
                        spaceId = "fixture",
                        assistantId = "default",
                        sessionId = sessionId,
                        requestUserMessageId = "script-mcp-request-$index",
                        toolPkgSourceCurrent = { accessor.snapshot.currentSessionId == sessionId },
                    ),
                ),
                history,
                approvalHost,
                accessor,
                coordinator,
            )

            assertTrue(result.success)
            assertEquals(ToolLoopTerminationReason.COMPLETED, result.terminationReason)
            assertTrue(host.calls.none { it.forceFinalResponse })
            assertEquals(listOf("FAILED", "FAILED", "FAILED", "SUCCESS"), result.toolRounds.map { it.status })
            assertEquals("""{"servers":[]}""", history.single { it.toolCallId == mcpCall.id }.content)
            assertEquals(failedCalls.map { it.id }.toSet(), approvals)
        }
        failedCalls.forEach { call ->
            coVerify(exactly = 2) { registry.executeFromJson(call.name, call.arguments, any()) }
        }
        coVerify(exactly = 2) { registry.executeFromJson("mcp_mgmt_list", "{}", any()) }
    }

    @Test
    fun `repeated identical successful rounds stop as no progress`() = runBlocking {
        val repeated = List(12) { i -> toolRound(listOf(ToolCall("same-$i", "calculator", """{"expression":"1"}"""))) }
        val host = FakeToolLoopHost(ArrayDeque(repeated + finalRound()))
        coEvery { registry.executeFromJson("calculator", any()) } returns "ok"

        val history = mutableListOf<UIMessage>()
        val result = orchestrator().runLoop(params(maxRounds = 0), history, host, accessor, coordinator)

        assertFalse(result.success)
        assertEquals(ToolLoopTerminationReason.NO_PROGRESS, result.terminationReason)
        assertEquals(ToolProgressTracker.DEFAULT_STOP_THRESHOLD + 1, result.round)
    }

    @Test
    fun `round limit exit reports ROUND_LIMIT failure`() = runBlocking {
        val host = FakeToolLoopHost(
            ArrayDeque(
                listOf(
                    toolRound(listOf(ToolCall("r1", "calculator", """{"expression":"1"}"""))),
                    toolRound(listOf(ToolCall("r2", "calculator", """{"expression":"2"}"""))),
                ),
            ),
        )
        coEvery { registry.executeFromJson("calculator", any()) } coAnswers { "ok" }

        val history = mutableListOf<UIMessage>()
        val result = orchestrator().runLoop(params(maxRounds = 2), history, host, accessor, coordinator)

        assertFalse(result.success)
        assertEquals(ToolLoopTerminationReason.ROUND_LIMIT, result.terminationReason)
        assertNotNull(result.error)
        assertEquals(2, result.round)
        assertEquals(2, result.totalToolCallCount)
        // 轮次耗尽仍注入用户可见收尾文案
        assertNotNull(result.finalAssistantMessage)
    }

    @Test
    fun `identical tool checks execute across rounds until the model answers`() = runBlocking {
        val repeated = List(5) { i -> toolRound(listOf(ToolCall("check-$i", "calculator", """{"expression":"1"}"""))) }
        val uiAccessor = InMemoryChatStateAccessor()
        val realCoordinator = ChatTaskCardCoordinator(uiAccessor, registry)
        val host = FakeToolLoopHost(ArrayDeque(repeated + finalRound())) { callId ->
            val steps = uiAccessor.snapshot.taskCards.values.flatMap { it.steps }
            assertEquals(null, steps.single { it.toolCallId == callId }.progressText)
        }
        coEvery { registry.executeFromJson("calculator", any()) } returns "ok"

        val history = mutableListOf<UIMessage>()
        val result = orchestrator().runLoop(params(maxRounds = 0), history, host, uiAccessor, realCoordinator)

        assertTrue(result.success)
        assertEquals(ToolLoopTerminationReason.COMPLETED, result.terminationReason)
        coVerify(exactly = 5) { registry.executeFromJson("calculator", any()) }
        assertEquals(5, history.count { it.role == MessageRole.TOOL && it.content == "ok" })
    }

    @Test
    fun `user denial does not run the tool or consume the budget`() = runBlocking {
        val call = ToolCall("denied", "calculator", """{"expression":"1"}""")
        val uiAccessor = InMemoryChatStateAccessor()
        val realCoordinator = ChatTaskCardCoordinator(uiAccessor, registry)
        val host = FakeToolLoopHost(
            ArrayDeque(listOf(toolRound(listOf(call)), finalRound())),
            decision = ToolApprovalState.Denied("fixture refusal", DenySource.USER),
            requiresUserApproval = true,
        ) {
            assertEquals(APPROVAL_WAIT_LABEL, uiAccessor.snapshot.taskCards.values.single().steps.single().progressText)
        }
        val history = mutableListOf<UIMessage>()
        val result = orchestrator(executionLimits = ToolExecutionLimits(maxTotalCalls = 1))
            .runLoop(params().copy(turnId = "denial-fixture"), history, host, uiAccessor, realCoordinator)

        assertTrue(result.success)
        assertEquals("DENIED", result.toolRounds.single().status)
        assertEquals(TaskStepStatus.CANCELLED, uiAccessor.snapshot.taskCards.values.single().steps.single().status)
        assertTrue(history.single { it.toolCallId == call.id }.content.contains("fixture refusal"))
        coVerify(exactly = 0) { registry.executeFromJson("calculator", any()) }
    }

    @Test
    fun `parallel calls honor the exact call budget and mark unexecuted calls as blocked`() = runBlocking {
        val calls = List(4) { i -> ToolCall("budget-$i", "calculator", """{"expression":"$i"}""") }
        val host = FakeToolLoopHost(ArrayDeque(listOf(toolRound(calls))))
        coEvery { registry.executeFromJson("calculator", any()) } coAnswers {
            delay(25)
            """{"error":"invalid expression"}"""
        }

        val uiAccessor = InMemoryChatStateAccessor()
        val realCoordinator = ChatTaskCardCoordinator(uiAccessor, registry)
        val history = mutableListOf<UIMessage>()
        val result = orchestrator(executionLimits = ToolExecutionLimits(maxTotalCalls = 1))
            .runLoop(params(maxRounds = 1).copy(turnId = "budget-fixture"), history, host, uiAccessor, realCoordinator)

        assertFalse(result.success)
        assertEquals(ToolLoopTerminationReason.BUDGET_EXHAUSTED, result.terminationReason)
        assertEquals(1, result.toolRounds.count { it.status == "FAILED" })
        assertEquals(3, result.toolRounds.count { it.status == "BUDGET_BLOCKED" })
        val steps = uiAccessor.snapshot.taskCards.values.single().steps
        assertEquals(1, steps.count { it.status == TaskStepStatus.FAILED })
        assertEquals(3, steps.count { it.status == TaskStepStatus.BUDGET_BLOCKED && !it.status.isRetryable })
        assertEquals(3, history.count { it.role == MessageRole.TOOL && it.content.contains("MAX_TOTAL_CALLS") })
        coVerify(exactly = 1) { registry.executeFromJson("calculator", any()) }
        verify { skillExecutor.settleUnfinishedPlans("session-1", "Reached the tool call limit for this reply.") }
    }

    @Test
    fun `failure receipts distinguish repeated arguments from corrected arguments`() = runBlocking {
        val calls = listOf("bad", "bad", "corrected").mapIndexed { index, expression ->
            ToolCall("retry-$index", "calculator", """{"expression":"$expression"}""")
        }
        val host = FakeToolLoopHost(ArrayDeque(calls.map { toolRound(listOf(it)) } + finalRound()))
        coEvery { registry.executeFromJson("calculator", any()) } returns """{"error":"invalid expression"}"""

        val history = mutableListOf<UIMessage>()
        val result = orchestrator().runLoop(params(), history, host, accessor, coordinator)

        assertTrue(result.success)
        val receipts = history.filter { it.role == MessageRole.TOOL }
        assertEquals(3, receipts.size)
        assertTrue(receipts.all { "kind=invalid_argument" in it.content })
        assertEquals(listOf("retry-1"), receipts.filter { "同样的参数再次失败" in it.content }.map { it.toolCallId })
    }

    @Test
    fun `tool timeout is mapped to TIMED_OUT task step status`() = runBlocking {
        val host = FakeToolLoopHost(
            ArrayDeque(
                listOf(
                    toolRound(listOf(ToolCall("t1", "calculator", """{"expression":"1"}"""))),
                    finalRound(),
                ),
            ),
        )
        coEvery { registry.executeFromJson("calculator", any()) } coAnswers {
            delay(500)
            "too late"
        }

        // 真实 coordinator + 内存 accessor:验证任务卡步骤终态(而非仅工具消息文本)
        val uiAccessor = InMemoryChatStateAccessor()
        val realCoordinator = ChatTaskCardCoordinator(uiAccessor, registry)
        val history = mutableListOf<UIMessage>()
        val result = orchestrator(timeoutMs = 20L).runLoop(params(), history, host, uiAccessor, realCoordinator)

        assertTrue(result.success)
        val card = uiAccessor.snapshot.taskCards.values.single()
        assertEquals(1, card.steps.size)
        assertEquals(TaskStepStatus.TIMED_OUT, card.steps.first().status)
        assertTrue(card.hasFailedSteps)
        assertTrue(history.single { it.role == MessageRole.TOOL && it.toolCallId == "t1" }.content.startsWith("[超时]"))
        val priorStorage = PendingToolCallStore.swapStorageDirectory(null)
        PendingToolCallStore.swapStorageDirectory(priorStorage)
        val receipt = PendingToolCallStore.getForChat("session-1").single { it.toolCallId == "t1" }
        assertTrue(receipt.outcomeUnknown)
    }

    @Test
    fun `tool calls executed sequentially after B-38`() = runBlocking {
        val host = FakeToolLoopHost(
            ArrayDeque(
                listOf(
                    toolRound(
                        listOf(
                            ToolCall("p1", "calculator", """{"expression":"1"}"""),
                            ToolCall("p2", "calculator", """{"expression":"2"}"""),
                        ),
                    ),
                    finalRound(),
                ),
            ),
        )
        val active = AtomicInteger(0)
        val maxActive = AtomicInteger(0)
        coEvery { registry.executeFromJson("calculator", any()) } coAnswers {
            val current = active.incrementAndGet()
            maxActive.accumulateAndGet(current, ::max)
            delay(100)
            active.decrementAndGet()
            "ok"
        }

        val history = mutableListOf<UIMessage>()
        // B-38 串行语义:显式关闭只读并行(生产默认开启,经「实验功能」可关)
        val result = orchestrator(parallelReadOnlyToolsEnabled = false)
            .runLoop(params(), history, host, accessor, coordinator)

        assertTrue(result.success)
        assertEquals(2, result.totalToolCallCount)
        assertEquals(2, history.count { it.role == MessageRole.TOOL })
        // B-38: 工具执行改为串行,消除 afterExecute/taskCard/计数竞态;断言不再并发
        assertEquals(
            "B-38 后工具应串行执行,最大并发应恒为 1,实际=$maxActive",
            1,
            maxActive.get(),
        )
    }

    @Test
    fun `truncated tool call arguments are backfilled with an error result instead of executed`() = runBlocking {
        val executions = AtomicInteger(0)
        val host = FakeToolLoopHost(
            ArrayDeque(
                listOf(
                    truncatedToolRound(
                        listOf(
                            // 半截 JSON:不合法、不解析,更不允许被执行
                            ToolCall("tc-half", "write_file", """{"path":"a.md","content":"写了一"""),
                            // 上游连 id 都没发全,回填时必须合成一个能配对的
                            ToolCall("", "calculator", """{"exp"""),
                        ),
                    ),
                    finalRound(),
                ),
            ),
        )
        coEvery { registry.executeFromJson(any(), any()) } coAnswers {
            executions.incrementAndGet()
            "must not run"
        }

        val history = mutableListOf<UIMessage>()
        val result = orchestrator().runLoop(params(), history, host, accessor, coordinator)

        assertTrue(result.success)
        assertEquals("截断轮不得触碰工具执行", 0, executions.get())

        val assistantToolMsg = history.first { !it.toolCalls.isNullOrEmpty() }
        val toolMsgs = history.filter { it.role == MessageRole.TOOL }
        assertEquals(2, toolMsgs.size)
        // 每条截断调用都有配对的 tool result,且 id 非空(否则下一次请求被 provider 拒)
        assertEquals(assistantToolMsg.toolCalls!!.map { it.id }, toolMsgs.map { it.toolCallId })
        assertTrue(toolMsgs.all { !it.toolCallId.isNullOrBlank() })
        assertTrue(toolMsgs.all { it.content.contains("arguments_truncated_by_output_limit") })
        // 回传给 provider 的 assistant tool_calls 必须是合法 JSON,残缺参数不会出现在历史里
        assertTrue(assistantToolMsg.toolCalls!!.all { ToolCallSanitizer.isValidJson(it.arguments) })
        assertFalse(assistantToolMsg.toolCalls!!.any { it.arguments.contains("a.md") })

        // 错误结果随下一轮请求发出 —— 模型能自己重发;代价是本轮循环多吃一轮
        assertEquals(2, host.calls.size)
        assertEquals(2, result.round)
        assertEquals(
            2,
            host.calls[1].history.count {
                it.role == MessageRole.TOOL && it.content.contains("arguments_truncated_by_output_limit")
            },
        )
    }

    @Test
    fun `truncated round without any tool name falls back to invalid tool calls exit`() = runBlocking {
        val executions = AtomicInteger(0)
        val host = FakeToolLoopHost(
            ArrayDeque(
                listOf(
                    truncatedToolRound(listOf(ToolCall("tc-noname", "", """{"path"""))),
                ),
            ),
        )
        coEvery { registry.executeFromJson(any(), any()) } coAnswers {
            executions.incrementAndGet()
            "must not run"
        }

        val history = mutableListOf<UIMessage>()
        val result = orchestrator().runLoop(params(), history, host, accessor, coordinator)

        assertFalse(result.success)
        assertEquals(0, executions.get())
        // 连工具名都没收到时无法描述也无从配对,退回“本轮无有效调用”的既有收口路径,
        // 不会留下没有 tool result 的 assistant tool_call。
        assertEquals(ToolLoopTerminationReason.INVALID_TOOL_CALLS, result.terminationReason)
        assertEquals(0, history.count { it.role == MessageRole.TOOL })
        assertEquals(1, host.calls.size)
        assertNotNull(result.finalAssistantMessage)
    }
}
