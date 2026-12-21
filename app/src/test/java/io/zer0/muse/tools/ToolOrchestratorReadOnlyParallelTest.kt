package io.zer0.muse.tools

import android.content.Context
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.ReasoningLevel
import io.zer0.ai.core.ToolCall
import io.zer0.ai.core.UIMessage
import io.zer0.muse.chat.PendingToolCallStore
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.data.skill.SkillRepository
import io.zer0.muse.ui.chat.ChatErrorType
import io.zer0.muse.ui.chat.ChatStateAccessor
import io.zer0.muse.ui.chat.ChatTaskCardCoordinator
import io.zer0.muse.ui.chat.ChatUiState
import io.zer0.muse.ui.chat.mergeToolCallRecords
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.max
import kotlin.uuid.Uuid

/**
 * Phase 3: 只读工具有限并发测试。
 *
 * 覆盖:
 *  - 开关默认关闭 → 与既有 B-38 串行行为一致;
 *  - 开关开启 → 只读工具按上限并发执行,结果按原始 tool-call 顺序回填;
 *  - 混合轮(含写入/副作用工具)→ 整轮串行;
 *  - 工具执行类别白名单保守(未知工具一律串行)。
 *
 * 运行: ./gradlew :app:testDebugUnitTest --tests "*ToolOrchestratorReadOnlyParallelTest*"
 */
class ToolOrchestratorReadOnlyParallelTest {

    @get:Rule
    val checkpoint = ToolCheckpointRule()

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

        val snapshot = mockk<ChatUiState>(relaxed = true)
        every { snapshot.isAgentMode } returns false
        every { snapshot.currentSessionId } returns "session-1"
        every { snapshot.agentSessionId } returns null
        accessor = mockk(relaxed = true)
        every { accessor.snapshot } returns snapshot

        coordinator = mockk(relaxed = true)
        every { coordinator.isToolResultSuccess(any()) } answers {
            val result = firstArg<String>()
            !result.contains("error") && !result.startsWith("[超时]")
        }
        every {
            coordinator.markTaskStepRunningIfNotPaused(any(), any(), any(), any())
        } returns true
    }

    private fun orchestrator(parallelReadOnlyTools: Boolean) = ToolOrchestrator(
        toolRegistry = registry,
        skillRepository = skillRepository,
        skillExecutor = skillExecutor,
        assistantRepository = assistantRepository,
        sessionRepository = sessionRepository,
        context = context,
        parallelReadOnlyToolsEnabled = parallelReadOnlyTools,
    )

    private fun params(maxRounds: Int = 5) = ToolLoopParams(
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

    private class FakeToolLoopHost(
        private val results: ArrayDeque<StreamRoundResult>,
        private val invokeApprovalCallback: Boolean = false,
    ) : ToolLoopHost {
        override suspend fun streamRound(params: StreamRoundParams): StreamRoundResult = results.removeFirst()

        override suspend fun requestToolApproval(
            toolName: String,
            toolCallId: String,
            argsPreview: String,
            args: Map<String, Any?>,
        ): ToolApprovalState = ToolApprovalState.Approved()

        override suspend fun requestToolApproval(
            toolName: String,
            toolCallId: String,
            argsPreview: String,
            args: Map<String, Any?>,
            onWaitingForUser: suspend () -> Unit,
        ): ToolApprovalState {
            if (invokeApprovalCallback) onWaitingForUser()
            return ToolApprovalState.Approved()
        }

        override fun onToolLoopError(type: ChatErrorType, message: String, recoverable: Boolean) = Unit
    }

    private fun trackConcurrency(): Pair<AtomicInteger, AtomicInteger> {
        val active = AtomicInteger(0)
        val maxActive = AtomicInteger(0)
        coEvery { registry.executeFromJson(any(), any()) } coAnswers {
            val current = active.incrementAndGet()
            maxActive.accumulateAndGet(current, ::max)
            delay(120)
            active.decrementAndGet()
            "ok"
        }
        return active to maxActive
    }

    @Test
    fun `product help stays in model history while a mixed round retains the user card and receipt`() = runBlocking {
        val productCall = ToolCall("product", "knowledge_search", """{"query":"Muse","internal_only":true}""")
        val mixedCall = ToolCall("mixed", "knowledge_search", """{"query":"Muse","include_internal":true}""")
        val host = FakeToolLoopHost(ArrayDeque(listOf(toolRound(listOf(productCall, mixedCall)), finalRound())))
        val skill = mockk<io.zer0.muse.data.skill.SkillEntity>(relaxed = true)
        val persisted = mutableListOf<UIMessage>()
        coEvery { sessionRepository.upsertMessage("session-1", capture(persisted)) } returns Unit
        var state = ChatUiState().copy(currentSessionId = "session-1")
        val liveMessages = mutableListOf<UIMessage>()
        every { accessor.snapshot } answers { state }
        every { accessor.update(any()) } answers {
            state = firstArg<(ChatUiState) -> ChatUiState>()(state)
        }
        every { accessor.updateMessages(any()) } answers {
            val updated = firstArg<(List<UIMessage>) -> List<UIMessage>>()(liveMessages.toList())
            liveMessages.clear()
            liveMessages.addAll(updated)
        }
        coEvery { skillExecutor.execute(skill, any(), any(), any(), any(), any(), any()) } coAnswers {
            if (arg<String>(1) == productCall.arguments) {
                "product passage"
            } else {
                arg<(String) -> Unit>(6)("user passage")
                "user passage\nproduct passage"
            }
        }

        val history = mutableListOf<UIMessage>()
        val result = orchestrator(parallelReadOnlyTools = true).runLoop(
            params().copy(skillMap = mapOf("knowledge_search" to skill)),
            history,
            host,
            accessor,
            coordinator,
        )

        assertTrue(result.success)
        assertEquals(
            listOf("product passage", "user passage\nproduct passage"),
            history.filter { it.role == MessageRole.TOOL }.map { it.content },
        )
        assertEquals(listOf("mixed"), state.taskCards.values.single().steps.map { it.toolCallId })
        assertEquals(listOf("user passage"), liveMessages.mapNotNull { it.toolCallInfo?.result })
        assertEquals(listOf("user passage"), mergeToolCallRecords(emptyList(), persisted, "session-1").map { it.result })
        coVerify(exactly = 2) { skillExecutor.execute(skill, any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun `read-only tools stay sequential when flag is disabled`() = runBlocking {
        val host = FakeToolLoopHost(
            ArrayDeque(
                listOf(
                    toolRound(
                        listOf(
                            ToolCall("r1", "get_current_time", "{}"),
                            ToolCall("r2", "web_search", """{"q":"kotlin"}"""),
                            ToolCall("r3", "read_file", """{"path":"a.txt"}"""),
                        ),
                    ),
                    finalRound(),
                ),
            ),
        )
        val (_, maxActive) = trackConcurrency()

        val history = mutableListOf<UIMessage>()
        val result = orchestrator(parallelReadOnlyTools = false).runLoop(params(), history, host, accessor, coordinator)

        assertTrue(result.success)
        assertEquals(3, result.totalToolCallCount)
        assertEquals("开关默认关闭时必须保持串行,实际最大并发=${maxActive.get()}", 1, maxActive.get())
    }

    @Test
    fun `read-only tools run with bounded parallelism when flag is enabled`() = runBlocking {
        val calls = (1..4).map { ToolCall("p$it", "get_current_time", """{"i":$it}""") }
        val host = FakeToolLoopHost(
            ArrayDeque(listOf(toolRound(calls), finalRound())),
            invokeApprovalCallback = true,
        )
        val (_, maxActive) = trackConcurrency()

        val history = mutableListOf<UIMessage>()
        val result = orchestrator(parallelReadOnlyTools = true).runLoop(params(), history, host, accessor, coordinator)

        assertTrue(result.success)
        assertEquals(4, result.totalToolCallCount)
        assertEquals(4, history.count { it.role == MessageRole.TOOL })
        assertTrue("只读工具应并发执行(最大并发=${maxActive.get()})", maxActive.get() >= 2)
        assertTrue(
            "并发必须受 READ_ONLY_TOOL_MAX_PARALLELISM=$READ_ONLY_TOOL_MAX_PARALLELISM 限制," +
                "实际最大并发=${maxActive.get()}",
            maxActive.get() <= READ_ONLY_TOOL_MAX_PARALLELISM,
        )
    }

    @Test
    fun `results are backfilled in original tool-call order despite completion order`() = runBlocking {
        val host = FakeToolLoopHost(
            ArrayDeque(
                listOf(
                    toolRound(
                        listOf(
                            ToolCall("s1", "get_current_time", "{}"),
                            ToolCall("s2", "web_fetch", """{"url":"https://example.com"}"""),
                            ToolCall("s3", "read_file", """{"path":"b.txt"}"""),
                        ),
                    ),
                    finalRound(),
                ),
            ),
        )
        // 第一个调用最慢,完成顺序与回填顺序相反
        coEvery { registry.executeFromJson("get_current_time", any()) } coAnswers {
            delay(250)
            "slow"
        }
        coEvery { registry.executeFromJson("web_fetch", any()) } coAnswers {
            delay(100)
            "fast"
        }
        coEvery { registry.executeFromJson("read_file", any()) } coAnswers {
            delay(20)
            "quick"
        }

        val history = mutableListOf<UIMessage>()
        val result = orchestrator(parallelReadOnlyTools = true).runLoop(params(), history, host, accessor, coordinator)

        assertTrue(result.success)
        assertEquals(
            listOf("slow", "fast", "quick"),
            history.filter { it.role == MessageRole.TOOL }.map { it.content },
        )
        assertEquals(
            listOf("s1", "s2", "s3"),
            history.filter { it.role == MessageRole.TOOL }.map { it.toolCallId },
        )
    }

    @Test
    fun `round containing a mutating tool stays sequential`() = runBlocking {
        val host = FakeToolLoopHost(
            ArrayDeque(
                listOf(
                    toolRound(
                        listOf(
                            ToolCall("m1", "get_current_time", "{}"),
                            ToolCall("m2", "send_sms", """{"to":"10086"}"""),
                            ToolCall("m3", "read_file", """{"path":"c.txt"}"""),
                        ),
                    ),
                    finalRound(),
                ),
            ),
        )
        val (_, maxActive) = trackConcurrency()

        val history = mutableListOf<UIMessage>()
        val result = orchestrator(parallelReadOnlyTools = true).runLoop(params(), history, host, accessor, coordinator)

        assertTrue(result.success)
        assertEquals(3, result.totalToolCallCount)
        assertEquals("混合轮含写入工具时必须整轮串行,实际最大并发=${maxActive.get()}", 1, maxActive.get())
    }

    @Test
    fun `skill routed read-only names stay sequential`() = runBlocking {
        // read_file 同名 skill:白名单命中但路由到 skill,必须串行(未知实现不并发)
        val host = FakeToolLoopHost(
            ArrayDeque(
                listOf(
                    toolRound(
                        listOf(
                            ToolCall("k1", "read_file", "{}"),
                            ToolCall("k2", "read_file", """{"path":"d.txt"}"""),
                        ),
                    ),
                    finalRound(),
                ),
            ),
        )
        val active = AtomicInteger(0)
        val maxActive = AtomicInteger(0)
        coEvery {
            skillExecutor.execute(
                skill = any(),
                argumentsJson = any(),
                onProgress = any(),
                turnKey = any(),
                sessionId = any(),
                onKnowledgeUserResult = any(),
            )
        } coAnswers {
            val current = active.incrementAndGet()
            maxActive.accumulateAndGet(current, ::max)
            delay(120)
            active.decrementAndGet()
            "ok"
        }

        val skillParams = params().copy(
            skillMap = mapOf("read_file" to mockk<io.zer0.muse.data.skill.SkillEntity>(relaxed = true)),
        )
        val history = mutableListOf<UIMessage>()
        val result = orchestrator(parallelReadOnlyTools = true)
            .runLoop(skillParams, history, host, accessor, coordinator)

        assertTrue(result.success)
        assertEquals(2, result.totalToolCallCount)
        assertEquals("skill 路由的调用必须串行,实际最大并发=${maxActive.get()}", 1, maxActive.get())
    }

    @Test
    fun `classification is conservative for unknown and mutating tools`() {
        assertEquals(ToolExecCategory.READ_ONLY, classifyToolExecution("read_file"))
        assertEquals(ToolExecCategory.READ_ONLY, classifyToolExecution("web_search"))
        assertEquals(ToolExecCategory.READ_ONLY, classifyToolExecution("get_current_time"))
        assertEquals(ToolExecCategory.SERIAL, classifyToolExecution("send_sms"))
        assertEquals(ToolExecCategory.SERIAL, classifyToolExecution("todo_write"))
        assertEquals(ToolExecCategory.SERIAL, classifyToolExecution("browser_navigate"))
        assertEquals(ToolExecCategory.SERIAL, classifyToolExecution("delegate_agent"))
        assertEquals(ToolExecCategory.SERIAL, classifyToolExecution("brand_new_unknown_tool"))
        assertEquals(ToolExecCategory.SERIAL, classifyToolExecution("ui_click"))
        assertEquals(ToolExecCategory.SERIAL, classifyToolExecution("ui_screenshot"))
    }

    @Test
    fun duplicateAndReservedIdsAreUniqueBeforeDispatchAndRoundPersistence() = runBlocking {
        val calls = listOf("same", "same", "tool_call_1_1").mapIndexed { index, id ->
            ToolCall(id, "get_current_time", """{"index":$index}""")
        }
        val host = FakeToolLoopHost(
            ArrayDeque(listOf(toolRound(calls), finalRound())),
            invokeApprovalCallback = true,
        )
        coEvery { registry.executeFromJson("get_current_time", any()) } returns "ok"
        val history = mutableListOf<UIMessage>()
        val result = orchestrator(true).runLoop(params().copy(turnId = "unique"), history, host, accessor, coordinator)
        val ids = history.first { !it.toolCalls.isNullOrEmpty() }.toolCalls.orEmpty().map { it.id }
        assertEquals(3, ids.distinct().size)
        assertEquals("same", ids.first())
        assertEquals("tool_call_1_1", ids.last())
        assertEquals(ids, history.filter { it.role == MessageRole.TOOL }.map { it.toolCallId })
        assertEquals(ids, result.toolRounds.map { it.toolCallId })
        assertEquals(3, result.toolRounds.map { it.id }.distinct().size)
    }

    @Test
    fun missingRuntimeIsAnUnexecutedScriptWithInstallGuidance() = runBlocking {
        val directory = java.nio.file.Files.createTempDirectory("runtime-actions").toFile()
        val previousDirectory = PendingToolCallStore.swapStorageDirectory(directory)
        val previousCipher = PendingToolCallStore.persistenceCipher
        PendingToolCallStore.persistenceCipher = object : io.zer0.muse.data.SecureKeyCipher {
            override suspend fun encrypt(plain: String): String = "test:" + plain.reversed()
            override suspend fun decrypt(stored: String): String = stored.removePrefix("test:").reversed()
            override suspend fun decryptOrNull(stored: String): String? = decrypt(stored)
        }
        try {
        val calls = listOf(ToolCall("script", "execute_node_script", "{}"))
        val host = FakeToolLoopHost(
            ArrayDeque(listOf(toolRound(calls), finalRound())),
            invokeApprovalCallback = true,
        )
        val payload = io.zer0.muse.runtime.RuntimeMissing.toJson()
        every { context.applicationContext } returns context
        every { context.filesDir } returns directory
        registry = ToolRegistry(context)
        var hostNotDispatched = 0
        registry.registerOutcomeWithContext(
            ToolRegistry.ToolDef(
                name = "execute_node_script",
                description = "Synthetic missing-runtime fixture",
                parameters = emptyMap(),
                riskLevel = ToolRiskLevel.HIGH,
            ),
        ) { _, _ ->
            hostNotDispatched++
            ToolResultSemantics.recordNotDispatched("execute_node_script")
            ToolOutcome.error(payload)
        }
        var missing = 0
        val request = params().copy(
            turnId = "runtime",
            toolExecutionContext = ToolExecutionContext(
                scope = "main",
                spaceId = "default",
                sessionId = "session-1",
                taskActionSourceId = "synthetic-runtime-request",
                onRuntimeMissing = { missing++ },
            ),
        )
        val history = mutableListOf<UIMessage>()
        val result = orchestrator(false).runLoop(request, history, host, accessor, coordinator)
        println(
            "[runtime-missing-diag] status=${result.toolRounds.single().status} missing=$missing " +
                "hostNotDispatched=$hostNotDispatched result=${history.single { it.role == MessageRole.TOOL }.content}",
        )
        assertEquals("FAILED", result.toolRounds.single().status)
        assertEquals(1, missing)
        assertEquals(1, hostNotDispatched)
        assertTrue(history.single { it.role == MessageRole.TOOL }.content.contains("runtime_missing"))
        } finally {
            PendingToolCallStore.persistenceCipher = previousCipher
            PendingToolCallStore.swapStorageDirectory(previousDirectory)
            directory.deleteRecursively()
        }
    }

    @Test
    fun `production node script runtime missing still expects host not dispatched proof`() = runBlocking {
        val directory = java.nio.file.Files.createTempDirectory("node-script-runtime-missing").toFile()
        val previousDirectory = PendingToolCallStore.swapStorageDirectory(directory)
        val previousCipher = PendingToolCallStore.persistenceCipher
        PendingToolCallStore.persistenceCipher = object : io.zer0.muse.data.SecureKeyCipher {
            override suspend fun encrypt(plain: String): String = "test:" + plain.reversed()
            override suspend fun decrypt(stored: String): String = stored.removePrefix("test:").reversed()
            override suspend fun decryptOrNull(stored: String): String? = decrypt(stored)
        }
        try {
            val filesDir = java.io.File(directory, "files").apply { mkdirs() }
            val nativeLibDir = java.io.File(directory, "lib").apply { mkdirs() }
            every { context.applicationContext } returns context
            every { context.filesDir } returns filesDir
            val applicationInfo = mockk<android.content.pm.ApplicationInfo>(relaxed = true)
            applicationInfo.nativeLibraryDir = nativeLibDir.absolutePath
            every { context.applicationInfo } returns applicationInfo

            val raw = NodeScriptTool.execute(context, mapOf("code" to "1 + 1"))
            val parsed = scriptToolOutcome(raw)
            println(
                "[node-script-production-diag] raw=$raw parsedError=${parsed.isError} " +
                    "parsedContent=${parsed.content}",
            )
            assertTrue("真实 NodeScriptTool 应返回未安装提示", raw.contains("runtime_missing"))
            assertTrue("scriptToolOutcome 应将未安装提示识别为错误", parsed.isError)
            assertTrue("scriptToolOutcome 应保留 runtime_missing 引导", parsed.content.contains("runtime_missing"))

            registry = ToolRegistry(context)
            registry.registerOutcomeWithContext(NodeScriptTool.toolDef()) { args, executionContext ->
                scriptToolOutcome(
                    NodeScriptTool.execute(
                        context,
                        args,
                        executionContext?.onRemoteExecStarted,
                        executionContext?.sessionId,
                        executionContext?.executionTarget,
                        executionContext?.taskId,
                        executionContext?.resourceScope,
                    ),
                )
            }
            val calls = listOf(ToolCall("script", "execute_node_script", """{"code":"1 + 1"}"""))
            val host = FakeToolLoopHost(
                ArrayDeque(listOf(toolRound(calls), finalRound())),
                invokeApprovalCallback = true,
            )
            var missing = 0
            val request = params().copy(
                turnId = "production-runtime",
                toolExecutionContext = ToolExecutionContext(
                    scope = "main",
                    spaceId = "default",
                    sessionId = "session-1",
                    taskActionSourceId = "synthetic-production-runtime-request",
                    onRuntimeMissing = { missing++ },
                ),
            )
            val history = mutableListOf<UIMessage>()
            val result = orchestrator(false).runLoop(request, history, host, accessor, coordinator)
            val content = history.single { it.role == MessageRole.TOOL }.content
            println(
                "[node-script-production-diag] status=${result.toolRounds.single().status} " +
                    "missing=$missing content=$content",
            )
            assertEquals("FAILED", result.toolRounds.single().status)
            assertEquals(1, missing)
            assertTrue(content.contains("runtime_missing"))
        } finally {
            PendingToolCallStore.persistenceCipher = previousCipher
            PendingToolCallStore.swapStorageDirectory(previousDirectory)
            directory.deleteRecursively()
        }
    }

    @Test
    fun concurrentCallsKeepTheirOwnTimesInsteadOfTheWholeBatch() = runBlocking {
        val calls = listOf(ToolCall("fast", "get_current_time", "{}"), ToolCall("slow", "web_search", "{}"))
        val host = FakeToolLoopHost(ArrayDeque(listOf(toolRound(calls), finalRound())))
        coEvery { registry.executeFromJson("get_current_time", any()) } returns "fast"
        coEvery { registry.executeFromJson("web_search", any()) } coAnswers {
            delay(350)
            "slow"
        }
        val result = orchestrator(true).runLoop(params().copy(turnId = "timed"), mutableListOf(), host, accessor, coordinator)
        val elapsed = result.toolRounds.map { requireNotNull(it.finishedAt) - it.startedAt }
        assertEquals(2, elapsed.size)
        assertTrue(elapsed.first() < elapsed.last())
    }

    @Test
    fun retryRechecksPolicyAndOriginalChatBeforeLocalDispatchAndWritesDistinctReceipts() = runBlocking {
        val name = "retry_probe"
        val cardId = Uuid.random().toString()
        val def = ToolRegistry.ToolDef(name, "probe", emptyMap(), riskLevel = ToolRiskLevel.NORMAL)
        val schema = io.zer0.ai.core.ToolDefinition(name, "probe", "{}")
        val local = RouteTable.snapshot(listOf(schema), emptyList())
        val execution = ToolExecutionContext("main", "space", sessionId = "owner", assistantId = "default")
        val origin = ToolRetryOrigin(execution, "original", "trace", 2, local, mapOf(name to def))
        every { registry.findCatalogTool(name) } returns def
        every { registry.listTools() } returns listOf(def)
        every { registry.listToolsAsToolDefinitions() } returns listOf(schema)
        // retryStep 在审批前后都会向 registry 复核原路由与当前可见集；宽松 mock 默认返回 false，会直接拒绝分派。
        // 这里按原会话/空间/助手仍可见同一条本地路由的真实放行条件返回。
        coEvery { registry.currentSnapshotRoute(any(), any(), any()) } coAnswers {
            val snapshot = firstArg<ToolRouteSnapshot>()
            val toolName = secondArg<String>()
            val context = thirdArg<ToolExecutionContext>()
            toolName == name &&
                snapshot.routeFor(toolName) == ToolRouteSnapshot.Route.Local &&
                context.sessionId == "owner" &&
                context.spaceId == "space" &&
                (context.assistantId ?: "default") == "default"
        }
        coEvery { sessionRepository.getSessionById("owner") } returns io.zer0.muse.data.session.SessionEntity("owner", "test", 1L, 1L)
        coEvery { sessionRepository.getVisibleMessageIds("owner", setOf(cardId)) } returns setOf(cardId)
        coEvery { assistantRepository.getById("default") } returns io.zer0.muse.data.assistant.AssistantEntity("default", "A")
        val receipts = mutableListOf<io.zer0.muse.data.session.ToolRoundEntity>()
        coEvery { sessionRepository.upsertToolRound(capture(receipts)) } returns Unit
        val contexts = mutableListOf<ToolExecutionContext>()
        coEvery { registry.executeFromJson(name, "{}", capture(contexts)) } returns "ok"
        var focused = true
        var allowed = false
        var switchDuringApproval = false
        val host = object : ToolLoopHost {
            override suspend fun streamRound(params: StreamRoundParams): StreamRoundResult = error("unexpected generation")
            override fun onToolLoopError(type: ChatErrorType, message: String, recoverable: Boolean) = Unit
            override suspend fun requestToolApproval(
                toolName: String,
                toolCallId: String,
                argsPreview: String,
                args: Map<String, Any?>,
            ): ToolApprovalState {
                if (switchDuringApproval) focused = false
                return ToolApprovalState.Approved()
            }
            override suspend fun mayDispatchDeviceTool(toolName: String, args: Map<String, Any?>, approval: ToolApprovalState) = allowed
        }
        val orchestrator = orchestrator(false)
        suspend fun retry(id: String) {
            val step = io.zer0.muse.ui.taskcard.TaskStep(
                "s",
                "display",
                status = io.zer0.muse.ui.taskcard.TaskStepStatus.PENDING,
                rawArgs = "{}",
                toolName = name,
                toolCallId = id,
            )
            orchestrator.retryStep(cardId, step, origin, coordinator, host) { focused }
        }
        retry("retry_policy")
        allowed = true
        switchDuringApproval = true
        retry("retry_switched")
        assertTrue(contexts.isEmpty())
        focused = true
        switchDuringApproval = false
        retry("retry_permitted")
        assertEquals("owner", contexts.single().sessionId)
        assertEquals("space", contexts.single().spaceId)
        assertEquals(listOf("DENIED", "DENIED", "SUCCESS"), receipts.map { it.status })
        assertEquals(3, receipts.distinctBy { it.id }.size)
        assertTrue(receipts.all { it.turnId == "original" && it.roundIndex == 2 })
    }
}
