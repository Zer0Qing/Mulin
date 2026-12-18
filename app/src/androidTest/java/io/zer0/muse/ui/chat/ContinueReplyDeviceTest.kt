package io.zer0.muse.ui.chat

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.Model
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.ProviderType
import io.zer0.ai.core.UIMessage
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.session.MessageMarkers
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.ui.theme.MuseTheme
import java.io.DataInputStream
import java.io.Closeable
import java.net.InetAddress
import java.net.ServerSocket
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext

@RunWith(AndroidJUnit4::class)
class ContinueReplyDeviceTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun lengthLimitedReplyCanBeExtendedByExplicitRequest() = checkContinuation(interrupted = false)

    @Test
    fun interruptedReplyIsKeptWhenASeparateAnswerIsRequested() = checkContinuation(interrupted = true)

    private fun checkContinuation(interrupted: Boolean) {
        val koin = GlobalContext.get()
        val database = koin.get<MuseDb>()
        val repository = koin.get<SessionRepository>()
        val settings = koin.get<SettingsRepository>()
        val viewModel = koin.get<ChatViewModel>()
        val previousSession = viewModel.snapshot.currentSessionId
        val sessionId = UUID.randomUUID().toString()
        val providerId = UUID.randomUUID().toString()
        val model = Model(id = "continue-reply-fixture", providerId = providerId)
        val prefix = "Already written."
        val answer = if (interrupted) "A separate complete answer." else " Next paragraph completes this reply."
        val expected = if (interrupted) answer else prefix + answer
        val original = prefix + if (interrupted) MessageMarkers.interruptedSuffix else MessageMarkers.truncatedSuffix
        val reply = UIMessage(role = MessageRole.ASSISTANT, content = original)
        val buttonLabel = ApplicationProvider.getApplicationContext<Context>().getString(
            if (interrupted) R.string.ux89_reply_rewrite_body else R.string.chat_tool_resume_action,
        )
        try {
            ChatReplyTestServer(listOf(answer)).use { server ->
                val requestBodies = server.requests
                runBlocking {
                    settings.upsertProvider(
                        ProviderConfig(
                            id = providerId,
                            displayName = "Continue reply fixture",
                            type = ProviderType.OPENAI,
                            baseUrl = server.baseUrl,
                            apiKey = "fixture",
                            models = listOf(model),
                        ),
                    )
                    settings.saveSessionProviderOverride(sessionId, providerId)
                    settings.saveSessionModelOverride(sessionId, model.id)
                    database.sessionDao().insert(SessionEntity(sessionId, "Continue reply fixture", 1, 1))
                    repository.appendMessage(sessionId, UIMessage(role = MessageRole.USER, content = "Write a short reply"))
                    repository.appendMessage(sessionId, reply)
                }
                compose.setContent { MuseTheme { ChatScreen(onOpenProviderSettings = {}, viewModel = viewModel) } }
                compose.runOnIdle { viewModel.switchSession(sessionId) }
                compose.waitUntil(15_000) {
                    val state = viewModel.snapshot
                    effectiveChatSessionId(state) == sessionId && state.activeProviderId == providerId &&
                        state.selectedModelId == model.id && state.providers.any { it.id == providerId } &&
                        viewModel.messages.value.lastOrNull()?.id == reply.id
                }

                compose.onNodeWithText(buttonLabel).assertIsDisplayed().performClick()
                compose.waitUntil(15_000) {
                    requestBodies.size == 1 && !viewModel.snapshot.isStreaming &&
                        viewModel.messages.value.lastOrNull()?.content == expected
                }
                compose.onNodeWithText(buttonLabel).assertDoesNotExist()
                server.awaitResponses()

                val displayed = viewModel.messages.value.last { it.role == MessageRole.ASSISTANT }
                val originalFromStore = runBlocking { repository.getMessageById(reply.id.toString()) }
                val request = Json.parseToJsonElement(requestBodies.single()).jsonObject
                val sent = request.getValue("messages").jsonArray
                assertTrue(request["tools"]?.jsonArray.orEmpty().isEmpty())
                if (interrupted) {
                    assertTrue(displayed.id != reply.id)
                    assertEquals(original, originalFromStore?.content)
                    val reusedPartialRoles = sent.filter { prefix in it.toString() }
                        .map { it.jsonObject.getValue("role").jsonPrimitive.content }
                    assertTrue("The previous partial reply was sent in roles $reusedPartialRoles", reusedPartialRoles.isEmpty())
                } else {
                    assertEquals(reply.id, displayed.id)
                    assertEquals(expected, originalFromStore?.content)
                    val last = sent.last().jsonObject
                    assertEquals("assistant", last.getValue("role").jsonPrimitive.content)
                    assertEquals(prefix, last.getValue("content").jsonPrimitive.content)
                }
            }
        } finally {
            compose.runOnIdle { previousSession?.let(viewModel::switchSession) }
            runBlocking {
                settings.saveSessionModelOverride(sessionId, null)
                settings.saveSessionProviderOverride(sessionId, null)
                settings.deleteProvider(providerId)
                database.messageDao().deleteBySession(sessionId)
                database.sessionDao().deleteById(sessionId)
            }
        }
    }
}

internal class ChatReplyTestServer(
    replies: List<String?>,
    streamFrames: (Int) -> List<String> = { emptyList() },
    dropResponse: (Int) -> Boolean = { false },
    afterStreamFrame: ((responseIndex: Int, frameIndex: Int) -> Unit)? = null,
    jsonResponse: (Int) -> String? = { null },
    expectMemoryExtraction: Boolean = false,
    includeDoneFrame: (Int) -> Boolean = { true },
    beforeResponse: (Int) -> Unit = {},
) : Closeable {
    private val server = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
    private val listener = Executors.newSingleThreadExecutor()
    val baseUrl = "http://127.0.0.1:${server.localPort}/v1"
    val requests = CopyOnWriteArrayList<String>()
    val memoryRequests = CopyOnWriteArrayList<String>()
    private val responses = listener.submit {
        repeat(replies.size + if (expectMemoryExtraction) 1 else 0) {
            server.accept().use { connection ->
                connection.soTimeout = 5_000
                val input = DataInputStream(connection.getInputStream().buffered())
                val requestBody = readBody(input)
                val streaming = (io.zer0.common.AppJson.parseToJsonElement(requestBody).jsonObject["stream"] as? JsonPrimitive)
                    ?.booleanOrNull == true
                val index = requests.size
                val reply = if (expectMemoryExtraction && !streaming) {
                    check(memoryRequests.isEmpty()) { "Duplicate memory extraction" }
                    memoryRequests.add(requestBody)
                    """{"extractedEntities":[]}"""
                } else {
                    requests.add(requestBody)
                    beforeResponse(index)
                    replies[index]
                }
                if (dropResponse(index)) return@use
                val status = if (reply == null) "400 Bad Request" else "200 OK"
                val contentType = if (reply != null && streaming) "text/event-stream" else "application/json"
                val body = when {
                    reply == null -> """{"error":{"message":"Fixture rejected the request","type":"invalid_request_error"}}"""
                    streaming -> {
                        val frames = streamFrames(index).ifEmpty {
                            listOf("""{"choices":[{"delta":{"content":${JsonPrimitive(reply)}},"finish_reason":"stop"}]}""")
                        }
                        val events = if (includeDoneFrame(index)) frames + "[DONE]" else frames
                        events.joinToString("") { "data: $it\n\n" }
                    }
                    else -> jsonResponse(index)
                        ?: """{"choices":[{"message":{"role":"assistant","content":${JsonPrimitive(reply)}},"finish_reason":"stop"}]}"""
                }
                val bytes = body.toByteArray()
                connection.getOutputStream().apply {
                    write(
                        "HTTP/1.1 $status\r\nContent-Type: $contentType\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray(),
                    )
                    if (contentType == "text/event-stream" && afterStreamFrame != null) {
                        body.split("\n\n").filter(String::isNotEmpty).forEachIndexed { frameIndex, frame ->
                            write("$frame\n\n".toByteArray())
                            flush()
                            afterStreamFrame(index, frameIndex)
                        }
                        return@apply
                    }
                    write(bytes)
                    flush()
                }
            }
        }
        server.close()
    }

    fun awaitResponses() {
        responses.get(5, TimeUnit.SECONDS)
    }

    override fun close() {
        server.close()
        listener.shutdownNow()
    }

    @Suppress("DEPRECATION")
    private fun readBody(input: DataInputStream): String {
        check(input.readLine()?.startsWith("POST /v1/chat/completions ") == true)
        val headers = generateSequence(input::readLine).takeWhile(String::isNotEmpty)
        val length = headers.mapNotNull { header ->
            header.substringAfter(':', "").trim().toIntOrNull()
                ?.takeIf { header.substringBefore(':').equals("Content-Length", ignoreCase = true) }
        }.toList().single()
        return ByteArray(length).also(input::readFully).toString(Charsets.UTF_8)
    }
}
