package io.zer0.muse.ui.groupchat

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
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
import io.zer0.muse.data.groupchat.GroupChatMessageEntity
import io.zer0.muse.data.groupchat.GroupChatRepository
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.ui.chat.ChatReplyTestServer
import io.zer0.muse.ui.theme.MuseTheme
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class GroupReplyRevisionDeviceTest {
    @get:Rule val compose = createComposeRule()
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun revisingAnOlderReplyUsesItsEarlierPublicHistoryAndKeepsTheOriginalAcrossAFailure() {
        val koin = GlobalContext.get()
        val groups = koin.get<GroupChatRepository>()
        val assistants = koin.get<AssistantRepository>()
        val settings = koin.get<SettingsRepository>()
        val db = koin.get<MuseDb>()
        val suffix = UUID.randomUUID().toString()
        val model = Model("reply-revision-fixture", providerId = "reply-revision-$suffix")
        val assistant = AssistantEntity(
            id = "revision-member-$suffix",
            name = "Reviewer fixture",
            providerId = model.providerId,
            modelId = model.id,
        )
        val chatId = runBlocking { groups.createChat("Earlier reply fixture", listOf(assistant.id)) }
        val original = GroupChatMessageEntity(
            id = "m-$suffix",
            chatId = chatId,
            senderType = "assistant",
            senderId = assistant.id,
            senderName = assistant.name,
            body = "Selected original answer",
            timestamp = 2_000,
        )
        val revised = "A new version tied to the selected answer."
        try {
            ChatReplyTestServer(listOf(null, revised)).use { server ->
                runBlocking {
                    settings.upsertProvider(
                        ProviderConfig(
                            model.providerId,
                            "Reply revision fixture",
                            type = ProviderType.OPENAI,
                            apiKey = "fixture",
                            baseUrl = server.baseUrl,
                            models = listOf(model),
                        ),
                    )
                    assistants.upsert(assistant)
                    val earlier = original.copy(id = "a-$suffix", senderType = "user", body = "Earlier public question")
                    val private = earlier.copy(id = "b-$suffix", body = "Private marker", whisperTargetId = assistant.id)
                    val later = original.copy(id = "z-$suffix", body = "Newer answer of the same assistant")
                    val future = earlier.copy(id = "c-$suffix", body = "Later user topic", timestamp = 3_000)
                    db.groupChatMessageDao().insertAll(listOf(earlier, private, original, later, future))
                    db.groupChatDao().refreshMessageMetadata(chatId, future.body, 5, future.timestamp)
                    assertNull(groups.readRevisionSource(chatId, private.id))
                    assertNull(groups.readRevisionSource("other-group", original.id))
                }
                compose.setContent { MuseTheme { GroupChatDetailScreen(chatId, onBack = {}) } }
                startRevision(original.body)
                val failure = context.getString(R.string.groupchat_revision_failed)
                compose.waitUntil(10_000) { compose.onAllNodes(hasText(failure)).fetchSemanticsNodes().isNotEmpty() }
                assertEquals(5, runBlocking { db.groupChatMessageDao().countByChat(chatId) })
                assertEquals(original, runBlocking { db.groupChatMessageDao().getById(original.id) })

                startRevision(original.body)
                compose.waitUntil(10_000) { compose.onAllNodes(hasText(revised)).fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithText(revised).assertIsDisplayed()
                server.awaitResponses()
                assertEquals(2, server.requests.size)
                for (body in server.requests) {
                    val request = Json.parseToJsonElement(body).jsonObject
                    val prompt = request.getValue("messages").jsonArray.last().jsonObject.getValue("content").jsonPrimitive.content
                    assertTrue("Earlier public question" in prompt)
                    assertTrue(original.body in prompt)
                    assertFalse("Private marker" in prompt)
                    assertFalse("Newer answer of the same assistant" in prompt)
                    assertFalse("Later user topic" in prompt)
                    assertTrue(request["tools"]?.jsonArray.orEmpty().isEmpty())
                }
                runBlocking {
                    val saved = groups.getRecentPublicMessages(chatId, 10).single { it.body == revised }
                    assertEquals(original.id, saved.replyToId)
                    assertEquals(assistant.id, saved.senderId)
                    assertEquals(original, db.groupChatMessageDao().getById(original.id))
                    assertEquals(6, db.groupChatMessageDao().countByChat(chatId))
                    assertEquals(revised, groups.getChat(chatId)?.lastMessagePreview)
                    val snapshot = requireNotNull(groups.readRevisionSource(chatId, original.id))
                    db.groupChatMessageDao().upsert(original.copy(body = "Changed source reply"))
                    assertNull(
                        groups.sendMessage(
                            chatId,
                            "assistant",
                            assistant.id,
                            assistant.name,
                            "Late revision",
                            replyToId = original.id,
                            expectedWriteGeneration = ProcessWriteGate.generation,
                            revisionSource = snapshot,
                        ),
                    )
                    assertEquals(6, db.groupChatMessageDao().countByChat(chatId))
                }
            }
        } finally {
            runBlocking {
                groups.deleteChat(chatId)
                assistants.delete(assistant.id)
                settings.deleteProvider(model.providerId)
            }
        }
    }

    private fun startRevision(text: String) {
        compose.waitUntil(10_000) { compose.onAllNodes(hasText(text), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(text, useUnmergedTree = true).performScrollTo().performTouchInput { doubleClick() }
        compose.onNodeWithText(context.getString(R.string.groupchat_regenerate)).performScrollTo().performClick()
    }
}
