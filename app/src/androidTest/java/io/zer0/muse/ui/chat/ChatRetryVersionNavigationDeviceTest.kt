package io.zer0.muse.ui.chat

import android.content.Context
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.Model
import io.zer0.ai.core.ModelAbility
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.ProviderType
import io.zer0.ai.core.ToolCallInfo
import io.zer0.ai.core.UIMessage
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.chat.ConversationTree
import io.zer0.muse.data.chat.ConversationTreeSnapshotStore
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.schedule.ChatGenerationManager
import io.zer0.muse.tools.ToolOutcome
import io.zer0.muse.tools.ToolRegistry
import io.zer0.muse.tools.ToolRiskLevel
import io.zer0.muse.ui.theme.MuseTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import java.util.concurrent.atomic.AtomicInteger
import kotlin.uuid.Uuid

@RunWith(AndroidJUnit4::class)
class ChatRetryVersionNavigationDeviceTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun fiveVersionsCanBeBrowsedFromTheProcessCardAndAfterReopening() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val koin = GlobalContext.get()
        val viewModel = koin.get<ChatViewModel>()
        val settings = koin.get<SettingsRepository>()
        val sessions = koin.get<SessionRepository>()
        val assistants = koin.get<AssistantRepository>()
        val snapshots = koin.get<ConversationTreeSnapshotStore>()
        val database = koin.get<MuseDb>()
        val tools = koin.get<ToolRegistry>()
        val generations = koin.get<ChatGenerationManager>()
        val oldSession = viewModel.snapshot.currentSessionId
        val oldPrefs = runBlocking { settings.getChatPreferences() }
        val mounted = mutableStateOf(true)
        val sessionId = Uuid.random().toString()
        val otherId = Uuid.random().toString()
        val providerId = Uuid.random().toString()
        val toolName = "branch_fixture_${Uuid.random().toString().replace("-", "")}"
        val model = Model("branch-fixture", providerId = providerId, abilities = setOf(ModelAbility.TOOL))
        val assistant = AssistantEntity(
            id = Uuid.random().toString(),
            name = "Branch fixture",
            providerId = providerId,
            modelId = model.id,
            toolIdsJson = """["$toolName"]""",
            toolModelId = model.id,
        )
        val question = UIMessage(role = MessageRole.USER, content = "Fixture question")
        val first = UIMessage(role = MessageRole.ASSISTANT, content = "", reasoning = "First reasoning", durationMs = 78_000)
        val replies = listOf(first, reply("Second reply"), reply(""), reply("Fourth reply", "Fourth reasoning"), reply("Fifth reply"))
            .mapIndexed { i, answer ->
                if (i == 0) {
                    answer
                } else {
                    answer.copy(
                        variantGroupId = first.id.toString(),
                        variantIndex = i,
                        variantCount = 5,
                        parentGroupId = question.id.toString(),
                    )
                }
            }
        val follow = UIMessage(role = MessageRole.USER, content = "Follow the second reply", parentMessageId = replies[1].id.toString())
        val cards = listOf(
            toolCard(replies[0], toolName, "First tool"),
            toolCard(replies[0], toolName, "Second tool"),
            toolCard(replies[2], toolName, "Third version tool"),
        )
        val otherQuestion = UIMessage(role = MessageRole.USER, content = "Unrelated fixture")
        val otherReply = reply("Single-version reply")
        val toolExecutions = AtomicInteger()
        tools.registerOutcome(ToolRegistry.ToolDef(toolName, "Fixture tool", emptyMap(), riskLevel = ToolRiskLevel.SAFE)) {
            toolExecutions.incrementAndGet()
            ToolOutcome.ok("Fixture result")
        }
        try {
            ChatReplyTestServer(listOf("Unexpected generation during navigation")).use { server ->
                runBlocking {
                    settings.upsertProvider(
                        ProviderConfig(
                            providerId,
                            "Branch fixture",
                            ProviderType.OPENAI,
                            server.baseUrl,
                            "fixture",
                            listOf(model),
                        ),
                    )
                    settings.updateChatPreferences {
                        it.copy(
                            showProcess = true,
                            showReasoning = true,
                            showToolCallDetails = true,
                            combineThinkingAndOperations = true,
                            autoScrollToBottom = true,
                        )
                    }
                    assistants.upsert(assistant)
                    for (id in listOf(sessionId, otherId)) {
                        settings.saveSessionProviderOverride(id, providerId)
                        settings.saveSessionModelOverride(id, model.id)
                        database.sessionDao().insert(
                            SessionEntity(id, "Branch fixture", 1, 1, assistantId = assistant.id, ignoreMemory = true),
                        )
                    }
                    val history = listOf(question, first) + cards.take(2) + listOf(replies[1], follow, replies[2], cards[2]) + replies.drop(3)
                    history.forEach { sessions.appendMessage(sessionId, it) }
                    val stored = sessions.readChatHistoryPage(sessionId, pageSize = 50).messages
                    val latest = requireNotNull(ConversationTree.build(stored).selectMessageVersion(replies.last().id))
                    snapshots.save(sessionId, latest)
                    sessions.appendMessage(otherId, otherQuestion)
                    sessions.appendMessage(otherId, otherReply)
                }
                compose.setContent {
                    MuseTheme { if (mounted.value) ChatScreen(onOpenProviderSettings = {}, viewModel = viewModel) }
                }
                val previous = compose.onNodeWithContentDescription(context.getString(R.string.branch_previous))
                val next = compose.onNodeWithContentDescription(context.getString(R.string.branch_next))
                fun expect(index: Int) {
                    val label = compose.onNodeWithText("${index + 1}/5")
                    compose.waitUntil(10_000) {
                        effectiveChatSessionId(viewModel.snapshot) == sessionId && !viewModel.snapshot.isSwitchingSession &&
                            viewModel.messages.value.any { it.id == replies[index].id } && label.isDisplayed()
                    }
                    label.assertIsDisplayed()
                    if (index == 0) previous.assertIsNotEnabled() else previous.assertIsEnabled()
                    if (index == replies.lastIndex) next.assertIsNotEnabled() else next.assertIsEnabled()
                    val selected = viewModel.messages.value.single { it.id == replies[index].id }
                    assertEquals(replies[index].content, selected.content)
                    assertEquals(replies[index].reasoning, selected.reasoning)
                    if (selected.content.isNotBlank()) compose.onNodeWithText(selected.content).assertIsDisplayed()
                    assertEquals(index == 1, viewModel.messages.value.any { it.id == follow.id })
                    assertEquals(
                        cards.filter { it.parentMessageId == replies[index].id.toString() }.map { it.id },
                        viewModel.messages.value.filter { it.toolCallInfo != null }.map { it.id },
                    )
                }
                compose.runOnIdle { viewModel.switchSession(sessionId) }
                expect(4)
                for (index in 3 downTo 0) {
                    previous.performClick()
                    expect(index)
                }
                fun processCount(count: Int): SemanticsMatcher {
                    val summary = context.resources.getQuantityString(R.plurals.chat_process_ops, count, count)
                    return hasClickAction() and SemanticsMatcher("Process summary contains $summary") { node ->
                        node.config.getOrNull(SemanticsProperties.StateDescription)?.split(" · ")?.contains(summary) == true
                    }
                }
                fun expectProcessCount(count: Int) {
                    compose.onNode(processCount(count)).assertIsDisplayed()
                }
                expectProcessCount(2)
                compose.waitUntil(10_000) {
                    runBlocking { snapshots.load(sessionId)?.snapshotVisibleIds?.lastOrNull() == first.id.toString() }
                }
                compose.runOnIdle { viewModel.switchSession(otherId) }
                compose.waitUntil(10_000) { compose.onNodeWithText(otherReply.content).isDisplayed() }
                previous.assertDoesNotExist()
                next.assertDoesNotExist()
                compose.runOnIdle { mounted.value = false }
                compose.runOnIdle { viewModel.switchSession(sessionId) }
                compose.waitUntil(10_000) {
                    effectiveChatSessionId(viewModel.snapshot) == sessionId && !viewModel.snapshot.isSwitchingSession
                }
                compose.runOnIdle { mounted.value = true }
                expect(0)
                expectProcessCount(2)
                for (index in 1..4) {
                    next.performClick()
                    expect(index)
                    if (index == 2) {
                        expectProcessCount(1)
                        runBlocking { settings.updateChatPreferences { it.copy(showToolCallDetails = false) } }
                        compose.waitUntil(10_000) { !viewModel.snapshot.chatPreferences.showToolCallDetails }
                        expect(2)
                        compose.onNode(processCount(1)).assertDoesNotExist()
                        runBlocking { settings.updateChatPreferences { it.copy(showToolCallDetails = true) } }
                        compose.waitUntil(10_000) { viewModel.snapshot.chatPreferences.showToolCallDetails }
                        expectProcessCount(1)
                    }
                }
                assertEquals(0, server.requests.size)
                assertEquals(0, toolExecutions.get())
                assertEquals(
                    replies.map { it.id },
                    viewModel.conversationTree.value.allFlatMessages
                        .filter { row -> replies.any { it.id == row.id } }.map { it.id },
                )
            }
        } finally {
            tools.unregister(toolName)
            compose.runOnIdle {
                mounted.value = false
                oldSession?.let(viewModel::switchSession)
            }
            runBlocking {
                generations.stopAndAwait(sessionId)
                for (id in listOf(sessionId, otherId)) {
                    sessions.deleteSession(id)
                    snapshots.delete(id)
                    settings.saveSessionProviderOverride(id, null)
                    settings.saveSessionModelOverride(id, null)
                }
                settings.deleteProvider(providerId)
                settings.updateChatPreferences {
                    it.copy(
                        showProcess = oldPrefs.showProcess,
                        showReasoning = oldPrefs.showReasoning,
                        showToolCallDetails = oldPrefs.showToolCallDetails,
                        combineThinkingAndOperations = oldPrefs.combineThinkingAndOperations,
                        autoScrollToBottom = oldPrefs.autoScrollToBottom,
                    )
                }
                assistants.delete(assistant.id)
            }
        }
    }

    private fun reply(content: String, reasoning: String? = null) =
        UIMessage(role = MessageRole.ASSISTANT, content = content, reasoning = reasoning)

    private fun toolCard(owner: UIMessage, name: String, result: String) = UIMessage(
        role = MessageRole.ASSISTANT,
        content = "",
        parentMessageId = owner.id.toString(),
        toolCallInfo = ToolCallInfo(name, "{}", result, true, durationMs = 200),
    )
}
