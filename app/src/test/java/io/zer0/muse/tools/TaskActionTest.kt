package io.zer0.muse.tools

import io.zer0.ai.core.ToolCall
import io.zer0.muse.chat.PendingToolCallStore
import io.zer0.muse.data.SecureKeyCipher
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

class TaskActionTest {
    @get:Rule val folder = TemporaryFolder()
    private val previousCipher = PendingToolCallStore.persistenceCipher
    private var previousDirectory: File? = null
    private val writes = AtomicInteger()
    private var readable = true
    private val fake = object : SecureKeyCipher {
        override suspend fun encrypt(plain: String): String = "test:" + plain.reversed()

        override suspend fun decrypt(stored: String): String = stored.removePrefix("test:").reversed()

        override suspend fun decryptOrNull(stored: String): String? = if (readable) decrypt(stored) else null
    }
    private val scope = ToolExecutionContext(
        scope = "main", spaceId = "space", sessionId = "session", assistantId = "assistant",
        requestUserMessageId = "question", taskId = "mission",
    )
    private val call = ToolCall("one", "call_connector", """{"target":"synthetic","version":1}""")

    @Before
    fun prepare() {
        previousDirectory = PendingToolCallStore.swapStorageDirectory(folder.root)
        PendingToolCallStore.persistenceCipher = fake
    }

    @After
    fun restore() {
        PendingToolCallStore.swapStorageDirectory(previousDirectory)
        PendingToolCallStore.persistenceCipher = previousCipher
    }

    private suspend fun send(
        tc: ToolCall = call,
        origin: ToolExecutionContext = scope,
        action: TaskAction = TaskAction(tc, origin, null),
        approved: Boolean = true,
        current: suspend () -> Boolean = { true },
        result: suspend () -> String = { "local receipt" },
    ): String = action.dispatch(tc, origin, approved, current) {
        writes.incrementAndGet()
        result()
    }

    @Test
    fun restrictionsBlockUnpricedWritesEvenWithApprovalAndAlternateTools() = runBlocking {
        val inputs = listOf(
            "只用赠额", "只能用免费额度，不充值不绑卡", "不能自动续费", "禁止转付费", "零自付",
            "别扣钱", "不花一分钱", "仅用赠送的余额", "Use free credits only", "no top-up or auto-renewal",
            "验证码失效后再发码", "继续", "再试一次",
        )
        for (input in inputs) {
            val owner = scope.copy(memoryUserText = input)
            for (name in listOf("call_connector", "mcp_fake__write", "execute_shell", "browser_click", "delegate_agent", "unknown")) {
                assertEquals(input, TaskActionPolicy.RESTRICTED, send(call.copy(name = name), owner))
            }
        }
        assertEquals(0, writes.get())
        assertEquals(TaskActionPolicy.RESTRICTED, send(call.copy(name = "read_file"), approved = false))
        val other = scope.copy(requestUserMessageId = "new")
        assertEquals("local receipt", send(call.copy(name = "read_file"), other, approved = false))
        assertEquals(1, writes.get())
    }

    @Test
    fun ticketCannotChangeTargetParametersOwnerOrApproval() = runBlocking {
        assertEquals(TaskActionPolicy.STALE, send(approved = false))
        val attempt = TaskAction(call, scope, null)
        assertEquals(TaskActionPolicy.STALE, send(call.copy(arguments = "{}"), action = attempt))
        for (owner in listOf(
            scope.copy(spaceId = "another"), scope.copy(taskId = "other"), scope.copy(assistantId = "other"),
            scope.copy(sessionId = "other"), scope.copy(requestUserMessageId = "other"), scope.copy(executionTarget = "other"),
        )) assertEquals(TaskActionPolicy.STALE, send(origin = owner, action = attempt))
        assertEquals(0, writes.get())
        assertEquals("local receipt", send(action = attempt))
        assertEquals(TaskActionPolicy.STALE, send(action = attempt))
        assertEquals(1, writes.get())
    }

    @Test
    fun staleAndWithdrawnPermissionsAreCheckedAfterPersisting() = runBlocking {
        var clock = 100L
        val approval = TaskAction(call, scope, null, clock = { clock })
        clock += 120_001L
        assertEquals(TaskActionPolicy.STALE, send(action = approval))
        val rollback = TaskAction(call, scope, null, clock = { clock })
        clock = 0
        assertEquals(TaskActionPolicy.STALE, send(action = rollback))
        var checks = 0
        assertEquals(TaskActionPolicy.STALE, send(origin = scope.copy(mayExecute = { ++checks < 2 })))
        assertEquals(2, checks)
        assertEquals(0, writes.get())
    }

    @Test
    fun unknownIsFrozenAfterDisconnectColdStartAndKeyLoss() = runBlocking {
        val failed = runCatching { send { throw IOException("offline") } }
        assertTrue(failed.exceptionOrNull() is IOException)
        PendingToolCallStore.swapStorageDirectory(null)
        PendingToolCallStore.swapStorageDirectory(folder.root)
        assertEquals(TaskActionPolicy.UNVERIFIED, send(call.copy(id = "retry", name = "send_sms")))
        readable = false
        assertEquals(TaskActionPolicy.UNVERIFIED, send(call.copy(id = "retry-again")))
        readable = true
        assertEquals(TaskActionPolicy.UNVERIFIED, send(call.copy(arguments = "{}")))
        assertEquals(1, writes.get())
    }

    @Test
    fun concurrentDispatchAndLateReceiptOnlySettleOriginalAttempt() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val first = async(Dispatchers.Default) { send { started.complete(Unit); release.await(); "local receipt" } }
        started.await()
        val duplicates = List(12) { n ->
            async(Dispatchers.Default) { send(call.copy(id = "another-$n", arguments = "{}")) }
        }.awaitAll()
        release.complete(Unit)
        assertEquals("local receipt", first.await())
        assertTrue(duplicates.all { it == TaskActionPolicy.UNVERIFIED })
        assertEquals(TaskActionPolicy.ALREADY_SENT, send(call.copy(id = "new", arguments = """{ "version": 1, "target":"synthetic" }""")))
        assertEquals(1, writes.get())
        val data = fake.decrypt(folder.root.walk().single { it.isFile }.readText())
        assertFalse(data.contains("synthetic"))
        assertFalse(data.contains("local receipt"))
        assertTrue(data.contains("RECEIVED"))
    }

    @Test
    fun durableNonRepeatableActionCannotReplayWhenCallIdChanges() = runBlocking {
        val local = call.copy(name = "generate_qr_code")
        suspend fun runOnce(tc: ToolCall, owner: ToolExecutionContext) =
            send(tc, owner, TaskAction(tc, owner, null, noReplay = true), approved = false)
        assertEquals("local receipt", runOnce(local, scope))
        assertEquals(TaskActionPolicy.ALREADY_SENT, runOnce(local.copy(id = "changed"), scope))
        assertEquals("local receipt", runOnce(local, scope.copy(taskId = "second", requestUserMessageId = "second")))
        assertEquals(2, writes.get())
    }

    @Test
    fun ambiguousFailureBlocksChangedParametersAndTool() = runBlocking {
        assertEquals(TaskActionPolicy.UNVERIFIED, send { "Error: MCP tool outcome unknown" })
        assertEquals(TaskActionPolicy.UNVERIFIED, send(call.copy(id = "next", name = "browser_click", arguments = "{}")))
        assertEquals(1, writes.get())
    }

    @Test
    fun lateSteeringTightensTheCurrentTaskOnly() = runBlocking {
        var constrained = false
        val owner = scope.copy(taskActionsRestricted = { constrained })
        val prepared = TaskAction(call, owner, null)
        constrained = true
        assertEquals(TaskActionPolicy.RESTRICTED, send(origin = owner, action = prepared))
        PendingToolCallStore.swapStorageDirectory(null)
        PendingToolCallStore.swapStorageDirectory(folder.root)
        assertEquals(TaskActionPolicy.RESTRICTED, send())
        assertEquals("local receipt", send(origin = scope.copy(requestUserMessageId = "fresh")))
        assertEquals(1, writes.get())
    }

    @Test
    fun unsupportedCodeDeliveryNeverRunsWithUnknownTerms() = runBlocking {
        for (name in listOf("mcp_fake__resend_otp", "request_verification_code", "send_sms_code")) {
            val action = call.copy(name = name)
            assertEquals(TaskActionPolicy.RESTRICTED, send(action, scope.copy(requestUserMessageId = name)))
        }
        assertEquals(TaskActionPolicy.RESTRICTED, send(call.copy(arguments = """{"action":"send_otp"}""")))
        assertEquals(0, writes.get())
    }

    @Test
    fun onlyRegisteredLocalStatusReadsStayAvailableOnLimitedTasks() = runBlocking {
        val read = ToolCall("read", "current_status", "{}")
        val owner = scope.copy(memoryUserText = "只用赠额")
        val definition = ToolRegistry.ToolDef(read.name, "status", emptyMap(), riskLevel = ToolRiskLevel.SAFE)
        suspend fun status(def: ToolRegistry.ToolDef): String {
            val snapshot = ToolRouteSnapshot(
                emptyList(), mapOf(read.name to ToolRouteSnapshot.Route.Local),
                mapOf(read.name to ToolRegistry.Registration(def)),
            )
            return send(read, owner, TaskAction(read, owner, snapshot), approved = false)
        }
        assertEquals(TaskActionPolicy.RESTRICTED, status(definition.copy(category = "mcp")))
        assertEquals("local receipt", status(definition))
        assertEquals(1, writes.get())
    }

    @Test
    fun oldReceiptCannotReleaseAnotherAttempt() = runBlocking {
        val claim = TaskActionJournal.Claim("a".repeat(64), "b".repeat(64), "first")
        val stale = claim.copy(attempt = "stale")
        assertEquals(null, TaskActionJournal.reserve(claim))
        assertTrue(TaskActionJournal.advance(claim, TaskActionJournal.Phase.INTENT, TaskActionJournal.Phase.DISPATCHED))
        assertFalse(TaskActionJournal.advance(stale, TaskActionJournal.Phase.DISPATCHED, TaskActionJournal.Phase.RECEIVED))
        assertEquals(TaskActionPolicy.UNVERIFIED, TaskActionJournal.reserve(stale))
        assertTrue(TaskActionJournal.advance(claim, TaskActionJournal.Phase.DISPATCHED, TaskActionJournal.Phase.RECEIVED))
        assertEquals(TaskActionPolicy.ALREADY_SENT, TaskActionJournal.reserve(stale))
    }

    @Test
    fun rateLimitOrMissingEvidenceCannotLeadToAnotherExternalWrite() = runBlocking {
        for ((index, error) in listOf("HTTP 429", "", "待核实", "unverified").withIndex()) {
            val owner = scope.copy(requestUserMessageId = "request-$index")
            assertEquals(TaskActionPolicy.UNVERIFIED, send(origin = owner) { error })
            assertEquals(TaskActionPolicy.UNVERIFIED, send(call.copy(name = "execute_shell"), owner))
        }
        assertEquals(4, writes.get())
    }
    @Test
    fun directLimitsAreIndependentOfApprovalAndLocalProjectWords() = runBlocking {
        listOf(
            "预算为零，严禁产生任何费用", "预算为零", "严禁产生任何费用", "预算是０元",
            "不充值", "只用赠送额度", "不得绑定银行卡", "不绑卡", "不要扣费", "只使用赠额",
        ).forEachIndexed { index, text ->
            val root = scope.copy(requestUserMessageId = "limit-$index", memoryUserText = text)
            assertEquals(text, TaskActionPolicy.RESTRICTED, send(origin = root))
        }
        assertEquals(0, writes.get())
        listOf("只读本地说明，不要绑定到项目", "预算为 100 元", "请查询文件", "生成项目说明").forEachIndexed { index, text ->
            val root = scope.copy(requestUserMessageId = "ordinary-$index", memoryUserText = text)
            assertEquals(text, "local receipt", send(origin = root))
        }
        assertEquals(4, writes.get())
    }

    @Test
    fun finalWaitRechecksExpiryPermissionAndRootLimit() = runBlocking {
        var now = 0L
        var checks = 0
        val ticket = TaskAction(call, scope, null, clock = { now })
        assertEquals(TaskActionPolicy.STALE, send(action = ticket, current = {
            if (++checks == 2) now = 120_001
            true
        }))
        checks = 0
        val revoked = scope.copy(mayExecute = { ++checks < 2 })
        assertEquals(TaskActionPolicy.STALE, send(origin = revoked))
        checks = 0
        assertEquals(TaskActionPolicy.RESTRICTED, send(current = {
            if (++checks == 2) {
                val limited = scope.copy(assistantId = "delegate", memoryUserText = "不充值")
                assertEquals(TaskActionPolicy.RESTRICTED, TaskAction(call, limited, null).refusal())
            }
            true
        }))
        assertEquals(0, writes.get())
    }

    @Test
    fun preflightFailureReleasesOnlyAnUnsentAttempt() = runBlocking {
        var checks = 0
        val failure = runCatching { send(current = { if (++checks == 2) throw IOException("preflight") else true }) }
        assertTrue(failure.exceptionOrNull() is IOException)
        assertEquals(0, writes.get())
        assertEquals("local receipt", send())
        assertEquals(1, writes.get())
        val old = TaskActionJournal.Claim("a".repeat(64), "b".repeat(64), "old")
        assertEquals(null, TaskActionJournal.reserve(old))
        val retry = old.copy(attempt = "new")
        assertEquals(null, TaskActionJournal.reserve(retry))
        assertFalse(TaskActionJournal.advance(old, TaskActionJournal.Phase.INTENT, TaskActionJournal.Phase.DISPATCHED))
        assertTrue(TaskActionJournal.advance(retry, TaskActionJournal.Phase.INTENT, TaskActionJournal.Phase.DISPATCHED))
        assertEquals(TaskActionPolicy.UNVERIFIED, TaskActionJournal.reserve(old))
        assertTrue(TaskActionJournal.advance(retry, TaskActionJournal.Phase.DISPATCHED, TaskActionJournal.Phase.RECEIVED))
    }

    @Test
    fun contradictoryAndUnknownReceiptsFreezeTheRootAcrossAgents() = runBlocking {
        listOf(
            """{"status":"unknown"}""", """{"outcome":"unknown"}""", """{"success":false}""",
            """{"status":"success","outcome":"pending"}""", """{"result":{"success":false}}""",
            """{"success":true,"isError":true}""", """{"status":"incomplete"}""",
        ).forEachIndexed { index, receipt ->
            val root = "q-$index"
            assertEquals(TaskActionPolicy.UNVERIFIED, send(origin = scope.copy(requestUserMessageId = root)) { receipt })
            val delegate = scope.copy(assistantId = "delegate", taskId = "sub", requestUserMessageId = null, taskActionSourceId = root)
            val changed = call.copy(id = "new", arguments = """{"extra":true}""")
            assertEquals(TaskActionPolicy.UNVERIFIED, TaskAction(changed, delegate, null).refusal())
            assertEquals(TaskActionPolicy.UNVERIFIED, send(changed, delegate))
            assertEquals(index + 1, writes.get())
        }
        val other = scope.copy(requestUserMessageId = "new-question")
        val ok = """{"status":"success","success":true}"""
        assertEquals(ok, send(origin = other) { ok })
        assertEquals(TaskActionPolicy.ALREADY_SENT, send(call.copy(id = "another"), other))
        assertEquals("local receipt", send(call.copy(arguments = """{"target":"another"}"""), other))
        assertEquals(9, writes.get())
    }

    @Test
    fun unknownStillAllowsIndependentRegisteredStatus() = runBlocking {
        assertEquals(TaskActionPolicy.UNVERIFIED, send { """{"success":false}""" })
        val read = ToolCall("safe", "current_status", "{}")
        val def = ToolRegistry.ToolDef(read.name, "status", emptyMap(), riskLevel = ToolRiskLevel.SAFE)
        val snapshot = ToolRouteSnapshot(
            emptyList(), mapOf(read.name to ToolRouteSnapshot.Route.Local), mapOf(read.name to ToolRegistry.Registration(def)),
        )
        assertEquals("local receipt", send(read, scope, TaskAction(read, scope, snapshot), approved = false))
        assertEquals(TaskActionPolicy.UNVERIFIED, send(call.copy(id = "again")))
        assertEquals(2, writes.get())
    }
}
