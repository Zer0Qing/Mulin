package io.zer0.muse.ui.chat

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.datastore.preferences.core.edit
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.ai.core.AcceptedModelRequest
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.ProviderType
import io.zer0.ai.core.ReasoningLevel
import io.zer0.ai.core.UIMessage
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.R
import io.zer0.muse.data.ChatBackgroundSelection
import io.zer0.muse.data.ChatBackgroundTarget
import io.zer0.muse.data.ReasoningSelection
import io.zer0.muse.data.ReasoningSource
import io.zer0.muse.data.ReplyReasoningReceipt
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.museSettingsDataStore
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.ui.settings.ChatSettingsPage
import io.zer0.muse.ui.settings.SETTINGS_SCROLL_CONTAINER_TAG
import io.zer0.muse.ui.theme.MuseTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import java.io.File
import kotlin.uuid.Uuid

@RunWith(AndroidJUnit4::class)
class ReplyModelNameDeviceTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun queuedSwitchOffSurvivesLeavingSettingsAndHidesBothReplyVersions() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val koin = GlobalContext.get()
        val settings = koin.get<SettingsRepository>()
        val db = koin.get<MuseDb>()
        val repository = koin.get<SessionRepository>()
        val viewModel = koin.get<ChatViewModel>()
        val before = viewModel.snapshot
        val initial = runBlocking { settings.getChatPreferences() }
        val showSettings = mutableStateOf(false)
        val sessionId = Uuid.random().toString()
        val otherId = Uuid.random().toString()
        val agentId = Uuid.random().toString()
        val legacyId = "fixture-legacy-reply-model"
        val receiptId = "fixture-request-model-id"
        val effort = "fixture-effort"
        val first = UIMessage(
            role = MessageRole.ASSISTANT,
            content = "First fixture reply",
            variantGroupId = sessionId,
            modelId = legacyId,
        )
        val latest = UIMessage(
            role = MessageRole.ASSISTANT,
            content = "Second fixture reply",
            variantGroupId = sessionId,
            variantIndex = 1,
            modelId = "fixture-stored-model-id",
            reasoningReceiptJson = ReplyReasoningReceipt(
                ReasoningSelection(ReasoningLevel.LOW, ReasoningSource.CONVERSATION),
                AcceptedModelRequest("fixture-provider", receiptId, ProviderType.OPENAI, mapOf("reasoning_effort" to effort)),
            ).encode(),
        )
        val agentReply = UIMessage(role = MessageRole.ASSISTANT, content = "Agent-mode fixture reply", modelId = "fixture-agent-mode-model")
        val image = File(context.cacheDir, "$sessionId.png")
        val wallpaper = Uri.fromFile(image).toString()
        val selection = ChatBackgroundSelection(ChatBackgroundTarget.Conversation(sessionId), null, ProcessWriteGate.generation)
        val writeEntered = CompletableDeferred<Unit>()
        val releaseWrite = CompletableDeferred<Unit>()

        fun open(id: String) {
            compose.runOnIdle { viewModel.switchSession(id) }
            compose.waitUntil(15_000) {
                effectiveChatSessionId(viewModel.snapshot) == id && !viewModel.snapshot.isSwitchingSession
            }
        }
        fun text(value: String) = compose.onNodeWithText(value, substring = true, useUnmergedTree = true)
        fun awaitReply(message: UIMessage) {
            compose.waitUntil(15_000) { viewModel.messages.value.singleOrNull()?.id == message.id }
            text(message.content).assertIsDisplayed()
        }

        try {
            val bitmap = Bitmap.createBitmap(32, 48, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(Color.BLUE)
                image.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            } finally {
                bitmap.recycle()
            }
            runBlocking {
                for (id in listOf(sessionId, otherId)) {
                    db.sessionDao().insert(SessionEntity(id, "Reply metadata fixture", 1, 1))
                }
                db.sessionDao().insert(SessionEntity(agentId, "Agent-mode metadata fixture", 1, 1, isAgentSession = true))
                settings.updateChatBackground(selection, wallpaper)
                settings.updateChatPreferences {
                    it.copy(showModelName = true, agentShowModelName = true, showReasoningReceipt = true, showAssistantReplyBubbles = false)
                }
                repository.appendMessage(sessionId, first)
                repository.appendMessage(sessionId, latest)
                repository.appendMessage(agentId, agentReply)
            }
            compose.setContent {
                val state by viewModel.state.collectAsStateWithLifecycle()
                MuseTheme {
                    if (showSettings.value) {
                        ChatSettingsPage(onBack = { showSettings.value = false })
                    } else {
                        ChatScreen(onOpenProviderSettings = {}, viewModel = viewModel, isAgentMode = state.isAgentMode)
                    }
                }
            }
            compose.runOnIdle { if (before.isAgentMode) viewModel.setAgentMode(false) }
            compose.waitUntil(15_000) { !viewModel.snapshot.isAgentMode && !viewModel.snapshot.isSwitchingSession }
            open(sessionId)
            awaitReply(latest)
            text(receiptId).assertIsDisplayed()
            text("2/2").assertIsDisplayed()

            // Keep the real DataStore writer occupied until the settings composition has left.
            val pendingWrite = CoroutineScope(Dispatchers.IO).launch {
                context.museSettingsDataStore.edit {
                    writeEntered.complete(Unit)
                    withTimeout(45_000) { releaseWrite.await() }
                }
            }
            try {
                runBlocking { withTimeout(10_000) { writeEntered.await() } }
                compose.runOnIdle { showSettings.value = true }
                val label = context.getString(R.string.settings_chat_show_model)
                compose.onNodeWithTag(SETTINGS_SCROLL_CONTAINER_TAG).performScrollToNode(hasText(label))
                compose.onNodeWithText(label).assertIsOn().performClick()
                compose.runOnIdle {
                    assertTrue(pendingWrite.isActive && !releaseWrite.isCompleted)
                    assertTrue(viewModel.snapshot.chatPreferences.showModelName)
                    showSettings.value = false
                }
                compose.waitForIdle()
                compose.onNodeWithTag(SETTINGS_SCROLL_CONTAINER_TAG).assertDoesNotExist()
                assertTrue(pendingWrite.isActive && !releaseWrite.isCompleted)
                assertTrue(viewModel.snapshot.chatPreferences.showModelName)
            } finally {
                releaseWrite.complete(Unit)
                runBlocking { pendingWrite.join() }
            }
            compose.waitUntil(15_000) { !viewModel.snapshot.chatPreferences.showModelName }
            assertTrue(runBlocking { settings.getChatPreferences() }.agentShowModelName)
            assertTrue(!runBlocking { settings.getChatPreferences() }.showModelName)
            text(receiptId).assertDoesNotExist()
            text("fixture-stored-model-id").assertDoesNotExist()
            text(effort).assertIsDisplayed()
            text("2/2").assertIsDisplayed()
            compose.onNodeWithContentDescription(context.getString(R.string.chat_background_cd)).assertIsDisplayed()
            compose.onNodeWithContentDescription(context.getString(R.string.branch_previous)).performClick()
            awaitReply(first)
            text(legacyId).assertDoesNotExist()
            text("1/2").assertIsDisplayed()

            open(otherId)
            open(sessionId)
            awaitReply(first)
            text(legacyId).assertDoesNotExist()
            assertTrue(!runBlocking { settings.getChatPreferences() }.showModelName)
            assertEquals(wallpaper, runBlocking { settings.sessionChatBackgroundFlow.first()[sessionId] })

            runBlocking { settings.updateChatPreferences { it.copy(showModelName = true) } }
            compose.waitUntil(15_000) { viewModel.snapshot.chatPreferences.showModelName }
            text(legacyId).assertIsDisplayed()
            runBlocking { settings.updateChatPreferences { it.copy(showModelName = false) } }
            compose.waitUntil(15_000) { !viewModel.snapshot.chatPreferences.showModelName }
            text(legacyId).assertDoesNotExist()

            compose.runOnIdle { viewModel.setAgentMode(true, agentId) }
            compose.waitUntil(15_000) {
                effectiveChatSessionId(viewModel.snapshot) == agentId && !viewModel.snapshot.isSwitchingSession
            }
            awaitReply(agentReply)
            text("fixture-agent-mode-model").assertDoesNotExist()
        } finally {
            releaseWrite.complete(Unit)
            compose.runOnIdle {
                if (before.isAgentMode) {
                    viewModel.setAgentMode(true, before.agentSessionId)
                } else {
                    before.currentSessionId?.let(viewModel::switchSession)
                }
            }
            runBlocking {
                settings.updateChatPreferences {
                    it.copy(
                        showModelName = initial.showModelName,
                        agentShowModelName = initial.agentShowModelName,
                        showReasoningReceipt = initial.showReasoningReceipt,
                        showAssistantReplyBubbles = initial.showAssistantReplyBubbles,
                    )
                }
                settings.updateChatBackground(selection.copy(previous = wallpaper), null)
                db.messageDao().deleteBySession(sessionId)
                db.messageDao().deleteBySession(agentId)
                db.sessionDao().deleteById(sessionId)
                db.sessionDao().deleteById(otherId)
                db.sessionDao().deleteById(agentId)
            }
            image.delete()
        }
    }
}
