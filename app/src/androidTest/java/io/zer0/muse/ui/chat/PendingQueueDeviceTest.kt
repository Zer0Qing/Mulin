package io.zer0.muse.ui.chat

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.Model
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.ProviderType
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.ui.theme.MuseTheme
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext

@RunWith(AndroidJUnit4::class)
class PendingQueueDeviceTest {
    @get:Rule val compose = createComposeRule()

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
                        settings.upsertProvider(ProviderConfig(
                            id = providerId,
                            displayName = "Stop fixture",
                            type = ProviderType.OPENAI,
                            baseUrl = server.baseUrl,
                            apiKey = "fixture",
                            models = listOf(model),
                        ))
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
                    assertEquals(listOf(original, followUp), runBlocking {
                        sessions.getRecentMessages(sessionId, 20).filter { it.role == MessageRole.USER }.map { it.content }
                    })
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
    fun queueStaysWithItsChatAndSendingAnItemKeepsTheComposer() {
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
        val queued = "Send this follow-up."
        val draft = "Keep this separate draft."
        val queueCount = context.getString(R.string.chat_pending_count, 1)
        val sendItem = context.getString(R.string.chat_pending_send_cd)

        fun switchTo(id: String) {
            compose.runOnIdle { model.switchSession(id) }
            compose.waitUntil(15_000) {
                effectiveChatSessionId(model.snapshot) == id && !model.snapshot.isSwitchingSession
            }
        }

        fun openQueue() {
            val count = compose.onNodeWithText(queueCount)
            compose.waitUntil(15_000) { count.isDisplayed() }
            count.performClick()
            compose.waitUntil(10_000) { compose.onNodeWithText(sendItem).isDisplayed() }
        }

        try {
            ChatReplyTestServer(
                replies = listOf("First reply", "Follow-up reply"),
                beforeResponse = { index -> if (index == 0) check(releaseFirstReply.await(90, TimeUnit.SECONDS)) },
            ).use { server ->
                try {
                    runBlocking {
                        settings.upsertProvider(ProviderConfig(
                            id = providerId,
                            displayName = "Pending queue fixture",
                            type = ProviderType.OPENAI,
                            baseUrl = server.baseUrl,
                            apiKey = "fixture",
                            models = listOf(testModel),
                        ))
                        settings.saveSessionProviderOverride(first, providerId)
                        settings.saveSessionModelOverride(first, testModel.id)
                        database.sessionDao().insert(SessionEntity(first, "First conversation", 1, 1))
                        database.sessionDao().insert(SessionEntity(other, "Other conversation", 1, 1))
                    }
                    compose.setContent { MuseTheme { ChatScreen(onOpenProviderSettings = {}, viewModel = model) } }
                    switchTo(first)
                    compose.waitUntil(15_000) {
                        model.snapshot.activeProviderId == providerId && model.snapshot.selectedModelId == testModel.id &&
                            model.snapshot.providers.any { it.id == providerId }
                    }
                    compose.runOnIdle {
                        model.updateInput("Start a reply.")
                        model.send()
                    }
                    compose.waitUntil(15_000) { server.requests.size == 1 && model.snapshot.isStreaming }
                    compose.runOnIdle { model.updateInput(queued) }
                    compose.onNodeWithContentDescription(context.getString(R.string.chat_pending_enqueue_cd))
                        .assertIsDisplayed().performClick()
                    openQueue()
                    compose.onNodeWithText(sendItem).assertIsDisplayed().assertIsNotEnabled()

                    switchTo(other)
                    compose.onNodeWithText(queueCount).assertDoesNotExist()
                    compose.onNodeWithText(queued).assertDoesNotExist()
                    releaseFirstReply.countDown()
                    switchTo(first)
                    compose.waitUntil(15_000) { !model.snapshot.isStreaming }
                    compose.runOnIdle { model.updateInput(draft) }
                    openQueue()
                    compose.onNodeWithText(context.getString(R.string.common_edit)).performClick()
                    compose.onNodeWithText(context.getString(R.string.chat_pending_edit_keep)).performClick()
                    compose.waitUntil(15_000) {
                        model.snapshot.input == queued && model.snapshot.visiblePendingMessages().singleOrNull()?.text == draft
                    }

                    openQueue()
                    compose.onNodeWithText(draft).assertIsDisplayed()
                    compose.onNodeWithText(context.getString(R.string.chat_pending_remove_cd)).performClick()
                    compose.onNodeWithText(context.getString(R.string.chat_pending_remove_title)).assertIsDisplayed()
                    compose.onNodeWithText(context.getString(R.string.common_cancel)).performClick()
                    compose.onNodeWithText(draft).assertIsDisplayed()
                    compose.onNodeWithText(sendItem).performClick()
                    compose.waitUntil(15_000) { server.requests.size == 2 && !model.snapshot.isStreaming }
                    server.awaitResponses()
                    compose.runOnIdle { assertEquals(queued, model.snapshot.input) }
                    assertEquals(listOf("Start a reply.", draft), runBlocking {
                        sessions.getRecentMessages(first, 20).filter { it.role == MessageRole.USER }.map { it.content }
                    })
                    assertEquals(emptyList<String>(), runBlocking {
                        sessions.getRecentMessages(other, 20).map { it.content }
                    })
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
