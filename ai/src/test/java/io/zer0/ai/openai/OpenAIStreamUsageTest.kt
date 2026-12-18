package io.zer0.ai.openai

import io.zer0.ai.core.ChatRequest
import io.zer0.ai.core.ChatStreamEvent
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.Model
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.ProviderError
import io.zer0.ai.core.ProviderException
import io.zer0.ai.core.ProviderType
import io.zer0.ai.core.UIMessage
import io.zer0.ai.core.withFirstEventWatchdog
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenAIStreamUsageTest {
    @Test
    fun `both stream endpoints return Retry-After without rotating credentials`() = runBlocking {
        for (type in listOf(ProviderType.OPENAI, ProviderType.OPENAI_RESPONSES)) {
            MockWebServer().use { server ->
                repeat(2) {
                    server.enqueue(MockResponse().setResponseCode(429).setHeader("Retry-After", "37"))
                }
                val provider = OpenAIProvider(
                    ProviderConfig("rate-fixture-$type", "Rate fixture", type, server.url("/v1").toString(), "fixture-a,fixture-b"),
                )
                val request = ChatRequest(
                    model = Model(id = "gpt-4.1-mini", providerId = "rate-fixture-$type"),
                    messages = listOf(UIMessage(role = MessageRole.USER, content = "Local test")),
                )
                val event = withTimeout(5_000) {
                    provider.streamChat(request)
                        .withFirstEventWatchdog(fallback = { error("An HTTP error must terminate the stream") })
                        .toList().filterIsInstance<ChatStreamEvent.Error>().single()
                }
                val error = (event.throwable as? ProviderException)?.providerError as? ProviderError.RateLimit
                assertEquals(37, error?.retryAfterSec)
                assertEquals(1, server.requestCount)
            }
        }
    }

    @Test
    fun `receives trailing usage before completing the reply`() = runBlocking {
        val events = streamReply(
            """{"choices":[],"usage":{"prompt_tokens":81,"completion_tokens":15,"total_tokens":96}}""",
            "[DONE]",
        )

        val usage = events.filterIsInstance<ChatStreamEvent.UsageDelta>().single().usage
        assertEquals(81, usage.promptTokens)
        assertEquals(15, usage.completionTokens)
        assertEquals(ChatStreamEvent.Done("length"), events.last())
    }

    @Test
    fun `retains the finish reason when the gateway omits usage and closes`() = runBlocking {
        val events = streamReply()

        assertTrue(events.none { it is ChatStreamEvent.UsageDelta })
        assertEquals(ChatStreamEvent.Done("length"), events.last())
    }

    @Test
    fun `chat completions EOF after text requires an explicit finish`() = runBlocking {
        val events = streamFrames(
            ProviderType.OPENAI,
            listOf("""{"choices":[{"delta":{"content":"Partial reply"}}]}"""),
        )
        assertTrue(events.last() is ChatStreamEvent.StreamInterrupted)
        assertTrue(events.none { it is ChatStreamEvent.Done })
    }

    @Test
    fun `responses incomplete max output length retains its reason`() = runBlocking {
        val events = streamFrames(
            ProviderType.OPENAI_RESPONSES,
            listOf(
                """{"type":"response.output_text.delta","delta":"Partial reply"}""",
                """{"type":"response.incomplete","response":{"status":"incomplete","incomplete_details":{"reason":"max_output_tokens"}}}""",
            ),
        )
        assertEquals(ChatStreamEvent.Done("max_output_tokens"), events.last())
    }

    private suspend fun streamFrames(type: ProviderType, frames: List<String>): List<ChatStreamEvent> = MockWebServer().use { server ->
        server.enqueue(
            MockResponse().setHeader("Content-Type", "text/event-stream")
                .setBody(frames.joinToString("") { "data: $it\n\n" }),
        )
        val provider = OpenAIProvider(
            ProviderConfig("eof-fixture", "EOF fixture", type, server.url("/v1").toString(), "fixture"),
        )
        val request = ChatRequest(
            model = Model(id = "gpt-4.1-mini", providerId = "eof-fixture"),
            messages = listOf(UIMessage(role = MessageRole.USER, content = "Say a sentence.")),
        )
        withTimeout(5_000) {
            provider.streamChat(request)
                .withFirstEventWatchdog(fallback = { error("Visible output must survive EOF") })
                .toList()
        }
    }

    private suspend fun streamReply(vararg tail: String): List<ChatStreamEvent> = MockWebServer().use { server ->
        val answer = """{"choices":[{"delta":{"content":"A long enough fixture reply."}}]}"""
        val end = """{"choices":[{"delta":{},"finish_reason":"length"}]}"""
        val body = (listOf(answer, end) + tail).joinToString("") { "data: $it\n\n" }
        server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody(body))
        val provider = OpenAIProvider(
            ProviderConfig("usage-fixture", "Usage fixture", ProviderType.OPENAI, server.url("/v1").toString(), "fixture"),
        )
        val request = ChatRequest(
            model = Model(id = "gpt-4.1-mini", providerId = "usage-fixture"),
            messages = listOf(UIMessage(role = MessageRole.USER, content = "Say a sentence.")),
        )
        val events = withTimeout(5_000) { provider.streamChat(request).toList() }
        assertTrue(requireNotNull(server.takeRequest(1, java.util.concurrent.TimeUnit.SECONDS)).body.readUtf8().contains("include_usage"))
        assertEquals(1, events.count { it is ChatStreamEvent.Done })
        events
    }
}
