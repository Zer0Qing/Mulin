package io.zer0.muse.ui.chat

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.muse.R
import io.zer0.muse.data.session.MessageMarkers
import io.zer0.muse.transformer.InternalMarkupSanitizer
import io.zer0.muse.ui.chat.Feedback82LoopbackModel.Response
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class Feedback82ConversationDeviceTest {
    @get:Rule val compose = createComposeRule()
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun sameModelRepliesAcrossTurnsAndReopenedHistory() {
        Feedback82LoopbackModel { index -> Response.completion(content = "Sample answer number $index.") }.use { server ->
            withFeedback82Chat(compose, server, stream = true) {
                repeat(3) { index ->
                    if (index == 2) {
                        open(other)
                        open(source)
                    }
                    val question = "Please answer sample question $index."
                    send(question)
                    awaitTerminal(server, minimumRequests = index + 1)
                    assertEquals(index + 1, server.requests.size)
                    val request = server.requests[index]
                    assertSourceRequest(request, question)
                    val replies = request.messages().filter { it["role"] == JsonPrimitive("assistant") }
                    assertTrue(replies.none { "tool_calls" in it })
                    if (index > 0) assertTrue(replies.any { it["content"].toString().contains("Sample answer number ${index - 1}.") })
                    body("Sample answer number $index.").assertIsDisplayed()
                    assertTrue(state.errors.isEmpty())
                    assertFalse(otherQuestion.content in request.toString())
                }
                assertEquals(3, transcript().count { it.role == MessageRole.ASSISTANT && it.content.isNotBlank() })
                open(other)
                assertOtherConversationUntouched()
            }
        }
    }

    @Test
    fun providerFilterShowsSpecificMessageAndDoesNotRepeatRequest() {
        Feedback82LoopbackModel { index -> if (index == 0) Response.filtered else Response.unexpected }.use { server ->
            withFeedback82Chat(compose, server, stream = true) {
                send(QUESTION)
                awaitTerminal(server)
                val label = context.getString(R.string.chat_failure_provider_filtered)
                body(label).assertIsDisplayed()
                assertTrue(state.errors.any { it.message == label && it.retryTarget == null })
                assertEquals(1, server.requests.size)
            }
        }
    }

    @Test
    fun thinkingAndReactionGetExactlyOneToolFreeAnswer() {
        Feedback82LoopbackModel { index ->
            when (index) {
                0 -> Response.completion(reasoning = ORIGINAL_MARKER, emoji = REACTION)
                1 -> Response.completion(content = ANSWER, reasoning = FOLLOW_UP_MARKER)
                else -> Response.unexpected
            }
        }.use { server ->
            withFeedback82Chat(compose, server, stream = true) {
                send(QUESTION)
                awaitTerminal(server)
                assertEquals(2, server.requests.size)
                assertAnswerPass(server, QUESTION)
                assertVisibleReply(QUESTION, ANSWER, keepOriginalThinking = true)
                assertReactionOnQuestion(REACTION)
                val reaction = reactions().single()
                assertTrue(transcript().none { it.role == MessageRole.TOOL || it.toolCallInfo != null })
                assertTrue(pending().isEmpty())

                open(other)
                body(ANSWER).assertDoesNotExist()
                reaction(REACTION).assertDoesNotExist()
                assertOtherConversationUntouched()
                open(source)
                assertVisibleReply(QUESTION, ANSWER, keepOriginalThinking = true)
                assertReactionOnQuestion(REACTION)
                assertEquals(reaction, reactions().single())
                assertEquals(2, server.requests.size)
            }
        }
    }

    @Test
    fun normalStopWithOnlyThinkingGetsExactlyOneAnswer() {
        Feedback82LoopbackModel { index ->
            when (index) {
                0 -> Response.completion(reasoning = ORIGINAL_MARKER)
                1 -> Response.completion(content = ANSWER, reasoning = FOLLOW_UP_MARKER)
                else -> Response.unexpected
            }
        }.use { server ->
            withFeedback82Chat(compose, server) {
                send(QUESTION)
                awaitTerminal(server)
                assertEquals(2, server.requests.size)
                assertAnswerPass(server, QUESTION)
                assertVisibleReply(QUESTION, ANSWER, keepOriginalThinking = true)
                assertTrue(reactions().isEmpty())
                assertTrue(pending().isEmpty())
            }
        }
    }

    @Test
    fun twoThinkingOnlyStopsOfferRetryForTheSameQuestion() {
        Feedback82LoopbackModel { index ->
            when (index) {
                0 -> Response.completion(reasoning = ORIGINAL_MARKER)
                1 -> Response.completion(reasoning = FOLLOW_UP_MARKER)
                2 -> Response.completion(content = ANSWER)
                else -> Response.unexpected
            }
        }.use { server ->
            withFeedback82Chat(compose, server) {
                send(QUESTION)
                awaitTerminal(server)
                assertEquals(2, server.requests.size)
                assertAnswerPass(server, QUESTION)
                val questionId = transcript().single { it.role == MessageRole.USER }.id
                val replyId = assertMissingReply().id
                assertTrue(reactions().isEmpty())
                assertTrue(pending().isEmpty())

                compose.onNodeWithText(context.getString(R.string.chat_reply_missing_retry))
                    .assertIsDisplayed().assertIsEnabled().performClick()

                awaitTerminal(server, minimumRequests = 3)
                assertEquals(3, server.requests.size)
                assertSourceRequest(server.requests.last(), QUESTION)
                assertTrue(ORIGINAL_MARKER !in server.requests.last().toString())
                assertTrue(FOLLOW_UP_MARKER !in server.requests.last().toString())
                assertVisibleReply(QUESTION, ANSWER)
                assertEquals(questionId, transcript().single { it.role == MessageRole.USER }.id)
                assertEquals(replyId, transcript().single { it.role == MessageRole.ASSISTANT }.id)
                body(context.getString(R.string.chat_reply_missing)).assertDoesNotExist()
                assertTrue(reactions().isEmpty())
                assertTrue(pending().isEmpty())
            }
        }
    }

    @Test
    fun aVisibleAnswerWithReactionStaysOnOneRequest() {
        Feedback82LoopbackModel { index ->
            if (index == 0) {
                Response.completion(content = ANSWER, reasoning = ORIGINAL_MARKER, emoji = REACTION)
            } else {
                Response.unexpected
            }
        }.use { server ->
            withFeedback82Chat(compose, server, stream = true) {
                send(QUESTION)
                awaitTerminal(server)
                assertSourceRequest(server.requests.single(), QUESTION)
                assertVisibleReply(QUESTION, ANSWER, keepOriginalThinking = true)
                assertReactionOnQuestion(REACTION)
                assertTrue(pending().isEmpty())
            }
        }
    }

    @Test
    fun explicitlyRequestedEmojiAndGenuineShortAnswerNeedNoFollowUp() {
        val emojiQuestion = "Reply with only one emoji."
        val shortQuestion = "Answer in one word: is two plus two four?"
        Feedback82LoopbackModel { index ->
            when (index) {
                0 -> Response.completion(reasoning = ORIGINAL_MARKER, emoji = REACTION)
                1 -> Response.completion(content = "Yes.")
                else -> Response.unexpected
            }
        }.use { server ->
            withFeedback82Chat(compose, server) {
                send(emojiQuestion)
                awaitTerminal(server)
                assertSourceRequest(server.requests.single(), emojiQuestion)
                assertReactionOnQuestion(REACTION)
                assertTrue(state.errors.isEmpty())
                assertNoThinkingInBody()

                send(shortQuestion)
                awaitTerminal(server, minimumRequests = 2)
                assertEquals(2, server.requests.size)
                assertSourceRequest(server.requests.last(), shortQuestion)
                body("Yes.").assertIsDisplayed()
                val rows = transcript()
                assertTrue(rows.filter { it.role == MessageRole.USER }.map { it.content } == listOf(emojiQuestion, shortQuestion))
                assertTrue(rows.filter { it.role == MessageRole.ASSISTANT && it.content.isNotBlank() }.map { it.content } == listOf("Yes."))
                assertEquals(1, reactions().size)
                assertTrue(state.errors.isEmpty())
                assertNoThinkingInBody()
            }
        }
    }

    @Test
    fun rateLimitOnAnswerPassDoesNotStartAnotherRequest() {
        Feedback82LoopbackModel { index ->
            when (index) {
                0 -> Response.completion(reasoning = ORIGINAL_MARKER)
                1 -> Response.rateLimited
                else -> Response.unexpected
            }
        }.use { server ->
            withFeedback82Chat(compose, server) {
                send(QUESTION)
                awaitTerminal(server)
                assertEquals(2, server.requests.size)
                assertAnswerPass(server, QUESTION)
                assertMissingReply()
                assertEquals(1, transcript().count { it.role == MessageRole.USER })
                assertTrue(reactions().isEmpty())
                assertTrue(pending().isEmpty())
            }
        }
    }

    @Test
    fun rateLimitOnFirstRequestDoesNotStartAnAnswerPass() {
        Feedback82LoopbackModel { index -> if (index == 0) Response.rateLimited else Response.unexpected }.use { server ->
            withFeedback82Chat(compose, server) {
                send(QUESTION)
                awaitTerminal(server)
                assertSourceRequest(server.requests.single(), QUESTION)
                val error = state.errors.single { it.type == ChatErrorType.RateLimit }
                compose.onNodeWithContentDescription(context.getString(R.string.chat_error_cd, error.message)).assertIsDisplayed()
                assertEquals(1, transcript().count { it.role == MessageRole.USER })
                assertTrue(reactions().isEmpty())
                assertTrue(pending().isEmpty())
            }
        }
    }

    @Test
    fun stopBeforeCompletionDoesNotStartAnAnswerPass() {
        val release = CountDownLatch(1)
        Feedback82LoopbackModel { index ->
            if (index == 0) {
                check(release.await(20, TimeUnit.SECONDS))
                Response.completion(reasoning = ORIGINAL_MARKER, allowPeerClose = true)
            } else {
                Response.unexpected
            }
        }.use { server ->
            withFeedback82Chat(compose, server) {
                try {
                    send(QUESTION)
                    compose.waitUntil(10_000) { server.requests.size == 1 && isActive(source) }
                    stop()
                    awaitTerminal(server)
                } finally {
                    release.countDown()
                }
                compose.waitUntil(10_000) { server.finishedResponses >= 1 }
                open(other)
                assertOtherConversationUntouched()
                open(source)
                assertSourceRequest(server.requests.single(), QUESTION)
                assertEquals(1, transcript().count { it.role == MessageRole.USER })
                assertTrue(transcript().none { it.role == MessageRole.ASSISTANT && it.content.isNotBlank() })
                assertNoThinkingInBody()
                assertTrue(reactions().isEmpty())
                assertTrue(pending().isEmpty())
            }
        }
    }

    @Test
    fun anInFlightAnswerPassDoesNotReplyInTheNewConversation() {
        val release = CountDownLatch(1)
        Feedback82LoopbackModel { index ->
            when (index) {
                0 -> Response.completion(reasoning = ORIGINAL_MARKER)
                1 -> {
                    check(release.await(20, TimeUnit.SECONDS))
                    Response.completion(content = ANSWER, allowPeerClose = true)
                }
                else -> Response.unexpected
            }
        }.use { server ->
            withFeedback82Chat(compose, server) {
                try {
                    send(QUESTION)
                    compose.waitUntil(15_000) { server.requests.size == 2 && isActive(source) }
                    open(other)
                    assertFalse(isActive(other))
                } finally {
                    release.countDown()
                }
                compose.waitUntil(10_000) { server.finishedResponses >= 2 }
                awaitTerminal(server, minimumRequests = 2)
                assertEquals(2, server.requests.size)
                assertAnswerPass(server, QUESTION)
                body(ANSWER).assertDoesNotExist()
                assertOtherConversationUntouched()
                assertEquals(1, transcript(source).count { it.role == MessageRole.USER })
                assertTrue(transcript(source).count { it.role == MessageRole.ASSISTANT && it.content.isNotBlank() } <= 1)
                assertNoThinkingInBody()
            }
        }
    }

    @Test
    fun builtInPersonaReachesTheModelAsFullRenderedInstructions() {
        Feedback82LoopbackModel { index -> if (index == 0) Response.completion(content = ANSWER) else Response.unexpected }
            .use { server ->
                withFeedback82Chat(compose, server, useBuiltInAssistant = true) {
                    send(QUESTION)
                    awaitTerminal(server)
                    val request = server.requests.single()
                    assertSourceRequest(request, QUESTION)
                    assertEquals("default", assistant.id)
                    val char = Regex("\\{\\{\\s*char\\s*\\}\\}")
                    val user = Regex("\\{\\{\\s*user_name\\s*\\}\\}")
                    assertTrue(
                        "The shipped persona needs both identity placeholders",
                        char.containsMatchIn(assistant.systemPrompt) &&
                            user.containsMatchIn(assistant.systemPrompt),
                    )
                    val expected = user.replace(char.replace(assistant.systemPrompt.trim()) { assistant.name }) { "你" }
                    assertTrue(
                        "The shipped persona needs multiple sentences",
                        expected.split(Regex("[。！？.!?]+"))
                            .count(String::isNotBlank) >= 2,
                    )
                    val system = request.systemText()
                    assertTrue("The full rendered persona must reach the model", normalize(system).contains(normalize(expected)))
                    assertFalse(
                        "The request must resolve both persona placeholders",
                        char.containsMatchIn(system) || user.containsMatchIn(system),
                    )
                    assertVisibleReply(QUESTION, ANSWER)
                }
            }
    }

    private fun Feedback82ChatFixture.assertAnswerPass(server: Feedback82LoopbackModel, question: String) {
        val initial = server.requests.first()
        val fallback = server.requests[1]
        assertSourceRequest(initial, question)
        assertSourceRequest(fallback, question)
        assertTrue(
            "The answer pass must retain the originating persona",
            assistant.systemPrompt in initial.systemText() &&
                assistant.systemPrompt in fallback.systemText(),
        )
        val initialTools = initial["tools"] as? JsonArray
        assertTrue(
            initialTools.orEmpty().any { it.jsonObject["function"]?.jsonObject?.get("name")?.jsonPrimitive?.content == "react_message" },
        )
        assertTrue("The answer pass must have no executable tools", fallback["tools"] in listOf(null, JsonNull, JsonArray(emptyList())))
        assertTrue(
            "The answer pass must not replay tool calls or receipts",
            fallback.messages().none {
                it["role"]?.jsonPrimitive?.content == "tool" || "tool_calls" in it ||
                    it["tool_call_id"] !in listOf(null, JsonNull)
            },
        )
        val wire = fallback.toString()
        assertTrue("The answer pass must not retransmit thinking", ORIGINAL_MARKER !in wire && FOLLOW_UP_MARKER !in wire)
        assertTrue("The answer pass must not borrow the other conversation's history", otherQuestion.content !in wire)
    }

    private fun Feedback82ChatFixture.assertSourceRequest(request: JsonObject, question: String) {
        assertTrue("The request must use its original model", request["model"]?.jsonPrimitive?.content == model.id)
        val users = request.messages().filter { it["role"]?.jsonPrimitive?.content == "user" }
        val asked = JsonPrimitive(question)
        assertTrue(
            "The original question must occur once in request history",
            users.count { message ->
                val content = message.getValue("content")
                content == asked || (content as? JsonArray).orEmpty().any {
                    (it as? JsonObject)?.get("text") == asked
                }
            } == 1,
        )
    }

    private fun Feedback82ChatFixture.assertVisibleReply(question: String, answer: String, keepOriginalThinking: Boolean = false) {
        body(answer).assertIsDisplayed()
        val rows = transcript()
        assertTrue("Exactly one original question must persist", rows.filter { it.role == MessageRole.USER }.single().content == question)
        val reply = rows.single { it.role == MessageRole.ASSISTANT && it.content.isNotBlank() }
        assertTrue("Exactly one visible answer must persist", reply.content.trim() == answer)
        if (keepOriginalThinking) {
            assertTrue(
                "The original thinking must remain in its optional display field",
                reply.reasoning?.contains(ORIGINAL_MARKER) == true,
            )
        }
        assertNoThinkingInBody()
        assertTrue(state.errors.isEmpty())
    }

    private fun Feedback82ChatFixture.assertReactionOnQuestion(emoji: String) {
        reaction(emoji).assertIsDisplayed()
        val question = transcript().single { it.role == MessageRole.USER }
        val saved = reactions().single()
        assertEquals(question.id.toString(), saved.targetMessageId)
        assertEquals(assistant.id, saved.botId)
        assertEquals(emoji, saved.assetRef)
    }

    private fun Feedback82ChatFixture.assertOtherConversationUntouched() {
        body(otherQuestion.content).assertIsDisplayed()
        assertEquals(otherQuestion.id, transcript(other).single().id)
        assertTrue(reactions(other).isEmpty())
        assertTrue(pending(other).isEmpty())
    }

    private fun Feedback82ChatFixture.assertNoThinkingInBody() {
        assertTrue(
            "Assistant bodies must not contain thinking",
            transcript().none {
                it.role == MessageRole.ASSISTANT && (ORIGINAL_MARKER in it.content || FOLLOW_UP_MARKER in it.content)
            },
        )
    }

    private fun Feedback82ChatFixture.assertMissingReply(): UIMessage {
        val reply = transcript().single { it.role == MessageRole.ASSISTANT }
        assertEquals(MessageMarkers.NO_VISIBLE_REPLY, reply.content)
        assertEquals("", InternalMarkupSanitizer.exportContent(reply.content))
        body(MessageMarkers.NO_VISIBLE_REPLY).assertDoesNotExist()
        body(context.getString(R.string.chat_reply_missing)).assertIsDisplayed()
        assertNoThinkingInBody()
        assertTrue("Saving the recovery card must not raise a chat error", state.errors.isEmpty())
        return reply
    }

    private fun JsonObject.messages() = getValue("messages").jsonArray.map { it.jsonObject }

    private fun JsonObject.systemText() = messages().filter { it["role"]?.jsonPrimitive?.content == "system" }
        .joinToString("\n") { it.getValue("content").jsonPrimitive.content }

    private fun normalize(text: String) = text.replace(Regex("\\s+"), " ").trim()

    private companion object {
        const val QUESTION = "How should I group the chapters in a sample field guide?"
        const val ANSWER = "Group the chapters by habitat."
        const val REACTION = "👍"
        const val ORIGINAL_MARKER = "qa82-original-marker"
        const val FOLLOW_UP_MARKER = "qa82-follow-up-marker"
    }
}
