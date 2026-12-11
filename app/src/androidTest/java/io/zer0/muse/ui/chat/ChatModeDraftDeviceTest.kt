package io.zer0.muse.ui.chat

import android.content.Context
import android.graphics.Bitmap
import android.util.Base64
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.ai.core.AttachmentRef
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.Model
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.ProviderType
import io.zer0.ai.core.UIMessage
import io.zer0.common.AppJson
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.session.MessageOutboxEntity
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.ui.screen.HomeScreen
import io.zer0.muse.ui.theme.MuseTheme
import java.io.ByteArrayOutputStream
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import kotlin.uuid.Uuid

@RunWith(AndroidJUnit4::class)
class ChatModeDraftDeviceTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun homeTabsAndAgentAssistantChangesRestoreOnlyTheirOwnComposers() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val koin = GlobalContext.get()
        val database = koin.get<MuseDb>()
        val settings = koin.get<SettingsRepository>()
        val repository = koin.get<SessionRepository>()
        val assistants = koin.get<AssistantRepository>()
        val viewModel = koin.get<ChatViewModel>()
        val prefixes = UUID.randomUUID().toString()
        val task = "$prefixes-task"
        val agent = "$prefixes-agent"
        val other = "$prefixes-other"
        val agentAssistant = "$prefixes-assistant"
        val otherAssistant = "$prefixes-other-assistant"
        val previousSession = viewModel.snapshot.currentSessionId
        val priorLayout = runBlocking { settings.appearance.homeLaunchPreferencesFlow.first() }
        val priorProactive = runBlocking { settings.proactiveMessageConfigFlow.first() }
        val attachment = PendingDocument("task-note.txt", "Task file", 9, persistWithDraft = true)
        val taskReply = UIMessage(role = MessageRole.ASSISTANT, content = "Task source")
        val agentReply = UIMessage(role = MessageRole.ASSISTANT, content = "Agent source")
        val taskImage = solidImage(android.graphics.Color.BLUE)
        val agentImage = solidImage(android.graphics.Color.RED)

        fun awaitRoom(id: String, isAgent: Boolean) = compose.waitUntil(18_000) {
            effectiveChatSessionId(viewModel.snapshot) == id && viewModel.snapshot.isAgentMode == isAgent &&
                !viewModel.snapshot.isSwitchingSession
        }

        try {
            runBlocking {
                settings.appearance.saveHomeLayoutMode(io.zer0.muse.data.HomeLayoutMode.CLASSIC)
                settings.appearance.saveDefaultHomePage(0)
                settings.saveProactiveMessageConfig(priorProactive.copy(agentId = agentAssistant))
                assistants.upsert(AssistantEntity(agentAssistant, "Agent draft fixture"))
                assistants.upsert(AssistantEntity(otherAssistant, "Other Agent draft fixture"))
                database.sessionDao().insert(SessionEntity(task, "Task draft fixture", 1, 1))
                database.sessionDao().insert(SessionEntity(agent, "Agent draft fixture", 1, 1, assistantId = agentAssistant, isAgentSession = true))
                database.sessionDao().insert(SessionEntity(other, "Other draft fixture", 1, 1, assistantId = otherAssistant, isAgentSession = true))
                repository.appendMessage(task, taskReply)
                repository.appendMessage(agent, agentReply)
                repository.saveComposerDraft(task, listOf(taskImage)) { refs ->
                    ChatInputDraft.capture("Task draft", listOf(attachment), taskReply).copy(imageRefs = refs).encode()
                }
                repository.saveComposerDraft(agent, listOf(agentImage)) { refs ->
                    ChatInputDraft.capture("Agent draft", emptyList(), agentReply).copy(imageRefs = refs).encode()
                }
            }
            compose.setContent { MuseTheme { HomeScreen(onOpenSettings = {}) } }
            compose.runOnIdle { viewModel.switchSession(task) }
            awaitRoom(task, isAgent = false)
            assertEquals("Task draft", viewModel.snapshot.input)
            assertEquals(taskReply.id, viewModel.snapshot.replyingTo?.id)

            compose.runOnIdle { viewModel.updateInput("Latest task draft") }
            compose.onNodeWithContentDescription(context.getString(R.string.home_tab_agent)).performClick()
            awaitRoom(agent, isAgent = true)
            assertEquals("Agent draft", viewModel.snapshot.input)
            assertEquals(listOf(agentImage), viewModel.snapshot.pendingImages)
            assertEquals(agentReply.id, viewModel.snapshot.replyingTo?.id)
            assertTrue(viewModel.snapshot.pendingDocuments.isEmpty())

            compose.runOnIdle {
                viewModel.updateInput("Latest Agent draft")
                viewModel.switchAgentAssistant(otherAssistant)
            }
            awaitRoom(other, isAgent = true)
            assertEquals("", viewModel.snapshot.input)
            assertTrue(viewModel.snapshot.pendingImages.isEmpty())
            assertEquals(null, viewModel.snapshot.replyingTo)
            compose.runOnIdle { viewModel.updateInput("Other assistant draft") }

            compose.onNodeWithContentDescription(context.getString(R.string.home_drawer_navigation_title)).performClick()
            awaitRoom(task, isAgent = false)
            assertEquals("Latest task draft", viewModel.snapshot.input)
            assertEquals(listOf(taskImage), viewModel.snapshot.pendingImages)
            assertEquals(listOf(attachment), viewModel.snapshot.pendingDocuments)
            assertEquals(taskReply.id, viewModel.snapshot.replyingTo?.id)

            compose.onNodeWithContentDescription(context.getString(R.string.home_tab_agent)).performClick()
            awaitRoom(other, isAgent = true)
            assertEquals("Other assistant draft", viewModel.snapshot.input)
            compose.runOnIdle { viewModel.switchAgentAssistant(agentAssistant) }
            awaitRoom(agent, isAgent = true)
            assertEquals("Latest Agent draft", viewModel.snapshot.input)
            assertEquals(listOf(agentImage), viewModel.snapshot.pendingImages)
            assertEquals(agentReply.id, viewModel.snapshot.replyingTo?.id)
        } finally {
            val previousTask = runBlocking {
                previousSession?.let { database.sessionDao().getById(it) }?.takeIf { it.deletedAt == null && !it.isAgentSession }
            }
            compose.runOnIdle {
                if (previousTask != null) viewModel.switchSession(previousTask.id)
                else viewModel.setAgentMode(false)
            }
            compose.waitUntil(18_000) {
                !viewModel.snapshot.isAgentMode && !viewModel.snapshot.isSwitchingSession &&
                    (previousTask == null || viewModel.snapshot.currentSessionId == previousTask.id)
            }
            if (viewModel.snapshot.currentSessionId == task) {
                // Let the production removal path move focus before deleting the fixture row.
                compose.runOnIdle { viewModel.deleteSession(task) }
                compose.waitUntil(18_000) { viewModel.snapshot.currentSessionId != task && !viewModel.snapshot.isSwitchingSession }
            }
            runBlocking {
                settings.saveProactiveMessageConfig(priorProactive)
                settings.appearance.saveHomeLayoutMode(priorLayout.layout)
                settings.appearance.saveDefaultHomePage(priorLayout.defaultPage)
                listOf(task, agent, other).forEach { id ->
                    database.messageDao().deleteBySession(id)
                    database.sessionDao().deleteById(id)
                }
                assistants.delete(agentAssistant)
                assistants.delete(otherAssistant)
            }
        }
    }

    @Test
    fun reopeningWithPendingSendsKeepsTheNewDraftAndSendsEachRequestInOrder() {
        val koin = GlobalContext.get()
        val database = koin.get<MuseDb>()
        val repository = koin.get<SessionRepository>()
        val settings = koin.get<SettingsRepository>()
        val viewModel = koin.get<ChatViewModel>()
        val previous = viewModel.snapshot.currentSessionId
        val sessionId = Uuid.random().toString()
        val other = Uuid.random().toString()
        val providerId = Uuid.random().toString()
        val model = Model(id = "outbox-fixture", providerId = providerId)
        val source = UIMessage(role = MessageRole.ASSISTANT, content = "Earlier note", createdAt = 1)
        val attachment = AttachmentRef(name = "notes.txt", workspacePath = "attachments/notes.txt")
        val releaseFirst = CountDownLatch(1)
        val answers = listOf("First fixture answer", "Second fixture answer")
        val rows = listOf("Read the file", "Send a follow-up").mapIndexed { index, text ->
            MessageOutboxEntity(
                id = Uuid.random().toString(),
                sessionId = sessionId,
                text = text,
                userMessageId = Uuid.random().toString(),
                assistantMessageId = Uuid.random().toString(),
                createdAt = 10L + index * 10,
                replyToMessageId = source.id.toString().takeIf { index == 0 },
                payloadJson = if (index == 0) AppJson.encodeToString(ChatOutboxPayload(listOf(attachment))) else null,
            )
        }

        try {
            ChatReplyTestServer(answers, beforeResponse = { index ->
                if (index == 0) check(releaseFirst.await(30, TimeUnit.SECONDS))
            }).use { server ->
                runBlocking {
                    settings.upsertProvider(ProviderConfig(
                        id = providerId,
                        displayName = "Outbox fixture",
                        type = ProviderType.OPENAI,
                        baseUrl = server.baseUrl,
                        apiKey = "fixture",
                        models = listOf(model),
                    ))
                    settings.saveSessionProviderOverride(sessionId, providerId)
                    settings.saveSessionModelOverride(sessionId, model.id)
                    database.sessionDao().insert(SessionEntity(sessionId, "Pending sends", 1, 1))
                    database.sessionDao().insert(SessionEntity(other, "Other conversation", 1, 1))
                    repository.appendMessage(sessionId, source)
                    rows.forEach { repository.insertOutbox(it) }
                }
                compose.setContent { MuseTheme { ChatScreen(onOpenProviderSettings = {}, viewModel = viewModel) } }
                fun open(id: String) {
                    compose.runOnIdle { viewModel.switchSession(id) }
                    compose.waitUntil(15_000) {
                        effectiveChatSessionId(viewModel.snapshot) == id && !viewModel.snapshot.isSwitchingSession
                    }
                }
                open(sessionId)
                compose.waitUntil(15_000) { server.requests.size == 1 }
                compose.runOnIdle { viewModel.updateInput(rows.first().text) }
                open(other)
                open(sessionId)
                assertEquals(rows.first().text, viewModel.snapshot.input)
                assertEquals(1, server.requests.size)
                releaseFirst.countDown()

                compose.waitUntil(15_000) {
                    !viewModel.snapshot.isStreaming &&
                        runBlocking { repository.getMessageById(rows.last().assistantMessageId)?.content == answers.last() }
                }
                server.awaitResponses()
                val messages = runBlocking {
                    rows.map { requireNotNull(repository.getMessageAsUiMessage(it.userMessageId)) }
                }
                assertEquals(rows.map { it.text }, messages.map { it.content })
                assertEquals(listOf(attachment), messages.first().attachments)
                assertEquals(source.id.toString(), messages.first().replyToMessageId)
                assertTrue(server.requests.first().contains(rows.first().text))
                assertTrue(server.requests.last().contains(rows.last().text))
                assertEquals(2, server.requests.size)
                assertTrue(runBlocking { repository.getPendingOutbox(sessionId).isEmpty() })
                assertEquals(5, runBlocking { database.messageDao().countBySession(sessionId) })
                assertEquals(rows.first().text, viewModel.snapshot.input)
            }
        } finally {
            releaseFirst.countDown()
            compose.runOnIdle { previous?.let(viewModel::switchSession) }
            runBlocking {
                settings.saveSessionModelOverride(sessionId, null)
                settings.saveSessionProviderOverride(sessionId, null)
                settings.deleteProvider(providerId)
                listOf(sessionId, other).forEach { id ->
                    database.messageDao().deleteBySession(id)
                    database.sessionDao().deleteById(id)
                }
            }
        }
    }

    private fun solidImage(color: Int): String {
        val bitmap = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        return try {
            bitmap.eraseColor(color)
            val bytes = ByteArrayOutputStream()
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, bytes))
            Base64.encodeToString(bytes.toByteArray(), Base64.NO_WRAP)
        } finally {
            bitmap.recycle()
        }
    }
}
