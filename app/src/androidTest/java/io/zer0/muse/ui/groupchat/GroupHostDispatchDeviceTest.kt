package io.zer0.muse.ui.groupchat

import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.ai.core.Model
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.ProviderType
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.groupchat.GroupChatRepository
import io.zer0.muse.schedule.GroupChatScheduler
import io.zer0.muse.ui.chat.ChatReplyTestServer
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class GroupHostDispatchDeviceTest {
    @Test
    fun incompleteRosterStartsNoMemberRequests() = runBlocking {
        // Keep extra responses available so the server counts unexpected member requests.
        ChatReplyTestServer(
            listOf("Member A", "Unexpected reply", "Unexpected reply", "Unexpected reply"),
            includeDoneFrame = { it != 0 },
            streamFrames = { index ->
                if (index == 0) {
                    listOf("""{"choices":[{"delta":{"content":"Member A"},"finish_reason":null}]}""")
                } else {
                    emptyList()
                }
            },
        ).use { server ->
            checkDispatch(server, expectedMembers = emptyList())
        }
    }

    @Test
    fun completedRosterStartsExactlyTheListedMembersInOrder() = runBlocking {
        ChatReplyTestServer(listOf("Member A\nMember B", "Reply A", "Reply B")).use { server ->
            checkDispatch(server, expectedMembers = listOf("Member A", "Member B"))
        }
    }

    private suspend fun checkDispatch(server: ChatReplyTestServer, expectedMembers: List<String>) {
        val koin = GlobalContext.get()
        val groups = koin.get<GroupChatRepository>()
        val assistants = koin.get<AssistantRepository>()
        val settings = koin.get<SettingsRepository>()
        val scheduler = koin.get<GroupChatScheduler>()
        val priorRag = settings.getRagConfig()
        val model = Model("host-fixture", providerId = UUID.randomUUID().toString())
        val members = listOf("Host", "Member A", "Member B").map {
            AssistantEntity(UUID.randomUUID().toString(), it, providerId = model.providerId, modelId = model.id)
        }
        val chatId = groups.createChat("Host dispatch fixture", members.map(AssistantEntity::id), discussionMode = "host")
        try {
            settings.saveRagConfig(priorRag.copy(enabled = false))
            settings.upsertProvider(
                ProviderConfig(
                    model.providerId,
                    "Group host fixture",
                    type = ProviderType.OPENAI,
                    apiKey = "fixture",
                    baseUrl = server.baseUrl,
                    models = listOf(model),
                ),
            )
            members.forEach { assistants.upsert(it) }
            assertTrue(groups.updateChat(chatId, hostId = members.first().id))
            val message = "Which members should answer this example?"
            assertTrue(
                scheduler.submitUserMessage(
                    chatId,
                    message,
                    emptyList(),
                    emptyList(),
                    UUID.randomUUID().toString(),
                    ProcessWriteGate.generation,
                ),
            )
            withTimeout(25_000) {
                while (server.requests.isEmpty() || scheduler.hasActiveGeneration(chatId)) delay(25)
            }
            val history = groups.getRecentPublicMessages(chatId, 8)
            assertEquals(message, history.single { it.senderType == "user" }.body)
            val namesById = members.associate { it.id to it.name }
            assertEquals(expectedMembers, history.filter { it.senderType == "assistant" }.map { namesById[it.senderId] })
            assertEquals(1 + expectedMembers.size, server.requests.size)
        } finally {
            scheduler.stopAndAwaitGroup(chatId)
            groups.deleteChat(chatId)
            members.forEach { assistants.delete(it.id) }
            settings.deleteProvider(model.providerId)
            settings.saveRagConfig(priorRag)
        }
    }
}
