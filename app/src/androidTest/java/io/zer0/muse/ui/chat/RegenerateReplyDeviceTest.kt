package io.zer0.muse.ui.chat

import android.content.Context
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.Model
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.ProviderType
import io.zer0.ai.core.UIMessage
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.chat.ConversationTree
import io.zer0.muse.data.chat.ConversationTreeSnapshotStore
import io.zer0.muse.data.session.MessageEntity
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.schedule.ChatGenerationManager
import io.zer0.muse.ui.theme.MuseTheme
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
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class RegenerateReplyDeviceTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun replyVersionsAreAvailableOnOpenAndEarlierHistoryStillLoads() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val koin = GlobalContext.get()
        val database = koin.get<MuseDb>()
        val viewModel = koin.get<ChatViewModel>()
        val previous = viewModel.snapshot.currentSessionId
        val sessionId = UUID.randomUUID().toString()
        val questionId = UUID.randomUUID().toString()
        val originalId = UUID.randomUUID().toString()
        val retryId = UUID.randomUUID().toString()
        val original = "Original reply far before the window"
        val retry = "Latest reply version after the window"
        val snapshots = koin.get<ConversationTreeSnapshotStore>()
        val repository = koin.get<SessionRepository>()
        val gap = buildList<MessageEntity> {
            repeat(60) { index ->
                val seq = index + 3L
                add(
                    MessageEntity(
                        UUID.randomUUID().toString(),
                        sessionId,
                        "USER",
                        "History page fixture $index",
                        createdAt = seq,
                        seq = seq,
                        parentMessageId = lastOrNull()?.id ?: originalId,
                    ),
                )
            }
        }
        val gapId = gap[4].id
        val showChat = mutableStateOf(false)
        try {
            runBlocking {
                database.sessionDao().insert(SessionEntity(sessionId, "Cross-page reply versions", 1, 1))
                database.messageDao().upsertAll(
                    listOf(
                        MessageEntity(questionId, sessionId, "USER", "Which two versions are visible?", createdAt = 1, seq = 1),
                        MessageEntity(originalId, sessionId, "ASSISTANT", original, createdAt = 2, seq = 2, parentGroupId = questionId),
                        MessageEntity(
                            retryId, sessionId, "ASSISTANT", retry, createdAt = 63, seq = 63, variantGroupId = originalId,
                            variantIndex = 1, parentGroupId = questionId,
                        ),
                    ) + gap,
                )
                // The last visited path ends at the retry. Its sibling owns the earlier continuation.
                val versions = listOf(questionId, originalId, retryId).map { requireNotNull(repository.getMessageAsUiMessage(it)) }
                snapshots.save(sessionId, ConversationTree.build(versions).selectAssistantVariant(questionId, originalId, 1))
            }
            compose.setContent {
                MuseTheme { if (showChat.value) ChatScreen(onOpenProviderSettings = {}, viewModel = viewModel) }
            }
            compose.runOnIdle { viewModel.switchSession(sessionId) }
            compose.waitUntil(15_000) {
                effectiveChatSessionId(viewModel.snapshot) == sessionId && !viewModel.snapshot.isSwitchingSession &&
                    viewModel.conversationTree.value.allFlatMessages.any { it.id.toString() == retryId }
            }
            val contents = viewModel.conversationTree.value.allFlatMessages.mapTo(HashSet()) { it.id.toString() }
            assertTrue(originalId in contents)
            val selected = viewModel.messages.value.last()
            assertEquals(retryId, selected.id.toString())
            assertEquals(2, selected.variantCount)
            assertEquals(1, selected.variantIndex)
            assertFalse(gapId in contents)
            assertTrue(viewModel.snapshot.hasMoreHistory)

            compose.runOnIdle { showChat.value = true }
            val history = compose.onNode(hasScrollToIndexAction())
            history.performScrollToNode(hasText(retry))
            compose.onNodeWithText(retry).assertIsDisplayed()
            compose.onNodeWithContentDescription(context.getString(R.string.branch_previous)).performClick()
            compose.waitUntil(8_000) { viewModel.messages.value.any { it.id.toString() == originalId } }
            history.performScrollToIndex(0)
            compose.waitUntil(20_000) {
                !viewModel.snapshot.isLoadingMore && viewModel.messages.value.any { it.id.toString() == gapId }
            }
            history.performScrollToNode(hasText(original))
            compose.onNodeWithText(original).assertIsDisplayed()
            assertFalse(viewModel.snapshot.hasMoreHistory)
        } finally {
            compose.runOnIdle { previous?.let(viewModel::switchSession) }
            runBlocking {
                snapshots.delete(sessionId)
                database.messageDao().deleteBySession(sessionId)
                database.sessionDao().deleteById(sessionId)
            }
        }
    }

    @Test
    fun regenerateKeepsTheOldReplyAcrossFailureThenAddsOnlyOneVersion() {
        val koin = GlobalContext.get()
        val database = koin.get<MuseDb>()
        val repository = koin.get<SessionRepository>()
        val settings = koin.get<SettingsRepository>()
        val viewModel = koin.get<ChatViewModel>()
        val manager = koin.get<ChatGenerationManager>()
        val previous = viewModel.snapshot.currentSessionId
        val sessionId = UUID.randomUUID().toString()
        val otherSessionId = UUID.randomUUID().toString()
        val providerId = UUID.randomUUID().toString()
        val model = Model(id = "regenerate-reply-fixture", providerId = providerId)
        val question = "Which reply should be regenerated?"
        val original = UIMessage(role = MessageRole.ASSISTANT, content = "This is the original reply.")
        val regenerated = "This second version answers the same question and keeps the original available."
        val context = ApplicationProvider.getApplicationContext<Context>()
        try {
            ChatReplyTestServer(listOf(null, regenerated)).use { server ->
                runBlocking {
                    settings.upsertProvider(
                        ProviderConfig(
                            id = providerId,
                            displayName = "Regenerate reply fixture",
                            type = ProviderType.OPENAI,
                            baseUrl = server.baseUrl,
                            apiKey = "fixture",
                            models = listOf(model),
                        ),
                    )
                    settings.saveSessionProviderOverride(sessionId, providerId)
                    settings.saveSessionModelOverride(sessionId, model.id)
                    database.sessionDao().insert(SessionEntity(sessionId, "Regenerate reply fixture", 1, 1))
                    database.sessionDao().insert(SessionEntity(otherSessionId, "Version switching fixture", 1, 1))
                    repository.appendMessage(sessionId, UIMessage(role = MessageRole.USER, content = question))
                    repository.appendMessage(sessionId, original)
                }
                compose.setContent { MuseTheme { ChatScreen(onOpenProviderSettings = {}, viewModel = viewModel) } }
                compose.runOnIdle { viewModel.switchSession(sessionId) }
                compose.waitUntil(15_000) {
                    val state = viewModel.snapshot
                    effectiveChatSessionId(state) == sessionId && state.activeProviderId == providerId &&
                        state.selectedModelId == model.id && state.providers.any { it.id == providerId } &&
                        viewModel.messages.value.lastOrNull()?.id == original.id
                }
                val regenerate = compose.onNodeWithContentDescription(context.getString(R.string.chat_regenerate_cd))
                regenerate.assertIsDisplayed().performTouchInput {
                    click()
                    click()
                }
                compose.waitUntil(15_000) {
                    server.requests.size == 1 && sessionId !in manager.activeGenerations.value &&
                        viewModel.messages.value.lastOrNull()?.id == original.id
                }
                assertEquals(2, runBlocking { database.messageDao().countBySession(sessionId) })
                compose.onNodeWithText(original.content).assertIsDisplayed()

                regenerate.assertIsDisplayed().performClick()
                compose.waitUntil(15_000) {
                    server.requests.size == 2 && sessionId !in manager.activeGenerations.value &&
                        viewModel.messages.value.lastOrNull()?.content == regenerated
                }
                server.awaitResponses()
                val versions = runBlocking { repository.getVariants(original.id.toString()) }
                assertEquals(listOf(original.content, regenerated), versions.map { it.content })
                assertEquals(listOf(2, 2), versions.map { it.variantCount })
                compose.onNodeWithContentDescription(context.getString(R.string.branch_previous)).performClick()
                compose.onNodeWithText(original.content).assertIsDisplayed()
                compose.onNodeWithContentDescription(context.getString(R.string.branch_next)).performClick()
                compose.onNodeWithText(regenerated).assertIsDisplayed()
                compose.onNodeWithContentDescription(context.getString(R.string.branch_previous)).performClick()
                compose.runOnIdle { viewModel.switchSession(otherSessionId) }
                compose.waitUntil(15_000) {
                    effectiveChatSessionId(viewModel.snapshot) == otherSessionId && !viewModel.snapshot.isSwitchingSession
                }
                compose.runOnIdle { viewModel.switchSession(sessionId) }
                compose.waitUntil(15_000) {
                    effectiveChatSessionId(viewModel.snapshot) == sessionId && !viewModel.snapshot.isSwitchingSession
                }
                compose.onNodeWithText(original.content).assertIsDisplayed()
                server.requests.forEach { body ->
                    val messages = Json.parseToJsonElement(body).jsonObject.getValue("messages").jsonArray
                    assertEquals(question, messages.last().jsonObject.getValue("content").jsonPrimitive.content)
                }
            }
        } finally {
            compose.runOnIdle { previous?.let(viewModel::switchSession) }
            runBlocking {
                settings.saveSessionModelOverride(sessionId, null)
                settings.saveSessionProviderOverride(sessionId, null)
                settings.deleteProvider(providerId)
                database.messageDao().deleteBySession(sessionId)
                database.sessionDao().deleteById(sessionId)
                database.sessionDao().deleteById(otherSessionId)
            }
        }
    }
}
