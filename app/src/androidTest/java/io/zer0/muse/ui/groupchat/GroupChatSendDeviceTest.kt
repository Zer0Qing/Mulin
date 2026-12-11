package io.zer0.muse.ui.groupchat

import android.content.Context
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.ai.core.Model
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.ProviderType
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.groupchat.GroupChatGenerationLedgerEntity
import io.zer0.muse.data.groupchat.GroupChatRepository
import io.zer0.muse.data.groupchat.GroupRoundCheckpointWrite
import io.zer0.muse.schedule.GroupChatScheduler
import io.zer0.muse.ui.chat.ChatReplyTestServer
import io.zer0.muse.ui.theme.MuseTheme
import java.net.SocketException
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext

@RunWith(AndroidJUnit4::class)
class GroupChatSendDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val groups get() = GlobalContext.get().get<GroupChatRepository>()
    private val assistants get() = GlobalContext.get().get<AssistantRepository>()
    private val scheduler get() = GlobalContext.get().get<GroupChatScheduler>()

    @Before
    fun applyChatWindowInsets() {
        compose.runOnUiThread {
            compose.activity.enableEdgeToEdge()
            compose.activity.window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
    }

    @Test
    fun unavailableRosterExplainsTheOutcomeButStillSavesTheMessage() {
        val assistant = AssistantEntity(UUID.randomUUID().toString(), "Inactive fixture", enabled = false)
        val chatId = runBlocking {
            assistants.upsert(assistant)
            groups.createChat("Unavailable roster", listOf(assistant.id))
        }
        try {
            compose.setContent { MuseTheme { GroupChatDetailScreen(chatId = chatId, onBack = {}) } }
            val notice = label(R.string.groupchat_no_public_speakers)
            waitForText(notice)
            compose.onNodeWithText(label(R.string.groupchat_edit_members)).performClick()
            waitForText(label(R.string.groupchat_edit_title))
            compose.onNodeWithText(label(R.string.common_cancel)).performClick()

            val sentText = "Keep this message in the group"
            compose.onNode(hasSetTextAction()).performTextReplacement(sentText)
            compose.onNodeWithContentDescription(label(R.string.groupchat_send)).performClick()
            val retainedDraft = hasSetTextAction() and hasText(sentText)
            compose.waitUntil(8_000) { compose.onAllNodes(retainedDraft).fetchSemanticsNodes().isEmpty() }
            assertSettled(chatId)
            assertEquals(listOf("user"), runBlocking { groups.getRecentPublicMessages(chatId, 5).map { it.senderType } })
            waitForText(sentText)
            compose.onNodeWithText(notice).assertIsDisplayed()

            runBlocking { assistants.upsert(assistant.copy(enabled = true)) }
            compose.waitUntil(8_000) { compose.onAllNodes(hasText(notice)).fetchSemanticsNodes().isEmpty() }
        } finally {
            runBlocking {
                scheduler.stopAndAwaitGroup(chatId)
                groups.deleteChat(chatId)
                assistants.delete(assistant.id)
            }
        }
    }

    @Test
    fun staleRoundCannotClearOrOverwriteARestoredCheckpoint() = runBlocking {
        val chatId = groups.createChat("Restored checkpoint", listOf("restored-assistant"))
        try {
            val staleGeneration = ProcessWriteGate.generation
            assertTrue(ProcessWriteGate.begin())
            ProcessWriteGate.end()
            val checkpoint = GroupChatGenerationLedgerEntity("restored-$chatId", chatId, "round_robin", 1, 1)
            groups.upsertGenerationLedger(checkpoint, ProcessWriteGate.generation)
            groups.deleteGenerationLedger(checkpoint.id, staleGeneration)
            assertNull(groups.sendMessage(
                chatId, "user", "local_user", "User", "Old input", expectedWriteGeneration = staleGeneration,
                roundCheckpoint = GroupRoundCheckpointWrite.Start(checkpoint.copy(id = "stale-$chatId", memberIndex = 0)),
            ))
            groups.upsertGenerationLedger(checkpoint.copy(memberIndex = 0), staleGeneration)
            assertEquals(listOf(checkpoint), groups.getPendingGenerationLedgers().filter { it.chatId == chatId })
        } finally {
            groups.deleteChat(chatId)
        }
    }

    @Test
    fun stoppingDuringProviderWorkPreservesTheUserMessageAndClearsTheRound() {
        val settings = GlobalContext.get().get<SettingsRepository>()
        val previousRag = runBlocking { settings.getRagConfig() }
        val model = Model("stopping-fixture", providerId = "group-stop-${UUID.randomUUID()}")
        val assistant = AssistantEntity(UUID.randomUUID().toString(), "Delayed responder", providerId = model.providerId, modelId = model.id)
        val chatId = runBlocking { groups.createChat("Stopping a round", listOf(assistant.id)) }
        val allowResponse = CountDownLatch(1)
        try {
            ChatReplyTestServer(listOf("A late reply")) { check(allowResponse.await(25, TimeUnit.SECONDS)) }.use { server ->
                try {
                    runBlocking {
                        settings.saveRagConfig(previousRag.copy(enabled = false))
                        settings.upsertProvider(ProviderConfig(
                            model.providerId, "Group stopping fixture", type = ProviderType.OPENAI,
                            apiKey = "fixture", baseUrl = server.baseUrl, models = listOf(model),
                        ))
                        assistants.upsert(assistant)
                    }
                    compose.setContent { MuseTheme { GroupChatDetailScreen(chatId = chatId, onBack = {}) } }
                    waitForText("Stopping a round")
                    compose.onNode(hasSetTextAction()).performTextReplacement("Message to keep after stopping")
                    compose.onNodeWithContentDescription(label(R.string.groupchat_send)).performClick()
                    compose.waitUntil(10_000) { server.requests.size == 1 }
                    assertTrue(runBlocking { groups.getPendingGenerationLedgers().any { it.chatId == chatId } })
                    compose.onNodeWithContentDescription(label(R.string.groupchat_stop_generating)).performClick()
                    assertSettled(chatId)
                    allowResponse.countDown()
                    try {
                        server.awaitResponses()
                    } catch (error: ExecutionException) {
                        if (error.cause !is SocketException) throw error
                    }
                    val messages = runBlocking { groups.getRecentPublicMessages(chatId, 5) }
                    assertEquals(listOf("user"), messages.map { it.senderType })
                    assertEquals("Message to keep after stopping", messages.single().body)
                    compose.onNodeWithText("A late reply").assertDoesNotExist()
                    compose.onNodeWithContentDescription(label(R.string.groupchat_send)).assertIsDisplayed()
                } finally {
                    allowResponse.countDown()
                }
            }
        } finally {
            runBlocking {
                scheduler.stopAndAwaitGroup(chatId)
                groups.deleteChat(chatId)
                assistants.delete(assistant.id)
                settings.deleteProvider(model.providerId)
                settings.saveRagConfig(previousRag)
            }
        }
    }

    private fun assertSettled(chatId: String) {
        compose.waitUntil(8_000) {
            scheduler.generationProgress.value.values.none { it.chatId == chatId } &&
                !scheduler.hasActiveGeneration(chatId)
        }
        assertFalse(runBlocking { groups.getPendingGenerationLedgers().any { it.chatId == chatId } })
    }

    private fun waitForText(text: String) {
        val node = compose.onNodeWithText(text)
        compose.waitUntil(10_000) { node.isDisplayed() }
    }

    private fun label(resource: Int) = context.getString(resource)
}
