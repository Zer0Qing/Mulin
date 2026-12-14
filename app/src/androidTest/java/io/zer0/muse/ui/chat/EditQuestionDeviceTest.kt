package io.zer0.muse.ui.chat

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.Model
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.ProviderType
import io.zer0.ai.core.UIMessage
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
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
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class EditQuestionDeviceTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun failedSaveKeepsTheEditorAndRetryUsesOnlyTheEarlierQuestion() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val koin = GlobalContext.get()
        val database = koin.get<MuseDb>()
        val repository = koin.get<SessionRepository>()
        val settings = koin.get<SettingsRepository>()
        val viewModel = koin.get<ChatViewModel>()
        val manager = koin.get<ChatGenerationManager>()
        val previous = viewModel.snapshot.currentSessionId
        val sessionId = UUID.randomUUID().toString()
        val providerId = UUID.randomUUID().toString()
        val trigger = "reject_edited_question_${sessionId.replace('-', '_')}"
        val model = Model(id = "edit-question-fixture", providerId = providerId)
        val oldQuestion = UIMessage(role = MessageRole.USER, content = "Original earlier question", createdAt = 1)
        val oldReply = UIMessage(role = MessageRole.ASSISTANT, content = "Original earlier reply", createdAt = 2)
        val laterQuestion = "Later unrelated question"
        val laterReply = "Later unrelated reply"
        val edited = "Revised earlier question"
        val response = "A fresh reply to the revised earlier question, with the later conversation kept in place."
        val composerDraft = "Unsent separate composer draft"
        try {
            ChatReplyTestServer(listOf(null, response)).use { server ->
                runBlocking {
                    settings.upsertProvider(
                        ProviderConfig(
                            id = providerId,
                            displayName = "Edit question fixture",
                            type = ProviderType.OPENAI,
                            baseUrl = server.baseUrl,
                            apiKey = "fixture",
                            models = listOf(model),
                        ),
                    )
                    settings.saveSessionProviderOverride(sessionId, providerId)
                    settings.saveSessionModelOverride(sessionId, model.id)
                    database.sessionDao().insert(SessionEntity(sessionId, "Edit question fixture", 1, 1))
                    repository.appendMessage(sessionId, oldQuestion)
                    repository.appendMessage(sessionId, oldReply)
                    repository.appendMessage(sessionId, UIMessage(role = MessageRole.USER, content = laterQuestion, createdAt = 3))
                    repository.appendMessage(sessionId, UIMessage(role = MessageRole.ASSISTANT, content = laterReply, createdAt = 4))
                }
                database.openHelper.writableDatabase.execSQL(
                    "CREATE TRIGGER $trigger BEFORE INSERT ON messages " +
                        "WHEN NEW.sessionId = '$sessionId' AND NEW.role = 'ASSISTANT' AND NEW.content = '' " +
                        "BEGIN SELECT RAISE(ABORT, 'fixture rejected the new reply row'); END",
                )
                compose.setContent { MuseTheme { ChatScreen(onOpenProviderSettings = {}, viewModel = viewModel) } }
                compose.runOnIdle { viewModel.switchSession(sessionId) }
                compose.waitUntil(15_000) {
                    val state = viewModel.snapshot
                    effectiveChatSessionId(state) == sessionId && state.activeProviderId == providerId &&
                        state.selectedModelId == model.id && state.providers.any { it.id == providerId } &&
                        viewModel.messages.value.lastOrNull()?.content == laterReply
                }
                compose.runOnIdle {
                    viewModel.updateInput(composerDraft)
                    viewModel.setTargetMessage(oldQuestion.id.toString(), query = null)
                }
                compose.waitUntil(8_000) {
                    runBlocking {
                        ChatInputDraft.decode(database.sessionDao().getById(sessionId)?.inputDraft.orEmpty()).text == composerDraft
                    }
                }
                compose.doubleTapMessageBody(oldQuestion.content)
                compose.tapChatSheetAction(context.getString(R.string.common_edit))
                val editor = hasSetTextAction() and hasAnyAncestor(isDialog())
                val send = compose.onNode(hasText(context.getString(R.string.action_send)) and hasAnyAncestor(isDialog()))
                compose.onNode(editor).performTextReplacement(edited)
                send.performClick()
                compose.waitUntil(5_000) {
                    compose.onAllNodes(hasText(context.getString(R.string.common_save_failed))).fetchSemanticsNodes().size == 1
                }
                compose.onNode(editor and hasText(edited)).assertIsDisplayed()
                assertEquals(4, runBlocking { database.messageDao().countBySession(sessionId) })
                assertEquals(0, server.requests.size)
                assertEquals(composerDraft, viewModel.snapshot.input)
                database.openHelper.writableDatabase.execSQL("DROP TRIGGER IF EXISTS $trigger")

                send.performClick()
                compose.waitUntil(15_000) {
                    server.requests.size == 1 && sessionId !in manager.activeGenerations.value &&
                        viewModel.snapshot.streamState.failedEditedQuestionId != null
                }
                compose.onNodeWithText(context.getString(R.string.common_retry)).assertIsDisplayed().performClick()
                compose.waitUntil(15_000) {
                    sessionId !in manager.activeGenerations.value && viewModel.messages.value.any { it.content == response }
                }
                server.awaitResponses()
                compose.onNode(editor).assertDoesNotExist()
                assertEquals("", viewModel.snapshot.input)
                server.requests.forEach { body ->
                    val messages = Json.parseToJsonElement(body).jsonObject.getValue("messages").jsonArray
                    assertEquals(edited, messages.last().jsonObject.getValue("content").jsonPrimitive.content)
                    assertFalse(messages.toString().contains(laterQuestion))
                    assertFalse(messages.toString().contains(laterReply))
                }
                assertEquals(oldQuestion.id.toString(), runBlocking { repository.getMessageById(oldReply.id.toString()) }?.parentGroupId)
                assertEquals(listOf(edited, response), viewModel.messages.value.map { it.content })
                compose.onNodeWithText(laterReply).assertDoesNotExist()
                val branchDraft = "Draft only for the revised question"
                compose.runOnIdle { viewModel.updateInput(branchDraft) }
                compose.onNodeWithContentDescription(context.getString(R.string.branch_previous)).performClick()
                val originalThread = listOf(oldQuestion.content, oldReply.content, laterQuestion, laterReply)
                compose.waitUntil(8_000) { viewModel.messages.value.map { it.content } == originalThread }
                assertEquals(composerDraft, viewModel.snapshot.input)
                compose.onNodeWithContentDescription(context.getString(R.string.branch_next)).performClick()
                compose.waitUntil(8_000) { viewModel.messages.value.map { it.content } == listOf(edited, response) }
                assertEquals(branchDraft, viewModel.snapshot.input)
            }
        } finally {
            database.openHelper.writableDatabase.execSQL("DROP TRIGGER IF EXISTS $trigger")
            compose.runOnIdle { previous?.let(viewModel::switchSession) }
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
