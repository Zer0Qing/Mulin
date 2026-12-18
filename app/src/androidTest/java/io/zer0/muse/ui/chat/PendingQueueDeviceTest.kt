package io.zer0.muse.ui.chat

import android.content.Context
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.Model
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.ProviderType
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.session.MessageOutboxEntity
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.ui.theme.MuseTheme
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext

@RunWith(AndroidJUnit4::class)
class PendingQueueDeviceTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun damagedSubmittedRowsDoNotSendPartialTextOrBlockALegacyRequest() {
        val koin = GlobalContext.get()
        val database = koin.get<MuseDb>()
        val sessions = koin.get<SessionRepository>()
        val settings = koin.get<SettingsRepository>()
        val vm = compose.runOnIdle { koin.get<ChatViewModel>() }
        val previous = vm.snapshot.currentSessionId
        val chat = UUID.randomUUID().toString()
        val other = UUID.randomUUID().toString()
        val providerId = UUID.randomUUID().toString()
        val model = Model(id = "legacy-outbox", providerId = providerId)
        fun submitted(order: Long, text: String) = MessageOutboxEntity(
            id = UUID.randomUUID().toString(),
            sessionId = chat,
            text = text,
            userMessageId = UUID.randomUUID().toString(),
            assistantMessageId = UUID.randomUUID().toString(),
            createdAt = order,
        )
        val damaged = listOf(
            submitted(1, "Invalid message identity").copy(assistantMessageId = "invalid"),
            submitted(2, "Incomplete payload").copy(payloadJson = "{"),
            submitted(3, "Requires an image").copy(imageBase64Json = "["),
        )
        val legacy = submitted(4, "Recover the last message.")
        val reply = "Recovered only the valid message."
        try {
            ChatReplyTestServer(listOf(reply)).use { server ->
                runBlocking {
                    settings.upsertProvider(
                        ProviderConfig(
                            id = providerId,
                            displayName = "Legacy outbox fixture",
                            type = ProviderType.OPENAI,
                            baseUrl = server.baseUrl,
                            apiKey = "fixture",
                            models = listOf(model),
                        ),
                    )
                    database.sessionDao().insert(SessionEntity(chat, "Recovery", 1, 1))
                    database.sessionDao().insert(SessionEntity(other, "Other conversation", 1, 1))
                    settings.saveSessionProviderOverride(chat, providerId)
                    settings.saveSessionModelOverride(chat, model.id)
                }
                compose.setContent { MuseTheme { ChatScreen(onOpenProviderSettings = {}, viewModel = vm) } }
                compose.runOnIdle { vm.switchSession(chat) }
                compose.waitUntil(15_000) {
                    effectiveChatSessionId(vm.snapshot) == chat && !vm.snapshot.isSwitchingSession &&
                        vm.snapshot.activeProviderId == providerId && vm.snapshot.selectedModelId == model.id &&
                        vm.snapshot.providers.any { it.id == providerId }
                }
                compose.runOnIdle { vm.switchSession(other) }
                compose.waitUntil(15_000) { effectiveChatSessionId(vm.snapshot) == other && !vm.snapshot.isSwitchingSession }
                runBlocking { (damaged + legacy).forEach { sessions.insertOutbox(it) } }
                compose.runOnIdle { vm.switchSession(chat) }
                compose.waitUntil(15_000) { server.requests.isNotEmpty() }
                server.awaitResponses()
                val request = server.requests.single()
                assertTrue(request.contains(legacy.text))
                damaged.forEach { assertFalse(request.contains(it.text)) }
                compose.waitUntil(15_000) {
                    !vm.snapshot.isStreaming && runBlocking {
                        chat !in vm.busyOutboxSessions.first() && sessions.getMessageById(legacy.assistantMessageId)?.content == reply
                    }
                }
                val messages = runBlocking { sessions.getRecentMessages(chat, 20) }
                assertEquals(listOf(legacy.userMessageId, legacy.assistantMessageId), messages.map { it.id.toString() })
                assertFalse(runBlocking { sessions.outboxExists(legacy.id) })
            }
        } finally {
            compose.runOnIdle { previous?.let(vm::switchSession) }
            runBlocking {
                settings.saveSessionModelOverride(chat, null)
                settings.saveSessionProviderOverride(chat, null)
                settings.deleteProvider(providerId)
                database.messageDao().deleteBySession(chat)
                database.sessionDao().deleteById(chat)
                database.sessionDao().deleteById(other)
            }
        }
    }

    @Test
    fun waitingForTheFirstTokenKeepsStopAvailableAndInterjectSendsTheFollowUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val koin = GlobalContext.get()
        val database = koin.get<MuseDb>()
        val sessions = koin.get<SessionRepository>()
        val settings = koin.get<SettingsRepository>()
        val viewModel = koin.get<ChatViewModel>()
        val previous = viewModel.snapshot.currentSessionId
        val sessionId = UUID.randomUUID().toString()
        val other = UUID.randomUUID().toString()
        val providerId = UUID.randomUUID().toString()
        val model = Model(id = "stop-fixture", providerId = providerId)
        val gates = List(2) { CountDownLatch(1) }
        val original = "Start the first reply."
        val followUp = "Interrupt with this follow-up."
        val draft = "Keep this new draft."
        val stopLabel = context.getString(R.string.chat_stop_generation_cd)
        val interjectLabel = context.getString(R.string.chat_interject_cd)

        fun switchTo(id: String) {
            compose.runOnIdle { viewModel.switchSession(id) }
            compose.waitUntil(15_000) {
                effectiveChatSessionId(viewModel.snapshot) == id && !viewModel.snapshot.isSwitchingSession
            }
        }

        try {
            ChatReplyTestServer(
                replies = listOf(null, null),
                beforeResponse = { index -> check(gates[index].await(90, TimeUnit.SECONDS)) },
                dropResponse = { true },
            ).use { server ->
                try {
                    runBlocking {
                        settings.upsertProvider(
                            ProviderConfig(
                                id = providerId,
                                displayName = "Stop fixture",
                                type = ProviderType.OPENAI,
                                baseUrl = server.baseUrl,
                                apiKey = "fixture",
                                models = listOf(model),
                            ),
                        )
                        settings.saveSessionProviderOverride(sessionId, providerId)
                        settings.saveSessionModelOverride(sessionId, model.id)
                        database.sessionDao().insert(SessionEntity(sessionId, "Stop fixture", 1, 1))
                        database.sessionDao().insert(SessionEntity(other, "Other conversation", 1, 1))
                    }
                    compose.setContent { MuseTheme { ChatScreen(onOpenProviderSettings = {}, viewModel = viewModel) } }
                    switchTo(sessionId)
                    compose.waitUntil(15_000) {
                        viewModel.snapshot.activeProviderId == providerId && viewModel.snapshot.selectedModelId == model.id &&
                            viewModel.snapshot.providers.any { it.id == providerId }
                    }
                    compose.runOnIdle {
                        viewModel.updateInput(original)
                        viewModel.send()
                    }
                    compose.waitUntil(15_000) { server.requests.size == 1 && viewModel.snapshot.isWaitingFirstToken }
                    compose.onNodeWithContentDescription(stopLabel).assertIsDisplayed()
                    compose.runOnIdle { viewModel.updateInput(followUp) }
                    compose.onNodeWithContentDescription(stopLabel).assertIsDisplayed()
                    compose.onNodeWithContentDescription(interjectLabel).performClick()
                    gates[0].countDown()
                    compose.waitUntil(15_000) { server.requests.size == 2 && viewModel.snapshot.isWaitingFirstToken }
                    assertEquals("", viewModel.snapshot.input)

                    compose.runOnIdle { viewModel.updateInput(draft) }
                    compose.onNodeWithContentDescription(stopLabel).assertIsDisplayed().performClick()
                    gates[1].countDown()
                    server.awaitResponses()
                    compose.waitUntil(15_000) {
                        !viewModel.snapshot.isStreaming &&
                            viewModel.messages.value.none { it.role == MessageRole.ASSISTANT }
                    }
                    switchTo(other)
                    switchTo(sessionId)
                    assertEquals(draft, viewModel.snapshot.input)
                    assertEquals(2, server.requests.size)
                    assertEquals(
                        listOf(original, followUp),
                        runBlocking {
                            sessions.getRecentMessages(sessionId, 20).filter { it.role == MessageRole.USER }.map { it.content }
                        },
                    )
                    assertEquals(0, runBlocking { sessions.getPendingOutbox(sessionId).size })
                } finally {
                    gates.forEach(CountDownLatch::countDown)
                }
            }
        } finally {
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

    @Test
    fun unsentBubblesStayWithTheirChatAndSendTogetherInOneRound() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val koin = GlobalContext.get()
        val database = koin.get<MuseDb>()
        val sessions = koin.get<SessionRepository>()
        val settings = koin.get<SettingsRepository>()
        val model = koin.get<ChatViewModel>()
        val previousSession = model.snapshot.currentSessionId
        val first = UUID.randomUUID().toString()
        val other = UUID.randomUUID().toString()
        val providerId = UUID.randomUUID().toString()
        val testModel = Model(id = "pending-queue-$providerId", providerId = providerId)
        val releaseFirstReply = CountDownLatch(1)
        val queued = "把路线也记下来。"
        val draft = "这个想法先留在输入框。"
        val second = "下午去海边走走。"
        val edited = "把沿海的路线记下来。"
        val queueTitle = context.getString(R.string.chat_draft_unsent)
        val sendGroup = context.getString(R.string.chat_draft_send_together)

        fun switchTo(id: String) {
            compose.runOnIdle { model.switchSession(id) }
            compose.waitUntil(15_000) {
                effectiveChatSessionId(model.snapshot) == id && !model.snapshot.isSwitchingSession
            }
        }

        fun store(text: String, expectedCount: Int) {
            compose.runOnIdle { model.updateInput(text) }
            compose.onNodeWithContentDescription(context.getString(R.string.chat_draft_actions))
                .assertIsDisplayed().performClick()
            compose.onNodeWithText(context.getString(R.string.chat_draft_store)).performClick()
            compose.waitUntil(15_000) {
                !model.isComposerQueueChanging && model.snapshot.visiblePendingMessages().size == expectedCount
            }
        }

        try {
            ChatReplyTestServer(
                replies = listOf("First reply", "Follow-up reply"),
                beforeResponse = { index -> if (index == 0) check(releaseFirstReply.await(90, TimeUnit.SECONDS)) },
            ).use { server ->
                try {
                    runBlocking {
                        settings.upsertProvider(
                            ProviderConfig(
                                id = providerId,
                                displayName = "Pending queue fixture",
                                type = ProviderType.OPENAI,
                                baseUrl = server.baseUrl,
                                apiKey = "fixture",
                                models = listOf(testModel),
                            ),
                        )
                        settings.saveSessionProviderOverride(first, providerId)
                        settings.saveSessionModelOverride(first, testModel.id)
                        // Keep the two local responses reserved for the two user requests.
                        database.sessionDao().insert(SessionEntity(first, "周末计划", 1, 1, ignoreMemory = true))
                        database.sessionDao().insert(SessionEntity(other, "Other conversation", 1, 1))
                    }
                    compose.setContent { MuseTheme { ChatScreen(onOpenProviderSettings = {}, viewModel = model) } }
                    switchTo(first)
                    compose.waitUntil(15_000) {
                        model.snapshot.activeProviderId == providerId && model.snapshot.selectedModelId == testModel.id &&
                            model.snapshot.providers.any { it.id == providerId }
                    }
                    compose.runOnIdle {
                        model.updateInput("帮我安排一个轻松的周末。")
                        model.send()
                    }
                    compose.waitUntil(15_000) { server.requests.size == 1 && model.snapshot.isStreaming }
                    store(queued, 1)
                    store(second, 2)
                    val ids = model.snapshot.visiblePendingMessages().map { it.id.toString() }
                    assertEquals(ids, runBlocking { sessions.getComposerQueue(first).map { it.id } })
                    compose.onNodeWithText(queued).assertIsDisplayed()
                    compose.onNodeWithText(second).assertIsDisplayed()
                    compose.onNodeWithText(sendGroup).assertIsDisplayed().assertIsNotEnabled()
                    assertEquals(1, server.requests.size)
                    captureFeedback77("unsent-above-composer") { compose.onRoot().captureToImage().asAndroidBitmap() }

                    switchTo(other)
                    compose.onNodeWithText(queueTitle).assertDoesNotExist()
                    compose.onNodeWithText(queued).assertDoesNotExist()
                    assertTrue(runBlocking { sessions.getComposerQueue(other).isEmpty() })
                    releaseFirstReply.countDown()
                    switchTo(first)
                    compose.waitUntil(15_000) {
                        !model.snapshot.isStreaming && model.snapshot.activeProviderId == providerId &&
                            model.snapshot.selectedModelId == testModel.id &&
                            runBlocking {
                                sessions.getRecentMessages(first, 20).any {
                                    it.role == MessageRole.ASSISTANT && it.content == "First reply"
                                }
                            }
                    }
                    assertEquals(ids, model.snapshot.visiblePendingMessages().map { it.id.toString() })
                    compose.runOnIdle { model.updateInput(draft) }
                    val itemActions = context.getString(R.string.chat_draft_item_actions)
                    compose.onAllNodesWithContentDescription(itemActions)[0].performClick()
                    compose.onNodeWithText(context.getString(R.string.common_edit)).performClick()
                    compose.onNode(hasText(queued) and hasSetTextAction()).performTextReplacement(edited)
                    compose.onNodeWithText(context.getString(R.string.common_save)).performClick()
                    compose.waitUntil(15_000) {
                        model.snapshot.visiblePendingMessages().firstOrNull()?.text == edited && !model.isComposerQueueChanging
                    }
                    assertEquals(ids, model.snapshot.visiblePendingMessages().map { it.id.toString() })
                    assertTrue(model.snapshot.visiblePendingMessages().none { it.autoSteer })
                    compose.onAllNodesWithContentDescription(itemActions)[1].performClick()
                    compose.onNodeWithText(context.getString(R.string.common_delete)).performClick()
                    compose.onNodeWithText(context.getString(R.string.chat_draft_delete_title)).assertIsDisplayed()
                    compose.onNodeWithText(context.getString(R.string.common_cancel)).performClick()
                    compose.onNodeWithText(second).assertIsDisplayed()

                    val send = compose.onNodeWithText(sendGroup)
                    compose.waitUntil(15_000) {
                        compose.onAllNodes(hasText(sendGroup) and isEnabled()).fetchSemanticsNodes().size == 1
                    }
                    send.assertIsDisplayed().assertIsEnabled().performClick()
                    compose.waitUntil(15_000) { server.requests.size == 2 }
                    server.awaitResponses()
                    compose.waitUntil(15_000) {
                        !model.snapshot.isStreaming && runBlocking { first !in model.busyOutboxSessions.first() }
                    }
                    val sent = Json.parseToJsonElement(server.requests.last()).jsonObject.getValue("messages").jsonArray.last().jsonObject
                    assertEquals("user", sent.getValue("role").jsonPrimitive.content)
                    val payload = sent.getValue("content").toString()
                    assertTrue(payload.indexOf(edited) in 0 until payload.indexOf(second))
                    assertFalse(payload.contains(draft))
                    assertTrue(model.snapshot.visiblePendingMessages().isEmpty())
                    assertTrue(runBlocking { sessions.getComposerQueue(first).isEmpty() })
                    assertTrue(runBlocking { sessions.getPendingOutbox(first).isEmpty() })
                    assertEquals(
                        listOf("First reply", "Follow-up reply"),
                        runBlocking {
                            sessions.getRecentMessages(first, 20).filter { it.role == MessageRole.ASSISTANT }.map { it.content }
                        },
                    )
                    compose.runOnIdle { assertEquals(draft, model.snapshot.input) }
                    assertEquals(2, server.requests.size)
                    assertEquals(
                        listOf(edited, second),
                        runBlocking {
                            sessions.getRecentMessages(first, 20).last { it.role == MessageRole.USER }.sentUserBubbles().map { it.body }
                        },
                    )
                    switchTo(other)
                    switchTo(first)
                    compose.onNodeWithText(edited).assertIsDisplayed()
                    compose.onNodeWithText(second).assertIsDisplayed()
                    assertEquals(
                        emptyList<String>(),
                        runBlocking {
                            sessions.getRecentMessages(other, 20).map { it.content }
                        },
                    )
                } finally {
                    releaseFirstReply.countDown()
                }
            }
        } finally {
            compose.runOnIdle { previousSession?.let(model::switchSession) }
            runBlocking {
                settings.saveSessionModelOverride(first, null)
                settings.saveSessionProviderOverride(first, null)
                settings.deleteProvider(providerId)
                for (id in listOf(first, other)) {
                    database.messageDao().deleteBySession(id)
                    database.sessionDao().deleteById(id)
                }
            }
        }
    }
}
