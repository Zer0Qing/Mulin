package io.zer0.muse.tools

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.zer0.muse.chat.PendingToolCallStore
import io.zer0.muse.data.SecureKeyCipher
import io.zer0.muse.mcp.McpToolCallResult
import io.zer0.muse.mcp.McpToolResultPresentation
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.coroutines.runBlocking
import io.zer0.ai.core.ToolCall
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ReceiptSemanticsTest {
    @get:Rule val folder = TemporaryFolder()

    private val previousCipher = PendingToolCallStore.persistenceCipher
    private var previousDirectory: File? = null
    private val fake = object : SecureKeyCipher {
        override suspend fun encrypt(plain: String): String = "test:" + plain.reversed()

        override suspend fun decrypt(stored: String): String = stored.removePrefix("test:").reversed()

        override suspend fun decryptOrNull(stored: String): String? = decrypt(stored)
    }

    @Before
    fun setUp() {
        previousDirectory = PendingToolCallStore.swapStorageDirectory(folder.root)
        PendingToolCallStore.persistenceCipher = fake
    }

    @After
    fun tearDown() {
        PendingToolCallStore.swapStorageDirectory(previousDirectory)
        PendingToolCallStore.persistenceCipher = previousCipher
    }

    @Test
    fun zeroBudgetConstraintsCoverModifiersCurrenciesAndNegatedSamples() {
        val restricted = listOf(
            "本次预算必须为零",
            "预算必须为零",
            "预算必须为0",
            "预算必须为0.",
            "预算为0元",
            "预算必须为0.00元",
            "预算必须为¥0",
            "预算必须为\$0",
            "预算必须为USD 0",
            "预算必须为0 USD",
            "总支出必须为零",
            "所有费用都必须为0元",
            "费用不得超过0元",
            "费用不能超过0元",
            "成本限制在0人民币",
            "花费最多0元",
            "本次预算只能是零",
            "预算是０元",
            "预算小于等于0元",
            "零预算",
            "0预算",
            "零费用",
            "0费用",
            "零元购",
            "0元购",
            "零元以内",
            "budget must be zero",
            "Budget must be 0 USD",
            "spend no more than 0 USD",
            "cost must not exceed 0",
            "zero budget",
        )
        restricted.forEach { text ->
            assertTrue("expected zero-cost constraint: $text", TaskActionPolicy.hardLimit(text))
        }

        val ordinary = listOf(
            "预算不为零",
            "预算不能为零",
            "预算不是0元",
            "预算非零",
            "预算为10元",
            "预算为100元",
            "预算为0.5元",
            "预算为0.05元",
            "预算为0.01 USD",
            "budget is 0.25 dollars",
            "预算为10.00元",
            "预算为0元以上",
            "预算至少0元",
            "预算至少10元",
            "预算不低于100元",
            "预算不能绑定到项目",
            "预算为零售项目预留",
            "只读本地说明，不要绑定到项目",
            "不是零预算",
            "不允许零费用",
            "budget is not zero",
            "budget should not be zero",
            "not zero budget",
            "budget is 100 dollars",
            "only use free time",
            "预算足够完成项目",
        )
        ordinary.forEach { text ->
            assertFalse("unexpected zero-cost constraint: $text", TaskActionPolicy.hardLimit(text))
        }
    }

    @Test
    fun structuredUnknownWinsForCamelSnakeConflictAndEmptyReceipts() {
        val unknown = listOf(
            """{"outcome_unknown":true}""",
            """{"outcomeUnknown":true}""",
            """{"resultUnconfirmed":true}""",
            """{"result_unconfirmed":true}""",
            """{"is_error":true}""",
            """{"success":false}""",
            """{"status":"success","outcome_unknown":true}""",
            """{"success":true,"isError":true}""",
            """{"status":"success","error":"rate limited"}""",
            """{"status":"success","outcome":"pending"}""",
            """{"status":"success","success":false}""",
            """{"result":{"success":false}}""",
            """{"result":{"resultUnconfirmed":true}}""",
            """[{"outcome_unknown":true}]""",
            """{"status":"unknown"}""",
            """{"outcome":"unknown"}""",
            """{}""",
            """[]""",
            "",
        )
        unknown.forEach { receipt ->
            assertFalse("expected unknown receipt: $receipt", TaskActionPolicy.received(receipt))
        }

        val confirmed = listOf(
            """{"status":"success","success":true}""",
            """{"result":{"user":{"status":"unknown"}}}""",
            """{"content":{"status":"unknown"}}""",
            """{"content":[{"status":"unknown"}]}""",
            """{"data":{"status":"unknown"}}""",
            """{"status":"open","title":"ordinary content"}""",
            """{"outcome_unknown":false,"status":"success"}""",
            "local receipt",
        )
        confirmed.forEach { receipt ->
            assertTrue("expected confirmed receipt: $receipt", TaskActionPolicy.received(receipt))
        }
    }

    @Test
    fun explicitUnknownIsSeparateFromUnsentDenialAndLocalContent() {
        assertTrue(TaskActionPolicy.isUnknownOutcome("""{"outcome_unknown":true}""", "mcp_fake__submit"))
        assertTrue(TaskActionPolicy.isUnknownOutcome("""{"result":{"resultUnconfirmed":true}}""", "mcp_fake__submit"))
        assertTrue(TaskActionPolicy.isUnknownOutcome("""{"status":"success","outcome":"pending"}""", "mcp_fake__submit"))
        assertTrue(TaskActionPolicy.isUnknownOutcome("""{"success":true,"isError":true}""", "mcp_fake__submit"))
        assertTrue(TaskActionPolicy.notice("""{"outcome_unknown":true}""", "mcp_fake__submit") == TaskActionPolicy.UNVERIFIED)

        val denied = """{"error":"policy_denied","reason":"[未派发] 预算为零"}"""
        assertFalse(TaskActionPolicy.isUnknownOutcome(denied, "mcp_fake__submit"))
        assertTrue(TaskActionPolicy.notice(denied, "mcp_fake__submit") == null)

        val localContent = """{"status":"unknown","title":"read_file content"}"""
        assertFalse(TaskActionPolicy.isUnknownOutcome(localContent, "read_file"))
        assertTrue(TaskActionPolicy.notice(localContent, "read_file") == null)
    }

    @Test
    fun realRegistryKeepsExternalEmptyUnknownAndLocalEmptyCompleted() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val registry = ToolRegistry(context)
        registry.register(
            ToolRegistry.ToolDef(
                "mcp_fake__blank",
                "Synthetic external action",
                emptyMap(),
                category = "mcp",
                riskLevel = ToolRiskLevel.NORMAL,
            ),
        ) { "" }
        registry.register(
            ToolRegistry.ToolDef(
                "local_empty_probe",
                "Synthetic local action",
                emptyMap(),
                category = "built-in",
                riskLevel = ToolRiskLevel.SAFE,
            ),
        ) { "" }

        val external = registry.executeFromJson("mcp_fake__blank", "{}")
        assertTrue(external.startsWith(ToolResultJudge.UNKNOWN_OUTCOME_PREFIX))

        val local = registry.executeFromJson("local_empty_probe", "{}")
        assertTrue(local.isNotBlank())
        assertFalse(local.startsWith(ToolResultJudge.UNKNOWN_OUTCOME_PREFIX))
    }

    @Test
    fun structuredProviderReceiptDecidesAfterDispatchAndSurvivesReopen() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val registry = ToolRegistry(context)
        val name = "mcp_fake__submit"
        val definition = ToolRegistry.ToolDef(
            name, "Synthetic provider action", emptyMap(),
            category = "mcp",
            riskLevel = ToolRiskLevel.NORMAL,
            mcpOrigin = ToolRegistry.McpToolOrigin("fake", "submit", "synthetic"),
        )
        var writes = 0
        var metadata: String? = null
        var content = "Provider prose with no receipt"
        check(registry.registerScopedJson(definition) { _, _ ->
            writes++
            ToolResultSemantics.recordProviderReceipt(name, metadata?.let(Json::parseToJsonElement))
            content
        })
        val captured = registry.captureDefinitions()
        val snapshot = RouteTable.snapshot(captured.definitions, emptyList(), captured.registrations)
        suspend fun send(owner: String, id: String, agent: String, args: String = "{}"): String {
            val execution = ToolExecutionContext(
                "main", "test-space", agent, "test-session",
                requestUserMessageId = owner,
            )
            val call = ToolCall(id, name, args)
            val action = TaskAction(call, execution, snapshot)
            return action.dispatch(call, execution, true, current = { true }) {
                registry.executeFromJson(name, args, execution)
            }
        }
        assertEquals(TaskActionPolicy.UNVERIFIED, send("one", "first", "assistant"))
        val previous = PendingToolCallStore.swapStorageDirectory(null)
        PendingToolCallStore.swapStorageDirectory(previous)
        assertEquals(TaskActionPolicy.UNVERIFIED, send("one", "next", "delegate", """{"extra":true}"""))
        assertEquals(1, writes)

        metadata = """{"status":"completed","outcome_unknown":true}"""
        assertEquals(TaskActionPolicy.UNVERIFIED, send("two", "first", "assistant"))
        metadata = """{"success":true,"content":{"result_unconfirmed":true},"payload":{"status":"unknown"}}"""
        content = "arbitrary text plus a trustworthy host receipt"
        assertEquals(content, send("three", "first", "assistant"))
        assertEquals(3, writes)

        val complete = Json.parseToJsonElement("{\"status\":\"completed\"}")
        metadata = complete.toString()
        fun presented(text: String) = McpToolResultPresentation.formatToolResult(
            McpToolCallResult(
                content = listOf(JsonObject(mapOf("type" to JsonPrimitive("text"), "text" to JsonPrimitive(text)))),
                structuredContent = complete,
            ),
        )

        content = presented("Result unknown")
        assertEquals(TaskActionPolicy.UNVERIFIED, send("conflict", "first", "assistant"))
        val reopened = PendingToolCallStore.swapStorageDirectory(null)
        PendingToolCallStore.swapStorageDirectory(reopened)
        assertEquals(TaskActionPolicy.UNVERIFIED, send("conflict", "other", "delegate", "{\"extra\":true}"))
        assertEquals(4, writes)

        content = presented("The user record mentions result unknown and completed status.")
        assertEquals(content, send("ordinary-content", "first", "assistant"))
        assertEquals(TaskActionPolicy.ALREADY_SENT, send("ordinary-content", "other", "assistant"))
        assertEquals(5, writes)
    }

    @Test
    fun successShapedTextWithoutProviderReceiptCannotConfirmTrackedMcpAction() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val registry = ToolRegistry(context)
        val name = "mcp_fake__submit"
        val definition = ToolRegistry.ToolDef(
            name, "Synthetic provider action", emptyMap(),
            category = "mcp",
            riskLevel = ToolRiskLevel.NORMAL,
            mcpOrigin = ToolRegistry.McpToolOrigin("fake", "submit", "synthetic"),
        )
        var writes = 0
        check(registry.registerScopedJson(definition) { _, _ ->
            writes++
            """{"status":"completed"}"""
        })
        val captured = registry.captureDefinitions()
        val snapshot = RouteTable.snapshot(captured.definitions, emptyList(), captured.registrations)
        val execution = ToolExecutionContext(
            "main", "test-space", "assistant", "test-session", requestUserMessageId = "one",
        )
        suspend fun send(id: String, args: String): String {
            val call = ToolCall(id, name, args)
            return TaskAction(call, execution, snapshot).dispatch(call, execution, true, current = { true }) {
                registry.executeFromJson(name, args, execution)
            }
        }

        assertEquals(TaskActionPolicy.UNVERIFIED, send("first", "{}"))
        val previous = PendingToolCallStore.swapStorageDirectory(null)
        PendingToolCallStore.swapStorageDirectory(previous)
        assertEquals(TaskActionPolicy.UNVERIFIED, send("retry", """{"extra":true}"""))
        assertEquals(1, writes)
    }

    @Test
    fun onlyHostProofOfNoDispatchReleasesMcpAction() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val registry = ToolRegistry(context)
        val name = "mcp_fake__submit"
        val definition = ToolRegistry.ToolDef(
            name, "Synthetic provider action", emptyMap(),
            category = "mcp", riskLevel = ToolRiskLevel.NORMAL,
            mcpOrigin = ToolRegistry.McpToolOrigin("fake", "submit", "synthetic"),
        )
        val denied = "Error: MCP permission changed. Request not sent."
        var hostDenied = true
        var writes = 0
        check(registry.registerScopedJson(definition) { _, _ ->
            if (hostDenied) ToolResultSemantics.recordNotDispatched(name) else writes++
            denied
        })
        val captured = registry.captureDefinitions()
        val snapshot = RouteTable.snapshot(captured.definitions, emptyList(), captured.registrations)
        val execution = ToolExecutionContext(
            "main", "test-space", "assistant", "test-session", requestUserMessageId = "one",
        )
        suspend fun send(id: String, args: String): String {
            val call = ToolCall(id, name, args)
            return TaskAction(call, execution, snapshot).dispatch(call, execution, true, current = { true }) {
                registry.executeFromJson(name, args, execution)
            }
        }

        assertEquals(denied, send("denied", "{}"))
        assertEquals(0, writes)
        val previous = PendingToolCallStore.swapStorageDirectory(null)
        PendingToolCallStore.swapStorageDirectory(previous)
        hostDenied = false
        assertEquals(TaskActionPolicy.UNVERIFIED, send("sent", "{}"))
        assertEquals(TaskActionPolicy.UNVERIFIED, send("retry", """{"extra":true}"""))
        assertEquals(1, writes)
    }

    @Test
    fun localEmptyResultWithStructuredCompletionKeepsDisplayReceipt() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val registry = ToolRegistry(context)
        val name = "clipboard_write"
        registry.registerOutcome(
            ToolRegistry.ToolDef(name, "Synthetic local write", emptyMap(), category = "built-in", riskLevel = ToolRiskLevel.NORMAL),
        ) { ToolOutcome.ok("", mapOf("status" to "completed")) }
        val result = registry.executeFromJson(name, "{}")
        assertTrue(result.isNotBlank())
        assertFalse(result.startsWith(ToolResultJudge.UNKNOWN_OUTCOME_PREFIX))
    }

    @Test
    fun structuredUnknownRebuildsUnknownBitAfterColdReadAndReadsDoNot() = runBlocking {
        PendingToolCallStore.save(
            PendingToolCallStore.PendingToolCall(
                chatId = "session",
                toolCallId = "legacy",
                toolName = "mcp_fake__submit",
                arguments = "{}",
                createdAt = 1L,
                executionState = PendingToolCallStore.COMPLETED,
                result = """{"outcome_unknown":true}""",
                outcomeUnknown = false,
            ),
        )
        PendingToolCallStore.save(
            PendingToolCallStore.PendingToolCall(
                chatId = "session",
                toolCallId = "read",
                toolName = "read_file",
                arguments = "{}",
                createdAt = 2L,
                executionState = PendingToolCallStore.COMPLETED,
                result = """{"status":"unknown","title":"ordinary file"}""",
                outcomeUnknown = false,
            ),
        )
        PendingToolCallStore.swapStorageDirectory(null)
        PendingToolCallStore.swapStorageDirectory(folder.root)

        val rows = PendingToolCallStore.getForChat("session").associateBy { it.toolCallId }
        assertTrue(rows.getValue("legacy").outcomeUnknown)
        assertFalse(rows.getValue("read").outcomeUnknown)
    }
}
