package io.zer0.ai.openai

import io.zer0.ai.core.ChatRequest
import io.zer0.ai.core.ChatStreamEvent
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.Model
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.ProviderType
import io.zer0.ai.core.UIMessage
import io.zer0.common.Logger
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class StreamGuardTest {

    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        Logger.enabled = false
    }

    @After
    fun tearDown() {
        server.shutdown()
        Logger.enabled = true
    }

    private fun provider(type: ProviderType = ProviderType.OPENAI): OpenAIProvider = OpenAIProvider(
        ProviderConfig(
            id = "openai-test",
            displayName = "OpenAI Test",
            type = type,
            baseUrl = server.url("/v1").toString(),
            apiKey = "sk-test",
        ),
    )

    private fun request(content: String = "hello"): ChatRequest = ChatRequest(
        messages = listOf(UIMessage(role = MessageRole.USER, content = content)),
        model = Model(id = "gpt-4o-mini", providerId = "openai-test"),
        maxTokens = 64,
    )

    private fun sse(vararg events: String): MockResponse = MockResponse()
        .setHeader("Content-Type", "text/event-stream")
        .setSocketPolicy(SocketPolicy.DISCONNECT_AT_END)
        .setBody(events.joinToString(separator = "\n\n") { "data: $it\n" } + "\n\n")

    @Test
    fun unnamedToolArgumentsNeverBecomeText() = runBlocking {
        server.enqueue(
            sse(
                """{"choices":[{"index":0,"delta":{"content":"一二三四五六七八九十"},"finish_reason":null}]}""",
                """{"choices":[{"index":0,"delta":{"role":"assistant","tool_calls":[{"index":0,"id":"call_1",""" +
                    """"function":{"name":"","arguments":"{\"city\":\"北京\"}"}}]},"finish_reason":null}]}""",
                """{"choices":[{"index":0,"delta":{},"finish_reason":"stop"}]}""",
                """[DONE]""",
            ),
        )

        val events = withTimeout(10_000) { provider().streamChat(request()).toList() }

        assertEquals(1, events.count { it is ChatStreamEvent.ContentDelta })
        assertFalse(events.any { it is ChatStreamEvent.ToolCallDelta })
        assertTrue(events.last() is ChatStreamEvent.Error)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `reasoning 先到 content 滞后时不误回退`() = runBlocking {
        server.enqueue(
            sse(
                """{"choices":[{"index":0,"delta":{"role":"assistant","reasoning_content":"这是很长的一段思考过程"},"finish_reason":null}]}""",
                """{"choices":[{"index":0,"delta":{"content":"最终回答内容"},"finish_reason":null}]}""",
                """{"choices":[{"index":0,"delta":{},"finish_reason":"stop"}]}""",
                """[DONE]""",
            ),
        )

        val events = withTimeout(10_000) { provider().streamChat(request()).toList() }

        assertTrue("应输出 reasoning", events.any { it is ChatStreamEvent.ReasoningDelta })
        assertTrue("应输出 content", events.any { it is ChatStreamEvent.ContentDelta && it.delta == "最终回答内容" })
        assertTrue("应以 Done 结束", events.last() is ChatStreamEvent.Done)
    }

    @Test
    fun `空 finishReason 仍正常 Done`() = runBlocking {
        server.enqueue(
            sse(
                """{"choices":[{"index":0,"delta":{"content":"一二三四五六七八九十"},"finish_reason":""}]}""",
                """[DONE]""",
            ),
        )

        val events = withTimeout(10_000) { provider().streamChat(request()).toList() }

        assertTrue(events.any { it is ChatStreamEvent.ContentDelta })
        assertTrue("空 finishReason 后应正常 Done", events.last() is ChatStreamEvent.Done)
    }

    @Test
    fun `complete fast tool rounds do not request nonstreaming fallback`() = runBlocking {
        val tool = """{"choices":[{"index":0,"delta":{"tool_calls":[{"index":0,"id":"call_1",""" +
            """"function":{"name":"echo","arguments":"{\"text\":\"ok\"}"}}]},"finish_reason":"tool_calls"}]}"""
        val reasoning = """{"choices":[{"index":0,"delta":{"reasoning_content":"A longer reasoning fragment without answer text."}}]}"""
        for ((index, frames) in listOf(listOf(tool), listOf(reasoning, tool)).withIndex()) {
            server.enqueue(sse(*(frames + "[DONE]").toTypedArray()))
            val events = withTimeout(10_000) { provider().streamChat(request()).toList() }
            assertEquals(listOf("call_1"), events.filterIsInstance<ChatStreamEvent.ToolCallDelta>().map { it.id })
            assertTrue(events.none { it is ChatStreamEvent.FallbackNotice })
            assertTrue(events.last() is ChatStreamEvent.Done)
            assertEquals(index + 1, server.requestCount)
        }
    }

    @Test
    fun truncatedToolArgumentsAreNeverReplacedByAnotherGeneration() = runBlocking {
        server.enqueue(
            sse(
                """{"choices":[{"delta":{"tool_calls":[{"id":"call_partial","function":{"name":"echo","arguments":"{\"x\":"}}]},"finish_reason":"tool_calls"}]}""",
                "[DONE]",
            ),
        )
        val events = withTimeout(5_000) { provider().streamChat(request()).toList() }
        assertEquals("call_partial", events.filterIsInstance<ChatStreamEvent.ToolCallDelta>().single().id)
        assertTrue(events.last() is ChatStreamEvent.Error)
        assertTrue(events.none { it is ChatStreamEvent.Done || it is ChatStreamEvent.ContentDelta })
        assertEquals(1, server.requestCount)
    }

    @Test
    fun responsesOnlyFinalSnapshotAndArgumentsFirstStayOutOfVisibleText() = runBlocking {
        val item = """{"type":"function_call","id":"item","call_id":"call","name":"echo","arguments":"{\"x\":1}"}"""
        val added = """{"type":"response.output_item.added","item":$item}"""
        val args = """{"type":"response.function_call_arguments.delta","item_id":"item","delta":"{\"x\":1}"}"""
        val done = """{"type":"response.function_call_arguments.done","item_id":"item","arguments":"{\"x\":1}"}"""
        val snapshot = """{"type":"response.output_item.done","item":$item}"""
        val final = """{"type":"response.completed","response":{"status":"completed","output":[$item]}}"""
        val stops = """{"type":"response.completed","response":{"status":"completed","output":[]}}"""
        val combinations = listOf(
            listOf(final),
            listOf(args, added, snapshot, final),
            listOf(added, args, done, snapshot, final),
            listOf(added, done, stops),
            listOf(done, added, stops),
        )
        for (frames in combinations) {
            server.enqueue(sse(*frames.toTypedArray()))
            val result = withTimeout(5_000) { provider(ProviderType.OPENAI_RESPONSES).streamChat(request()).toList() }
            assertTrue(result.none { it is ChatStreamEvent.ContentDelta })
            val tool = result.filterIsInstance<ChatStreamEvent.ToolCallDelta>().single()
            assertEquals("call", tool.id)
            assertEquals("echo", tool.name)
            assertEquals("""{"x":1}""", tool.argumentsDelta)
            assertTrue(result.last() is ChatStreamEvent.Done)
        }
        assertEquals(combinations.size, server.requestCount)
    }

    @Test
    fun responsesWithoutNamesNeverEmitArgumentsAsTextOrRunATool() = runBlocking {
        server.enqueue(
            sse(
                """{"type":"response.function_call_arguments.delta","item_id":"partial","delta":"private"}""",
                """{"type":"response.completed","response":{"status":"completed","output":[]}}""",
            ),
        )
        val result = withTimeout(5_000) { provider(ProviderType.OPENAI_RESPONSES).streamChat(request()).toList() }
        assertTrue(result.none { it is ChatStreamEvent.ContentDelta || it is ChatStreamEvent.ToolCallDelta })
        assertTrue(result.last() is ChatStreamEvent.Error)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun singleAttemptPreventsEndpointFallback() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(404).setBody("not found"))
        server.enqueue(sse("""{"choices":[{"index":0,"delta":{"content":"second"},"finish_reason":"stop"}]}"""))
        val result = withTimeout(5_000) {
            provider(ProviderType.OPENAI_RESPONSES).streamChat(request().copy(singleAttempt = true)).toList()
        }
        assertEquals(1, server.requestCount)
        assertTrue(result.last() is ChatStreamEvent.Error)
    }

    @Test
    fun shortAnswerWithNormalStopIsNotSentTwice() = runBlocking {
        server.enqueue(
            sse(
                """{"choices":[{"index":0,"delta":{"content":"收到"},"finish_reason":"stop"}]}""",
                "[DONE]",
            ),
        )
        val events = withTimeout(10_000) { provider().streamChat(request()).toList() }
        assertEquals(1, server.requestCount)
        assertEquals(listOf("收到"), events.filterIsInstance<ChatStreamEvent.ContentDelta>().map { it.delta })
        assertTrue(events.last() is ChatStreamEvent.Done)
    }

    @Test
    fun reasoningOnlyStopIsDeliveredOnceWithoutTextOrFallback() = runBlocking {
        server.enqueue(
            sse(
                """{"choices":[{"delta":{"reasoning_content":"fixture"},"finish_reason":null}]}""",
                """{"choices":[{"delta":{},"finish_reason":"stop"}]}""",
                "[DONE]",
            ),
        )
        val events = withTimeout(5_000) { provider().streamChat(request()).toList() }
        assertEquals(1, events.count { it is ChatStreamEvent.ReasoningDelta })
        assertTrue(events.none { it is ChatStreamEvent.ContentDelta || it is ChatStreamEvent.FallbackNotice })
        assertEquals(ChatStreamEvent.Done("stop"), events.last())
        assertEquals(1, server.requestCount)
    }
}
