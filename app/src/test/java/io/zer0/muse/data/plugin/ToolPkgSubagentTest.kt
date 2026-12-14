package io.zer0.muse.data.plugin

import io.zer0.ai.ChatService
import io.zer0.ai.ProviderConfigStore
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.Model
import io.zer0.ai.core.NormalizedChatResult
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.ProviderSpecificConfig
import io.zer0.ai.core.ProviderType
import io.zer0.ai.core.UIMessage
import io.zer0.ai.core.ToolCall
import io.zer0.ai.core.ToolDefinition
import io.zer0.ai.core.UsageTokens
import io.zer0.common.AppJson
import io.zer0.muse.data.stats.UsageRecordDao
import io.zer0.muse.data.stats.UsageRecordEntity
import io.zer0.muse.data.stats.UsageRecorder
import io.zer0.muse.data.stats.UsageSource
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolPkgSubagentTest {
    private val echo = ToolDefinition("echo", "Echo synthetic input", """{"type":"object"}""")
    private val call = ToolCall("first", "echo", """{"text":"local"}""")
    private val request = AppJson.parseToJsonElement("""
        {"turns":[{"kind":"SYSTEM","content":"Use only evidence."},{"kind":"USER","content":"Test the fixture"}],
        "subTask":true,"subtaskMaxToolCalls":1}
    """.trimIndent()).jsonObject

    @Test fun delegatedResultUsesRealReceiptsAndDisablesToolsForTheFinalRound() = runTest {
        var calls = 0
        val events = mutableListOf<JsonObject>()
        val runner = ToolPkgSubagent(
            ToolPkgModelSnapshot(8192, 512),
            route = { history, tools, cap, onDelta ->
                assertTrue(cap in 1..512)
                if (history.size == 2) {
                    assertEquals(listOf(echo), tools)
                    NormalizedChatResult(toolCalls = listOf(call), usage = UsageTokens(promptTokens = 8))
                } else {
                    assertTrue(tools.isEmpty())
                    assertEquals("first", history.last().toolCallId)
                    assertEquals("[evidence id=tool-1] local", history.last().content)
                    onDelta("complete")
                    NormalizedChatResult(text = "complete", usage = UsageTokens(promptTokens = 12, completionTokens = 2))
                }
            },
            tools = listOf(echo),
            runTool = { name, id, args ->
                assertEquals("echo", name)
                assertTrue(id.endsWith(":tool-1"))
                calls++
                ToolPkgSubagent.ToolReceipt(true, true, requireNotNull(args.string("text")))
            },
            checkActive = {},
        )
        val result = runner.execute(request) { events.add(it) }
        val outcome = requireNotNull(result["outcome"]).jsonObject
        assertEquals(1, calls)
        assertEquals(20, result.int("inputTokens"))
        assertEquals("model_finished", outcome.string("reason"))
        assertEquals("complete", outcome.string("finalText"))
        assertEquals(1, outcome.int("executedToolCount"))
        assertEquals("echo", events.first().string("toolName"))
        assertEquals(events[1]["toolRecord"], outcome["tools"]?.jsonArray?.single())
        assertEquals("complete", events.last().string("text"))
    }

    @Test fun outOfScopeAndOverBudgetToolsNeverReachTheExecutor() = runTest {
        var rounds = 0
        val individual = call.copy(name = "delegate_agent")
        val deniedRunner = ToolPkgSubagent(
            ToolPkgModelSnapshot(8192, 512),
            route = { _, exposed, _, _ ->
                if (rounds++ == 0) NormalizedChatResult(toolCalls = listOf(individual))
                else {
                    assertTrue(exposed.isEmpty())
                    NormalizedChatResult(text = "Blocked")
                }
            },
            tools = listOf(echo),
            runTool = { _, _, _ -> error("Forbidden tool executed") },
            checkActive = {},
        )
        val denied = requireNotNull(deniedRunner.execute(request) {}["outcome"]).jsonObject
        assertEquals("permission_denied", denied.string("reason"))
        assertEquals(0, denied.int("executedToolCount"))
        assertFalse(requireNotNull(denied["tools"]).jsonArray.single().jsonObject.bool("executed"))

        val overBudget = ToolPkgSubagent(
            ToolPkgModelSnapshot(8192, 512),
            route = { _, _, _, _ -> NormalizedChatResult(toolCalls = listOf(call, call.copy(id = "second"))) },
            tools = listOf(echo),
            runTool = { _, _, _ -> error("Over-budget tool executed") },
            checkActive = {},
        )
        val blocked = requireNotNull(overBudget.execute(request) {}["outcome"]).jsonObject
        assertEquals("tool_budget_exhausted", blocked.string("reason"))
        assertTrue(requireNotNull(blocked["tools"]).jsonArray.isEmpty())
    }

    @Test fun privateProviderUsageIsRecordedOnceWithActualRoute() = runBlocking {
        val ledger = mutableListOf<UsageRecordEntity>()
        val dao = mockk<UsageRecordDao>()
        coEvery { dao.insert(capture(ledger)) } returns Unit
        MockWebServer().use { server ->
            val chunks = listOf(
                """{"choices":[{"index":0,"delta":{"content":"fixture"},"finish_reason":null}]}""",
                """{"choices":[],"usage":{"prompt_tokens":8,"completion_tokens":2,"total_tokens":10}}""",
                """{"choices":[{"index":0,"delta":{},"finish_reason":"stop"}]}""",
                "[DONE]",
            )
            server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream")
                .setBody(chunks.joinToString("") { "data: $it\n\n" }))
            val model = Model(id = "fixture-model", providerId = "scoped-provider")
            val provider = ProviderConfig(
                id = "scoped-provider", displayName = "Fixture", type = ProviderType.OPENAI,
                baseUrl = server.url("/v1").toString(), apiKey = "fixture", models = listOf(model),
                specific = ProviderSpecificConfig.OpenAI(),
            )
            val service = ChatService(object : ProviderConfigStore {
                override suspend fun get() = provider
            })
            val route = PluginModelBridge.PrivateRoute(provider, model, ToolPkgModelSnapshot(8192, 512))
            val output = route.stream(service, UsageRecorder(dao), listOf(UIMessage(role = MessageRole.USER, content = "test")), emptyList(), 32) {}
            assertEquals(output.error, "fixture", output.text)
            val entry = ledger.single()
            assertEquals(UsageSource.OTHER, entry.source)
            assertEquals(provider.id, entry.providerId)
            assertEquals(model.id, entry.modelId)
            assertEquals(8, entry.promptTokens)
            assertEquals(2, entry.completionTokens)
            assertEquals(1, server.requestCount)
        }
    }

    @Test fun providerReplayedToolIdDoesNotExecuteInALaterRound() = runTest {
        var sends = 0
        var executions = 0
        val runner = ToolPkgSubagent(
            ToolPkgModelSnapshot(8192, 512),
            route = { _, _, _, _ ->
                sends++
                NormalizedChatResult(toolCalls = listOf(call))
            },
            tools = listOf(echo),
            runTool = { _, _, _ ->
                executions++
                ToolPkgSubagent.ToolReceipt(true, true, "processed")
            },
            checkActive = {},
        )
        val twoTools = JsonObject(request + ("subtaskMaxToolCalls" to kotlinx.serialization.json.JsonPrimitive(2)))
        val outcome = runner.execute(twoTools) {}["outcome"]?.jsonObject
        assertEquals("tool_budget_exhausted", outcome?.string("reason"))
        assertEquals(1, outcome?.int("executedToolCount"))
        assertEquals(2, sends)
        assertEquals(1, executions)
    }

    @Test fun thresholdSummarizesOnlyTheLocalOlderTurnsAndKeepsTheCurrentTask() = runTest {
        val old = "stored facts ".repeat(25)
        val payload = AppJson.parseToJsonElement("""
            {"tokenUsageThreshold":0.25,"turns":[{"kind":"SYSTEM","content":"Initial instruction"},
            {"kind":"USER","content":"$old"},{"kind":"ASSISTANT","content":"$old"},
            {"kind":"USER","content":"Need the answer"}]}
        """.trimIndent()).jsonObject
        var rounds = 0
        val runner = ToolPkgSubagent(
            ToolPkgModelSnapshot(256, 32),
            route = { history, _, _, _ ->
                if (rounds++ == 0) {
                    assertTrue(history.last().content.contains("stored facts"))
                    assertFalse(history.last().content.contains("Need the answer"))
                    NormalizedChatResult(text = "Condensed facts")
                } else {
                    assertEquals(listOf("Initial instruction", "Condensed facts", "Need the answer"), history.map { it.content })
                    NormalizedChatResult(text = "Answer")
                }
            },
            tools = emptyList(),
            runTool = { _, _, _ -> error("The summary has no tools") },
            checkActive = {},
        )
        val result = requireNotNull(runner.execute(payload) {}["outcome"]).jsonObject
        assertEquals("Answer", result.string("finalText"))
        assertEquals(2, rounds)
    }

    @Test fun deadlineAndRevocationsCancelTheProducerEvenWithoutAnActiveReader() = runTest {
        for (change in listOf("deadline", "session", "permission", "plugin")) {
            var sourceCurrent = true
            var permissionCurrent = true
            var pluginCurrent = true
            var returned = false
            val started = CompletableDeferred<Unit>()
            val stopped = CompletableDeferred<Unit>()
            val lease = ToolPkgSubagentLease(
                timeoutMs = if (change == "deadline") 50 else 1000,
                isCurrent = { sourceCurrent && permissionCurrent && pluginCurrent },
                now = { testScheduler.currentTime * 1_000_000 },
            )
            val owner = launch {
                try {
                    lease.supervise {
                        started.complete(Unit)
                        awaitCancellation()
                    }
                    returned = true
                } finally {
                    stopped.complete(Unit)
                }
            }
            started.await()
            sourceCurrent = change != "session"
            permissionCurrent = change != "permission"
            pluginCurrent = change != "plugin"
            delay(ToolPkgTransfers.POLL_MS + 1)
            assertTrue(stopped.isCompleted)
            assertTrue(owner.isCancelled)
            assertFalse(returned)
            assertTrue(runCatching { lease.check() }.exceptionOrNull() is CancellationException)
        }
    }
}
