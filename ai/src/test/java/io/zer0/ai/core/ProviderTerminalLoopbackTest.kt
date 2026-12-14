package io.zer0.ai.core

import io.zer0.ai.ChatService
import io.zer0.ai.ProviderConfigStore
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.util.concurrent.TimeUnit

class ProviderTerminalLoopbackTest {
    @Test
    fun explicitEmptyStopsUseOneRequestThroughChatService() = runBlocking {
        val fixtures = mapOf(
            ProviderType.OPENAI to listOf(chatStop, "[DONE]"),
            ProviderType.OPENAI_RESPONSES to listOf(responsesStop),
            ProviderType.GEMINI to listOf(geminiStop),
            ProviderType.ANTHROPIC to listOf(claudeStop, claudeEnd),
        )
        for ((type, frames) in fixtures) {
            val events = exchange(type, sse(*frames.toTypedArray()))
            assertTrue(events.none { it is ChatStreamEvent.ContentDelta || it is ChatStreamEvent.FallbackNotice })
            assertTrue(ChatStopReason.isNormalCompletion(events.filterIsInstance<ChatStreamEvent.Done>().single().finishReason))
        }
    }

    @Test
    fun reasoningOnlyStopsPreserveReasoningWithoutAnyTextOrFallback() = runBlocking {
        val fixtures = mapOf(
            ProviderType.OPENAI to listOf("""{"choices":[{"delta":{"reasoning_content":"r"}}]}""", chatStop),
            ProviderType.OPENAI_RESPONSES to listOf("""{"type":"response.reasoning_summary_text.delta","delta":"r"}""", responsesStop),
            ProviderType.GEMINI to listOf("""{"candidates":[{"content":{"role":"model","parts":[{"text":"r","thought":true}]},"finishReason":"STOP"}]}"""),
            ProviderType.ANTHROPIC to listOf("""{"type":"content_block_delta","index":0,"delta":{"type":"thinking_delta","thinking":"r"}}""", claudeStop, claudeEnd),
        )
        for ((type, frames) in fixtures) {
            val events = exchange(type, sse(*frames.toTypedArray()))
            assertEquals(1, events.count { it is ChatStreamEvent.ReasoningDelta })
            assertTrue(events.none { it is ChatStreamEvent.ContentDelta || it is ChatStreamEvent.FallbackNotice })
            assertTrue(events.last() is ChatStreamEvent.Done)
        }
    }

    @Test
    fun nonStreamingResultsPreserveEmptyStopsReasoningSeparationAndImages() = runBlocking {
        val fixtures = mapOf(
            ProviderType.OPENAI to """{"choices":[{"message":{"content":null,"reasoning_content":"r"},"finish_reason":"stop"}]}""",
            ProviderType.OPENAI_RESPONSES to """{"status":"completed","output":[{"type":"reasoning","id":"id","content":[{"type":"text","text":"r"}]}]}""",
            ProviderType.GEMINI to """{"candidates":[{"content":{"role":"model","parts":[{"text":"r","thought":true},{"inlineData":{"mimeType":"image/png","data":"AA=="}}]},"finishReason":"STOP"}]}""",
            ProviderType.ANTHROPIC to """{"content":[{"type":"thinking","thinking":"r"}],"stop_reason":"end_turn"}""",
        )
        for ((type, body) in fixtures) {
            val events = exchange(type, json(body), streaming = false)
            assertTrue(events.none { it is ChatStreamEvent.ContentDelta || it is ChatStreamEvent.FallbackNotice })
            assertEquals(if (type == ProviderType.GEMINI) 1 else 0, events.count { it is ChatStreamEvent.ImageDelta })
            assertTrue(events.last() is ChatStreamEvent.Done)
        }
    }

    @Test
    fun chatTailTextAndUsageBeforeDoneAreKeptOnce() = runBlocking {
        val events = exchange(
            ProviderType.OPENAI,
            sse(
                chatStop,
                """{"choices":[{"delta":{"content":"A"}}],"usage":{"total_tokens":2}}""",
                "[DONE]",
                """{"choices":[{"delta":{"content":"discard"}}]}""",
            ),
        )
        assertEquals(listOf("A"), events.filterIsInstance<ChatStreamEvent.ContentDelta>().map { it.delta })
        assertEquals(1, events.count { it is ChatStreamEvent.UsageDelta })
        assertEquals(ChatStreamEvent.Done("stop"), events.last())
    }

    @Test
    fun chatCompletionsDoneMarkerAloneNormalizesToExplicitStop() = runBlocking {
        val events = exchange(
            ProviderType.OPENAI,
            sse(
                """{"choices":[{"delta":{"reasoning_content":"draft"}}]}""",
                "[DONE]",
            ),
        )
        assertEquals(ChatStreamEvent.Done("stop"), events.last())
        assertEquals(1, events.count { it is ChatStreamEvent.ReasoningDelta })
        assertTrue(events.none { it is ChatStreamEvent.ContentDelta || it is ChatStreamEvent.FallbackNotice })
    }

    @Test
    fun chatCompletionsRejectNamelessToolWithoutReplayingTheRequest() = runBlocking {
        val namelessTool = """{"index":0,"id":"call_fixture","function":{"name":"","arguments":"{}"}}"""
        val events = exchange(
            ProviderType.OPENAI,
            sse(
                """{"choices":[{"delta":{"tool_calls":[$namelessTool]},"finish_reason":"tool_calls"}]}""",
                "[DONE]",
            ),
        )
        assertTrue(events.single() is ChatStreamEvent.Error)
    }

    @Test
    fun geminiSafetyCodesReachTheAppAsRecognizableErrors() = runBlocking {
        for (reason in listOf("SAFETY", "IMAGE_RECITATION", "MODEL_ARMOR")) {
            val events = exchange(
                ProviderType.GEMINI,
                sse(
                    """{"candidates":[{"finishReason":"$reason"}]}""",
                ),
            )
            assertTrue(ChatStopReason.isSafetyError(events.filterIsInstance<ChatStreamEvent.Error>().single().message))
            assertTrue(events.none { it is ChatStreamEvent.Done || it is ChatStreamEvent.FallbackNotice })
        }
    }

    @Test
    fun privateReasoningOnlyStopsFailWhileUnsentFactsKeepTheNormalTerminal() = runBlocking {
        val reasoning = """{"choices":[{"delta":{"reasoning_content":"fixture"}}]}"""
        val facts = "Synthetic authorized context"
        for (allowFacts in listOf(true, false)) {
            MockWebServer().use { server ->
                server.start(InetAddress.getLoopbackAddress(), 0)
                server.enqueue(sse(reasoning, "[DONE]"))
                val events = collect(server, ProviderType.OPENAI, streaming = true, privateFacts = { facts.takeIf { allowFacts } })
                val request = requireNotNull(server.takeRequest(1, TimeUnit.SECONDS)).body.readUtf8()
                assertEquals(allowFacts, facts in request)
                assertEquals(1, server.requestCount)
                assertTrue(events.none { it is ChatStreamEvent.FallbackNotice || it is ChatStreamEvent.ContentDelta })
                if (allowFacts) {
                    assertTrue(events.single() is ChatStreamEvent.Error)
                } else {
                    assertEquals(ChatStreamEvent.Done("stop"), events.last())
                    assertEquals(1, events.count { it is ChatStreamEvent.ReasoningDelta })
                }
            }
        }
    }

    @Test
    fun authorizedPrivateStreamKeepsItsVisibleAnswerWithASingleRequest() = runBlocking {
        MockWebServer().use { server ->
            server.start(InetAddress.getLoopbackAddress(), 0)
            server.enqueue(sse("""{"choices":[{"delta":{"content":"4"}}]}""", "[DONE]"))
            val events = collect(server, ProviderType.OPENAI, streaming = true, privateFacts = { "Synthetic authorized context" })
            assertEquals(listOf(ChatStreamEvent.ContentDelta("4"), ChatStreamEvent.Done("stop")), events)
            assertEquals(1, server.requestCount)
        }
    }

    @Test
    fun responsesTailUsesOnlyTheMissingSuffixAndDoesNotRepeatFinalSnapshots() = runBlocking {
        val events = exchange(
            ProviderType.OPENAI_RESPONSES,
            sse(
                """{"type":"response.output_text.delta","output_index":0,"content_index":0,"delta":"A"}""",
                """{"type":"response.output_text.done","output_index":0,"content_index":0,"text":"AB"}""",
                """{"type":"response.output_text.done","output_index":0,"content_index":1,"text":"C"}""",
                """{"type":"response.completed","response":{"status":"completed","output_text":"ABCD"}}""",
                "[DONE]",
            ),
        )
        assertEquals(listOf("A", "B", "C", "D"), events.filterIsInstance<ChatStreamEvent.ContentDelta>().map { it.delta })
        assertEquals(ChatStreamEvent.Done("completed"), events.last())
    }

    @Test
    fun responsesRejectInvalidTerminalObjectsBeforeUsingTheirSnapshots() = runBlocking {
        val invalidFrames = listOf(
            """{"type":"response.completed"}""",
            """{"type":"response.completed","response":{"output":[]}}""",
            """{"type":"response.incomplete","response":{"status":"completed"}}""",
            """{"type":"response.completed","response":{"status":"incomplete"}}""",
            """{"type":"response.completed","response":{"status":"in_progress"}}""",
            """{"type":"response.completed","response":{"status":"unexpected","output":[$responseTool]}}""",
        )
        for (frame in invalidFrames) {
            val events = exchange(ProviderType.OPENAI_RESPONSES, sse(responseText, frame, responsesStop))
            assertEquals(listOf(ChatStreamEvent.ContentDelta("A")), events.filterIsInstance<ChatStreamEvent.ContentDelta>())
            assertTrue(events.last() is ChatStreamEvent.Error)
            assertEquals(2, events.size)
        }
    }

    @Test
    fun responsesCannotReleaseAnAlreadySeenToolWithoutAValidTerminal() = runBlocking {
        val toolFrame = """{"type":"response.output_item.done","item":$responseTool}"""
        val invalidTerminal = """{"type":"response.completed"}"""
        for (frames in listOf(listOf(toolFrame), listOf(toolFrame, invalidTerminal))) {
            val events = exchange(ProviderType.OPENAI_RESPONSES, sse(*frames.toTypedArray()))
            assertEquals(1, events.filterIsInstance<ChatStreamEvent.ToolCallDelta>().size)
            assertTrue(events.last() is ChatStreamEvent.Error || events.last() is ChatStreamEvent.StreamInterrupted)
            assertTrue(events.none { it is ChatStreamEvent.Done || it is ChatStreamEvent.FallbackNotice })
        }
    }

    @Test
    fun responsesKeepLegalTruncationAndEmitIdenticalFinalTextOnce() = runBlocking {
        val incomplete = """{"type":"response.incomplete","response":{"status":"incomplete","incomplete_details":{"reason":"max_output_tokens"},"output_text":"A"}}"""
        val events = exchange(ProviderType.OPENAI_RESPONSES, sse(responseText, incomplete))
        assertEquals(listOf(ChatStreamEvent.ContentDelta("A"), ChatStreamEvent.Done("max_output_tokens")), events)
    }

    @Test
    fun responsesEmitOneToolSnapshotAcrossItemAndTerminal() = runBlocking {
        val events = exchange(
            ProviderType.OPENAI_RESPONSES,
            sse(
                """{"type":"response.output_item.done","item":$responseTool}""",
                """{"type":"response.completed","response":{"status":"completed","output":[$responseTool]}}""",
            ),
        )
        val tool = events.filterIsInstance<ChatStreamEvent.ToolCallDelta>().single()
        assertEquals("call_fixture", tool.id)
        assertEquals("{}", tool.argumentsDelta)
        assertEquals(ChatStreamEvent.Done("completed"), events.last())
    }

    @Test
    fun geminiUsageOnlyFrameDoesNotTerminateBeforeTailTextOrImage() = runBlocking {
        val events = exchange(
            ProviderType.GEMINI,
            sse(
                """{"candidates":[{"content":{"role":"model","parts":[{"text":"A"}]}}]}""",
                """{"usageMetadata":{"totalTokenCount":3}}""",
                """{"candidates":[{"content":{"role":"model","parts":[{"text":"B"},{"inlineData":{"mimeType":"image/png","data":"AA=="}}]},"finishReason":"STOP"}]}""",
                """{"usageMetadata":{"totalTokenCount":5}}""",
            ),
        )
        assertEquals(listOf("A", "B"), events.filterIsInstance<ChatStreamEvent.ContentDelta>().map { it.delta })
        assertEquals(1, events.count { it is ChatStreamEvent.ImageDelta })
        assertEquals(2, events.count { it is ChatStreamEvent.UsageDelta })
        assertEquals(ChatStreamEvent.Done("STOP"), events.last())
    }

    @Test
    fun candidatesAndTransportMarkersAloneCannotSealAnIncompleteResponse() = runBlocking {
        val fixtures = mapOf(
            ProviderType.OPENAI to listOf("""{"choices":[{"delta":{"content":"A"}}]}"""),
            ProviderType.OPENAI_RESPONSES to listOf("""{"type":"response.output_text.delta","delta":"A"}""", "[DONE]"),
            ProviderType.GEMINI to listOf("""{"candidates":[{"content":{"role":"model","parts":[{"text":"A"}]}}]}""", """{"usageMetadata":{"totalTokenCount":3}}"""),
            ProviderType.ANTHROPIC to listOf("""{"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"A"}}""", claudeStop),
        )
        for ((type, frames) in fixtures) {
            val events = exchange(type, sse(*frames.toTypedArray()))
            assertEquals(1, events.count { it is ChatStreamEvent.ContentDelta })
            assertTrue(events.none { it is ChatStreamEvent.Done || it is ChatStreamEvent.FallbackNotice })
            assertTrue(events.last() is ChatStreamEvent.StreamInterrupted)
        }
    }

    @Test
    fun aClaimedToolRoundWithNoToolFrameEndsWithProtocolErrorAndOneRequest() = runBlocking {
        val chat = exchange(
            ProviderType.OPENAI,
            sse(
                """{"choices":[{"delta":{"reasoning_content":"r"},"finish_reason":"tool_calls"}]}""",
                "[DONE]",
            ),
        )
        val claude = exchange(
            ProviderType.ANTHROPIC,
            sse(
                """{"type":"message_delta","delta":{"stop_reason":"tool_use"}}""",
                claudeEnd,
            ),
        )
        for (events in listOf(chat, claude)) {
            assertTrue(events.last() is ChatStreamEvent.Error)
            assertTrue(
                events.none { it is ChatStreamEvent.Done || it is ChatStreamEvent.ToolCallDelta || it is ChatStreamEvent.ContentDelta },
            )
        }
    }

    @Test
    fun claudeToolDeltasKeepIdentityAndEmptyObjectCallsComplete() = runBlocking {
        val events = exchange(
            ProviderType.ANTHROPIC,
            sse(
                """{"type":"content_block_start","index":2,"content_block":{"type":"tool_use","id":"call_a","name":"echo","input":{}}}""",
                """{"type":"content_block_delta","index":2,"delta":{"type":"input_json_delta","partial_json":"{\"x\":"}}""",
                """{"type":"content_block_delta","index":2,"delta":{"type":"input_json_delta","partial_json":"1}"}}""",
                """{"type":"content_block_stop","index":2}""",
                """{"type":"content_block_start","index":4,"content_block":{"type":"tool_use","id":"call_b","name":"echo","input":{}}}""",
                """{"type":"content_block_stop","index":4}""",
                """{"type":"message_delta","delta":{"stop_reason":"tool_use"}}""",
                claudeEnd,
            ),
        )
        val reducer = ChatEventReducer()
        events.forEach(reducer::reduce)
        assertEquals(listOf("call_a", "call_b"), reducer.toResult().toolCalls.map { it.id })
        assertEquals(listOf("""{"x":1}""", "{}"), reducer.toResult().toolCalls.map { it.arguments })
        assertEquals(ChatStreamEvent.Done("tool_use"), events.last())
    }

    @Test
    fun refusalsAreVisibleOrExplicitInBothOpenAiProtocols() = runBlocking {
        val chat = exchange(
            ProviderType.OPENAI,
            sse(
                """{"choices":[{"delta":{"refusal":"No"},"finish_reason":"stop"}]}""",
                "[DONE]",
            ),
        )
        val responses = exchange(
            ProviderType.OPENAI_RESPONSES,
            sse(
                """{"type":"response.refusal.delta","delta":"N"}""",
                """{"type":"response.refusal.done","refusal":"No"}""",
                """{"type":"response.completed","response":{"status":"completed","output":[{"type":"message","content":[{"type":"refusal","refusal":"No"}]}]}}""",
            ),
        )
        for (events in listOf(chat, responses)) {
            assertEquals("No", events.filterIsInstance<ChatStreamEvent.ContentDelta>().joinToString("") { it.delta })
            assertEquals(ChatStreamEvent.Done("refusal"), events.last())
            assertFalse(ChatStopReason.isNormalCompletion("refusal"))
        }
    }

    @Test
    fun inBandRateLimitsNeverBecomeEmptySuccesses() = runBlocking {
        val fixtures = mapOf(
            ProviderType.OPENAI to """{"error":{"code":"rate_limit_exceeded"}}""",
            ProviderType.OPENAI_RESPONSES to """{"type":"error","code":"rate_limit_exceeded"}""",
            ProviderType.GEMINI to """{"error":{"code":429}}""",
            ProviderType.ANTHROPIC to """{"type":"error","error":{"type":"rate_limit_error"}}""",
        )
        for ((type, frame) in fixtures) {
            val events = exchange(type, sse(frame))
            val terminal = events.filterIsInstance<ChatStreamEvent.Error>().single()
            assertTrue((terminal.throwable as? ProviderException)?.providerError is ProviderError.RateLimit)
            assertEquals(1, events.size)
        }
    }

    @Test
    fun endpointCompatibilitySwitchIsReportedAndHasOneAdditionalRequest() = runBlocking {
        for (streaming in listOf(true, false)) {
            MockWebServer().use { server ->
                server.start(InetAddress.getLoopbackAddress(), 0)
                server.enqueue(MockResponse().setResponseCode(404))
                server.enqueue(
                    if (streaming) {
                        sse(chatStop, "[DONE]")
                    } else {
                        json(
                            """{"choices":[{"message":{"content":null},"finish_reason":"stop"}]}""",
                        )
                    },
                )
                val events = collect(server, ProviderType.OPENAI_RESPONSES, streaming)
                assertEquals(1, events.count { it is ChatStreamEvent.FallbackNotice })
                assertEquals(ChatStreamEvent.Done("stop"), events.last())
                assertEquals(2, server.requestCount)
                assertEquals("/v1/responses", server.takeRequest(1, TimeUnit.SECONDS)?.path)
                assertEquals("/v1/chat/completions", server.takeRequest(1, TimeUnit.SECONDS)?.path)
            }
        }
    }

    private suspend fun exchange(type: ProviderType, response: MockResponse, streaming: Boolean = true): List<ChatStreamEvent> =
        MockWebServer().use { server ->
            server.start(InetAddress.getLoopbackAddress(), 0)
            server.enqueue(response)
            val events = collect(server, type, streaming)
            assertEquals(1, server.requestCount)
            assertTrue(server.takeRequest(1, TimeUnit.SECONDS) != null)
            events
        }

    private suspend fun collect(
        server: MockWebServer,
        type: ProviderType,
        streaming: Boolean,
        privateFacts: (suspend () -> String?)? = null,
    ): List<ChatStreamEvent> {
        val config = ProviderConfig("fixture", "Fixture", type, server.url("/v1").toString(), "fixture")
        val model = Model("fixture-model", providerId = config.id, supportsStreaming = streaming)
        val service = ChatService(object : ProviderConfigStore {
            override suspend fun get() = config
            override suspend fun getAllProviders() = listOf(config)
        })
        return withTimeout(5_000) {
            service.streamChat(
                listOf(UIMessage(role = MessageRole.USER, content = "fixture")),
                model = model,
                providerConfig = config,
                privateFacts = privateFacts,
            ).toList()
        }
    }

    private fun sse(vararg frames: String) = MockResponse().setHeader("Content-Type", "text/event-stream")
        .setBody(frames.joinToString("") { "data: $it\n\n" })

    private fun json(body: String) = MockResponse().setHeader("Content-Type", "application/json").setBody(body)

    private companion object {
        const val chatStop = """{"choices":[{"delta":{},"finish_reason":"stop"}]}"""
        const val responseText = """{"type":"response.output_text.delta","delta":"A"}"""
        const val responseTool = """{"type":"function_call","id":"item_fixture","call_id":"call_fixture","name":"fixture","arguments":"{}"}"""
        const val responsesStop = """{"type":"response.completed","response":{"status":"completed","output":[]}}"""
        const val geminiStop = """{"candidates":[{"finishReason":"STOP"}]}"""
        const val claudeStop = """{"type":"message_delta","delta":{"stop_reason":"end_turn"}}"""
        const val claudeEnd = """{"type":"message_stop"}"""
    }
}
