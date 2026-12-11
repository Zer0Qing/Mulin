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
    fun lengthLimitedReplyCanRetryAFailedContinuationAndAppendInPlace() {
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
        val tail = " Next paragraph follows and completes the second half of this reply."
        val expected = prefix + tail
        val reply = UIMessage(role = MessageRole.ASSISTANT, content = prefix + MessageMarkers.truncatedSuffix)
        val buttonLabel = ApplicationProvider.getApplicationContext<Context>().getString(R.string.chat_tool_resume_action)
        try {
            ChatReplyTestServer(listOf(null, tail)).use { server ->
                val requestBodies = server.requests
                runBlocking {
                    settings.upsertProvider(ProviderConfig(
                        id = providerId,
                        displayName = "Continue reply fixture",
                        type = ProviderType.OPENAI,
                        baseUrl = server.baseUrl,
                        apiKey = "fixture",
                        models = listOf(model),
                    ))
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

                val button = compose.onNodeWithText(buttonLabel).assertIsDisplayed()
                button.performClick()
                compose.waitUntil(15_000) {
                    requestBodies.isNotEmpty() && !viewModel.snapshot.isStreaming &&
                        viewModel.messages.value.any { it.id == reply.id && it.content == MessageMarkers.markInterrupted(prefix) }
                }
                button.assertIsDisplayed().performClick()
                compose.waitUntil(15_000) {
                    requestBodies.size == 2 && !viewModel.snapshot.isStreaming &&
                        viewModel.messages.value.any { it.id == reply.id && it.content == expected }
                }
                button.assertDoesNotExist()
                server.awaitResponses()

                assertEquals(expected, runBlocking { repository.getMessageById(reply.id.toString()) }?.content)
                assertEquals(listOf(reply.id), viewModel.messages.value.filter { it.role == MessageRole.ASSISTANT }.map { it.id })
                requestBodies.forEach { body ->
                    val request = Json.parseToJsonElement(body).jsonObject
                    val last = request.getValue("messages").jsonArray.last().jsonObject
                    assertEquals("assistant", last.getValue("role").jsonPrimitive.content)
                    assertEquals(prefix, last.getValue("content").jsonPrimitive.content)
                    assertTrue(request["tools"]?.jsonArray.orEmpty().isEmpty())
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
    beforeResponse: (Int) -> Unit = {},
) : Closeable {
    private val server = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
    private val listener = Executors.newSingleThreadExecutor()
    val baseUrl = "http://127.0.0.1:${server.localPort}/v1"
    val requests = CopyOnWriteArrayList<String>()
    private val responses = listener.submit {
        replies.forEachIndexed { index, reply ->
            server.accept().use { connection ->
                connection.soTimeout = 5_000
                val input = DataInputStream(connection.getInputStream().buffered())
                val requestBody = readBody(input)
                requests.add(requestBody)
                val streaming = (io.zer0.common.AppJson.parseToJsonElement(requestBody).jsonObject["stream"] as? JsonPrimitive)
                    ?.booleanOrNull == true
                beforeResponse(index)
                if (dropResponse(index)) return@use
                val status = if (reply == null) "400 Bad Request" else "200 OK"
                val contentType = if (reply != null && streaming) "text/event-stream" else "application/json"
                val body = when {
                    reply == null -> """{"error":{"message":"Fixture rejected the request","type":"invalid_request_error"}}"""
                    streaming -> {
                        val frames = streamFrames(index).ifEmpty {
                            listOf("""{"choices":[{"delta":{"content":${JsonPrimitive(reply)}},"finish_reason":"stop"}]}""")
                        }
                        (frames + "[DONE]").joinToString("") { "data: $it\n\n" }
                    }
                    else -> jsonResponse(index)
                        ?: """{"choices":[{"message":{"role":"assistant","content":${JsonPrimitive(reply)}},"finish_reason":"stop"}]}"""
                }
                val bytes = body.toByteArray()
                connection.getOutputStream().apply {
                    write("HTTP/1.1 $status\r\nContent-Type: $contentType\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray())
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
