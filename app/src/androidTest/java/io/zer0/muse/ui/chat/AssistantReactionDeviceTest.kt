package io.zer0.muse.ui.chat

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.ai.core.Model
import io.zer0.ai.core.ModelAbility
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.ProviderType
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.groupchat.GroupChatRepository
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.schedule.ChatGenerationManager
import io.zer0.muse.schedule.GroupChatScheduler
import io.zer0.muse.ui.groupchat.GroupChatDetailScreen
import io.zer0.muse.ui.theme.MuseTheme
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext

@RunWith(AndroidJUnit4::class)
class AssistantReactionDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val app = ApplicationProvider.getApplicationContext<Context>()
    private val koin get() = GlobalContext.get()

    @Test
    fun ordinaryReplyAndReactionShareOneModelRequest() {
        val db = koin.get<MuseDb>()
        val sessions = koin.get<SessionRepository>()
        val settings = koin.get<SettingsRepository>()
        val assistants = koin.get<AssistantRepository>()
        val vm = koin.get<ChatViewModel>()
        val previousSession = vm.snapshot.currentSessionId
        val previousPrefs = runBlocking { settings.getChatPreferences() }
        val previousRag = runBlocking { settings.getRagConfig() }
        val sessionId = id()
        val model = model()
        val assistant = assistant("Reaction fixture", model)
        val question = "I finished the first draft!"
        val reply = "You reached the first milestone."
        try {
            ChatReplyTestServer(listOf(reply), streamFrames = { reactionFrames(reply, "🎉") }).use { server ->
                runBlocking {
                    settings.upsertProvider(provider(model, server))
                    settings.saveSessionProviderOverride(sessionId, model.providerId)
                    settings.saveSessionModelOverride(sessionId, model.id)
                    settings.updateChatPreferences { it.copy(streamResponse = true, pauseToolExecution = false) }
                    settings.saveRagConfig(previousRag.copy(enabled = false))
                    assistants.upsert(assistant)
                    db.sessionDao().insert(SessionEntity(sessionId, "Reaction fixture", 1, 1, assistantId = assistant.id))
                }
                compose.setContent { MuseTheme { ChatScreen(onOpenProviderSettings = {}, viewModel = vm) } }
                compose.runOnIdle { vm.switchSession(sessionId) }
                compose.waitUntil(15_000) {
                    effectiveChatSessionId(vm.snapshot) == sessionId && !vm.snapshot.isSwitchingSession &&
                        vm.snapshot.selectedModelId == model.id && vm.snapshot.chatPreferences.streamResponse
                }
                compose.runOnIdle {
                    vm.updateInput(question)
                    vm.send()
                }
                val corner = compose.onNodeWithContentDescription(description(assistant.name, "🎉"), useUnmergedTree = true)
                compose.waitUntil(30_000) { corner.isDisplayed() && !vm.snapshot.isStreaming }
                compose.onNodeWithText(reply).assertExists()
                server.awaitResponses()
                assertTrue(server.requests.single().contains("react_message"))
                val saved = runBlocking { sessions.observeAssistantReactions(sessionId).first().single() }
                assertEquals(vm.messages.value.single { it.content == question }.id.toString(), saved.targetMessageId)
            }
        } finally {
            compose.runOnIdle { previousSession?.let(vm::switchSession) }
            runBlocking {
                koin.get<ChatGenerationManager>().stopAndAwait(sessionId)
                sessions.deleteSession(sessionId)
                settings.saveSessionProviderOverride(sessionId, null)
                settings.saveSessionModelOverride(sessionId, null)
                settings.updateChatPreferences {
                    it.copy(streamResponse = previousPrefs.streamResponse, pauseToolExecution = previousPrefs.pauseToolExecution)
                }
                settings.saveRagConfig(previousRag)
                settings.deleteProvider(model.providerId)
                assistants.delete(assistant.id)
            }
        }
    }

    @Test
    fun twoGroupMembersReactToTheOriginalMessageAfterSwitchingRooms() {
        val groups = koin.get<GroupChatRepository>()
        val scheduler = koin.get<GroupChatScheduler>()
        val settings = koin.get<SettingsRepository>()
        val assistants = koin.get<AssistantRepository>()
        val previousRag = runBlocking { settings.getRagConfig() }
        val model = model()
        val members = listOf(assistant("Juniper", model), assistant("Cedar", model))
        val (originalRoom, otherRoom) = runBlocking {
            members.forEach { assistants.upsert(it) }
            val ids = members.map { it.id }
            groups.createChat("Reaction room", ids) to groups.createChat("Other room", ids)
        }
        val displayedRoom = mutableStateOf(originalRoom)
        val released = CountDownLatch(1)
        val replies = listOf("The draft is ready for review.", "I can review the draft.")
        val emojis = listOf("👀", "👍")
        try {
            ChatReplyTestServer(
                replies,
                streamFrames = { index -> reactionFrames(replies[index], emojis[index]) },
                beforeResponse = { if (it == 0) check(released.await(25, TimeUnit.SECONDS)) },
            ).use { server ->
                try {
                    runBlocking {
                        settings.upsertProvider(provider(model, server))
                        settings.saveRagConfig(previousRag.copy(enabled = false))
                    }
                    compose.setContent {
                        MuseTheme { key(displayedRoom.value) { GroupChatDetailScreen(displayedRoom.value, onBack = {}) } }
                    }
                    val question = "The draft is finished."
                    val title = compose.onNodeWithText("Reaction room")
                    compose.waitUntil(10_000) { title.isDisplayed() }
                    compose.onNode(hasSetTextAction()).performTextReplacement(question)
                    compose.onNodeWithContentDescription(app.getString(R.string.groupchat_send)).performClick()
                    compose.waitUntil(10_000) { server.requests.size == 1 }
                    compose.runOnIdle { displayedRoom.value = otherRoom }
                    val otherTitle = compose.onNodeWithText("Other room")
                    compose.waitUntil(10_000) { otherTitle.isDisplayed() }
                    released.countDown()
                    compose.waitUntil(30_000) { server.requests.size == 2 && !scheduler.hasActiveGeneration(originalRoom) }
                    server.awaitResponses()
                    assertTrue(server.requests.all { it.contains("react_message") })

                    val descriptions = members.zip(emojis).map { (member, emoji) ->
                        compose.onNodeWithContentDescription(description(member.name, emoji), useUnmergedTree = true)
                    }
                    descriptions.forEach { it.assertDoesNotExist() }
                    assertTrue(runBlocking { groups.observeAssistantReactions(otherRoom).first().isEmpty() })
                    compose.runOnIdle { displayedRoom.value = originalRoom }
                    compose.waitUntil(15_000) { descriptions.all { it.isDisplayed() } }
                    val (input, saved) = runBlocking {
                        groups.getRecentPublicMessages(originalRoom, 10).single { it.body == question } to
                            groups.observeAssistantReactions(originalRoom).first()
                    }
                    assertEquals(setOf(input.id), saved.map { it.targetMessageId }.toSet())
                    assertEquals(members.map { it.id }.zip(emojis).toMap(), saved.associate { it.botId to it.assetRef })
                } finally {
                    released.countDown()
                }
            }
        } finally {
            runBlocking {
                scheduler.stopAndAwaitGroup(originalRoom)
                groups.deleteChat(originalRoom)
                groups.deleteChat(otherRoom)
                members.forEach { assistants.delete(it.id) }
                settings.deleteProvider(model.providerId)
                settings.saveRagConfig(previousRag)
            }
        }
    }

    private fun model() = Model("reaction-model-${id()}", providerId = id(), abilities = setOf(ModelAbility.TOOL))

    private fun assistant(name: String, model: Model) =
        AssistantEntity(id(), name, providerId = model.providerId, modelId = model.id)

    private fun provider(model: Model, server: ChatReplyTestServer) =
        ProviderConfig(model.providerId, "Reaction provider", ProviderType.OPENAI, server.baseUrl, "fixture", listOf(model))

    private fun id() = UUID.randomUUID().toString()

    private fun description(name: String, emoji: String) = app.getString(R.string.chat_reaction_by_assistant, name, emoji)

    private fun reactionFrames(reply: String, emoji: String): List<String> {
        val content = JsonPrimitive(reply)
        val argumentStart = JsonPrimitive("{\"emoji\":\"")
        val argumentEnd = JsonPrimitive("$emoji\"}")
        return listOf(
            """{"choices":[{"delta":{"content":$content,"tool_calls":[{"index":0,"id":"fixture-react","type":"function","function":{"name":"react_message","arguments":$argumentStart}}]},"finish_reason":null}]}""",
            """{"choices":[{"delta":{"tool_calls":[{"index":0,"function":{"arguments":$argumentEnd}}]},"finish_reason":"tool_calls"}]}""",
        )
    }
}
