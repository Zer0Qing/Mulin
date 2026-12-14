package io.zer0.muse.ui.groupchat

import android.content.Context
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.ai.core.Model
import io.zer0.ai.core.ModelAbility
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
import io.zer0.muse.data.groupchat.isMissingReply
import io.zer0.muse.schedule.GroupChatScheduler
import io.zer0.muse.ui.chat.ChatReplyTestServer
import io.zer0.muse.ui.chat.captureFeedback77
import io.zer0.muse.ui.theme.MuseTheme
import kotlinx.coroutines.flow.first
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
import java.net.SocketException
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit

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
            compose.onNodeWithContentDescription(label(R.string.action_send)).performClick()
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
            assertNull(
                groups.sendMessage(
                    chatId,
                    "user",
                    "local_user",
                    "User",
                    "Old input",
                    expectedWriteGeneration = staleGeneration,
                    roundCheckpoint = GroupRoundCheckpointWrite.Start(checkpoint.copy(id = "stale-$chatId", memberIndex = 0)),
                ),
            )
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
        val model = Model("stopping-fixture", providerId = "group-stop-${UUID.randomUUID()}", abilities = setOf(ModelAbility.TOOL))
        val assistant = AssistantEntity(
            UUID.randomUUID().toString(),
            "Delayed responder",
            providerId = model.providerId,
            modelId = model.id,
            toolIdsJson = """["generate_qr_code"]""",
        )
        val chatId = runBlocking { groups.createChat("Stopping a round", listOf(assistant.id)) }
        val allowResponse = CountDownLatch(1)
        try {
            ChatReplyTestServer(listOf("A late reply")) { check(allowResponse.await(25, TimeUnit.SECONDS)) }.use { server ->
                try {
                    runBlocking {
                        settings.saveRagConfig(previousRag.copy(enabled = false))
                        settings.upsertProvider(
                            ProviderConfig(
                                model.providerId,
                                "Group stopping fixture",
                                type = ProviderType.OPENAI,
                                apiKey = "fixture",
                                baseUrl = server.baseUrl,
                                models = listOf(model),
                            ),
                        )
                        assistants.upsert(assistant)
                    }
                    compose.setContent { MuseTheme { GroupChatDetailScreen(chatId = chatId, onBack = {}) } }
                    val editor = compose.onNode(hasSetTextAction() and isEnabled())
                    compose.waitUntil(10_000) { compose.onNodeWithText("Stopping a round").isDisplayed() && editor.isDisplayed() }
                    editor.performTextReplacement("Message to keep after stopping")
                    compose.onNodeWithContentDescription(label(R.string.action_send)).performClick()
                    val stop = compose.onNodeWithContentDescription(label(R.string.chat_stop_generation_cd))
                    compose.waitUntil(10_000) { server.requests.size == 1 && stop.isDisplayed() }
                    assertTrue(runBlocking { groups.getPendingGenerationLedgers().any { it.chatId == chatId } })
                    assertTrue("generate_qr_code" in server.requests.single())
                    assertTrue("generate_image" !in server.requests.single())
                    stop.assertIsEnabled().performClick()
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
                    stop.assertDoesNotExist()
                    compose.onNodeWithContentDescription(label(R.string.action_send)).assertIsDisplayed()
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

    @Test
    fun mentionedMemberReactionCanBeRecoveredWithoutRepeatingTheToolOrUserMessage() {
        val frames = listOf(
            """{"choices":[{"delta":{"role":"assistant","reasoning_content":"fixture internal"},"finish_reason":null}]}""",
            """{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"reaction-fixture","type":"function","function":{"name":"react_message","arguments":"{\"emoji\":\"👍\"}"}}]},"finish_reason":"tool_calls"}]}""",
        )
        recoverOfflineReply(whisper = false, firstFrames = frames)
    }

    @Test
    fun cleanedWhisperReplyCanBeRetriedInTheOriginalPrivateConversation() {
        recoverOfflineReply(
            whisper = true,
            firstFrames = listOf(
                """{"choices":[{"delta":{"content":"<think>fixture internal</think>"},"finish_reason":"stop"}]}""",
            ),
        )
    }

    @Test
    fun deletingTheOriginalMessageWhileRetryingDropsTheLateReply() {
        recoverOfflineReply(
            whisper = false,
            firstFrames = listOf("""{"choices":[{"delta":{"content":""},"finish_reason":"stop"}]}"""),
            deleteWhileRetrying = true,
        )
    }

    private fun recoverOfflineReply(whisper: Boolean, firstFrames: List<String>, deleteWhileRetrying: Boolean = false) {
        val settings = GlobalContext.get().get<SettingsRepository>()
        val previousRag = runBlocking { settings.getRagConfig() }
        val model = Model(
            "group-recovery-fixture",
            providerId = UUID.randomUUID().toString(),
            abilities = setOf(ModelAbility.TOOL),
        )
        val member = AssistantEntity(
            UUID.randomUUID().toString(),
            "Reviewer",
            providerId = model.providerId,
            modelId = model.id,
        )
        val chatId = runBlocking {
            assistants.upsert(member)
            groups.createChat("Reply recovery fixture", listOf(member.id))
        }
        val response = "Yes."
        val releaseRetry = CountDownLatch(1)
        try {
            ChatReplyTestServer(
                listOf("", response),
                streamFrames = { index -> if (index == 0) firstFrames else emptyList() },
                beforeResponse = { index ->
                    if (index == 1 && deleteWhileRetrying) check(releaseRetry.await(25, TimeUnit.SECONDS))
                },
            ).use { server ->
                runBlocking {
                    settings.saveRagConfig(previousRag.copy(enabled = false))
                    settings.upsertProvider(
                        ProviderConfig(
                            model.providerId,
                            "Offline reply fixture",
                            type = ProviderType.OPENAI,
                            apiKey = "fixture",
                            baseUrl = server.baseUrl,
                            models = listOf(model),
                        ),
                    )
                }
                compose.setContent { MuseTheme { GroupChatDetailScreen(chatId, onBack = {}) } }
                val editor = compose.onNode(hasSetTextAction() and isEnabled())
                compose.waitUntil(10_000) { editor.isDisplayed() }
                if (whisper) {
                    assertNull(runBlocking { scheduler.sendWhisper(chatId, member.id, "Please confirm.") })
                } else {
                    editor.performTextReplacement("@Reviewer Please confirm.")
                    compose.onNodeWithContentDescription(label(R.string.action_send)).performClick()
                }
                val retry = compose.onNodeWithText(label(R.string.groupchat_reply_retry))
                val missing = context.getString(R.string.groupchat_reply_missing, member.name)
                compose.waitUntil(10_000) {
                    compose.onAllNodesWithText(missing).fetchSemanticsNodes().size == 1 &&
                        compose.onNodeWithText(missing).isDisplayed()
                }
                compose.waitUntil(10_000) {
                    compose.onNode(hasText(label(R.string.groupchat_reply_retry)) and isEnabled()).isDisplayed()
                }

                val before = runBlocking { groups.getRecentMessagesPaged(chatId) }
                val original = before.single { it.senderType == "user" }
                val pending = before.single { it.isMissingReply() }
                assertEquals(original.id, pending.replyToId)
                assertEquals(member.id, pending.senderId)
                assertEquals(whisper, pending.whisperTargetId != null)
                assertEquals(1, server.requests.size)
                retry.performClick()
                if (deleteWhileRetrying) {
                    compose.waitUntil(10_000) { server.requests.size == 2 }
                    try {
                        assertTrue(runBlocking { groups.deleteMessage(original.id) })
                    } finally {
                        releaseRetry.countDown()
                    }
                    server.awaitResponses()
                    assertSettled(chatId)
                    assertTrue(runBlocking { groups.getRecentMessagesPaged(chatId).isEmpty() })
                    // The Room transaction finishes before the lazy list receives its updated snapshot.
                    compose.waitUntil(10_000) {
                        compose.onAllNodesWithText(label(R.string.groupchat_reply_retry)).fetchSemanticsNodes().isEmpty()
                    }
                    retry.assertDoesNotExist()
                    compose.onNodeWithText(response).assertDoesNotExist()
                    assertTrue(runBlocking { groups.getRecentMessagesPaged(chatId).isEmpty() })
                    return
                }
                waitForText(response)
                server.awaitResponses()
                assertSettled(chatId)
                retry.assertDoesNotExist()

                assertEquals(2, server.requests.size)
                assertFalse(server.requests[1].contains("\"tools\""))
                assertFalse(server.requests[1].contains("fixture internal"))
                assertFalse(server.requests[1].contains("reaction-fixture"))
                assertTrue(server.requests[1].contains(model.id))
                val after = runBlocking { groups.getRecentMessagesPaged(chatId) }
                assertEquals(before.map { it.id }, after.map { it.id })
                assertEquals("normal", after.single { it.id == pending.id }.messageType)
                assertEquals(whisper, after.single { it.id == pending.id }.whisperTargetId != null)
                assertEquals(if (whisper) 0 else 1, runBlocking { groups.observeAssistantReactions(chatId).first().size })
                if (whisper) assertTrue(runBlocking { groups.getRecentPublicMessages(chatId, 5).isEmpty() })
            }
        } finally {
            releaseRetry.countDown()
            runBlocking {
                scheduler.stopAndAwaitGroup(chatId)
                groups.deleteChat(chatId)
                assistants.delete(member.id)
                settings.deleteProvider(model.providerId)
                settings.saveRagConfig(previousRag)
            }
        }
    }

    @Test
    fun savedGroupTextSubmitsOnceInOrderAndKeepsTheEditorDraft() {
        val settings = GlobalContext.get().get<SettingsRepository>()
        val previousRag = runBlocking { settings.getRagConfig() }
        val model = Model("saved-group-text", providerId = UUID.randomUUID().toString())
        val assistant = AssistantEntity(
            UUID.randomUUID().toString(),
            "Group fixture",
            providerId = model.providerId,
            modelId = model.id,
        )
        val chatId = runBlocking {
            assistants.upsert(assistant)
            groups.createChat("周末去哪儿", listOf(assistant.id))
        }
        try {
            ChatReplyTestServer(listOf("One group reply.")).use { server ->
                runBlocking {
                    settings.saveRagConfig(previousRag.copy(enabled = false))
                    settings.upsertProvider(
                        ProviderConfig(
                            model.providerId,
                            "Offline group fixture",
                            type = ProviderType.OPENAI,
                            apiKey = "fixture",
                            baseUrl = server.baseUrl,
                            models = listOf(model),
                        ),
                    )
                }
                compose.setContent { MuseTheme { GroupChatDetailScreen(chatId = chatId, onBack = {}) } }
                val editor = compose.onNode(hasSetTextAction() and isEnabled())
                compose.waitUntil(10_000) { editor.isDisplayed() }
                fun store(text: String) {
                    editor.performTextReplacement(text)
                    compose.onNodeWithContentDescription(label(R.string.chat_draft_actions)).performClick()
                    compose.onNodeWithText(label(R.string.chat_draft_store)).performClick()
                    compose.waitUntil(10_000) {
                        compose.onAllNodes(hasText(text) and !hasSetTextAction()).fetchSemanticsNodes().isNotEmpty()
                    }
                }
                val first = "我们去公园吧。"
                val edited = "我们去海边公园吧。"
                val second = "午饭可以在附近吃。"
                val removed = "我还没想好。"
                store(first)
                store(second)
                store(removed)
                val actions = label(R.string.chat_draft_item_actions)
                compose.onAllNodesWithContentDescription(actions)[0].performClick()
                compose.onNodeWithText(label(R.string.common_edit)).performClick()
                compose.onNode(hasSetTextAction() and hasText(first)).performTextReplacement(edited)
                compose.onNodeWithText(label(R.string.common_save)).performClick()
                waitForText(edited)
                compose.onAllNodesWithContentDescription(actions)[2].performClick()
                compose.onNodeWithText(label(R.string.common_delete)).performClick()
                compose.onNodeWithText(label(R.string.chat_draft_delete_title)).assertIsDisplayed()
                compose.onNodeWithText(label(R.string.common_delete)).performClick()
                compose.waitUntil(10_000) { compose.onAllNodes(hasText(removed)).fetchSemanticsNodes().isEmpty() }
                val retained = "我再看看天气。"
                editor.performTextReplacement(retained)
                assertTrue(server.requests.isEmpty())
                captureFeedback77("group-unsent") { compose.onRoot().captureToImage().asAndroidBitmap() }
                compose.onNodeWithText(label(R.string.chat_draft_send_together)).performClick()
                waitForText("One group reply.")
                server.awaitResponses()
                assertSettled(chatId)
                val request = server.requests.single()
                assertTrue(request.indexOf(edited) in 0 until request.indexOf(second))
                assertFalse(request.contains(retained))
                val messages = runBlocking { groups.getRecentPublicMessages(chatId, 5) }
                assertEquals(listOf("user", "assistant"), messages.map { it.senderType })
                assertEquals("$edited\n\n$second", messages.first().body)
                waitForText(edited)
                waitForText(second)
                compose.onNode(hasSetTextAction() and hasText(retained)).assertIsDisplayed()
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
        val send = compose.onNodeWithContentDescription(label(R.string.action_send))
        compose.waitUntil(8_000) {
            scheduler.generationProgress.value.values.none { it.chatId == chatId } &&
                !scheduler.hasActiveGeneration(chatId) && send.isDisplayed()
        }
        assertFalse(runBlocking { groups.getPendingGenerationLedgers().any { it.chatId == chatId } })
    }

    private fun waitForText(text: String) {
        val node = compose.onNodeWithText(text)
        compose.waitUntil(10_000) { node.isDisplayed() }
    }

    private fun label(resource: Int) = context.getString(resource)
}
