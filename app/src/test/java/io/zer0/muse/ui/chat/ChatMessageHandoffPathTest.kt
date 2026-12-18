package io.zer0.muse.ui.chat

import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.chat.ConversationTree
import io.zer0.muse.data.session.MessageEntity
import io.zer0.muse.ui.agentbot.PendingMessageHandoffBus
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import kotlin.uuid.Uuid

class ChatMessageHandoffPathTest {
    @Before
    fun clearBus() {
        PendingMessageHandoffBus.clear()
    }

    @Test
    fun resolvesLegacyNonUuidMessageIdFromTheVisibleBranch() = runBlocking {
        val fixture = fixture()
        val source = resolveChatMessageHandoffSource(
            store = fixture.store,
            sessionId = "legacy-session-42",
            message = fixture.reply,
            conversationTree = fixture.tree,
            visibleMessages = listOf(fixture.user, fixture.reply),
        )

        assertNotNull(source)
        assertEquals("legacy_msg_007", source?.sourceMessageId)
        assertEquals("legacy-session-42", source?.sourceSessionId)
        assertEquals("grp", source?.sourceVariantGroupId)
        assertEquals(0, source?.sourceVariantIndex ?: -1)
        assertEquals(1, source?.sourceVariantCount ?: -1)
        assertEquals(2L, source?.sourceSeq ?: -1L)
        assertTrue(source?.sourceBranchKey?.isNotBlank() == true)
    }

    @Test
    fun retainedOrUnrelatedCopiesCannotBecomeHandoffSources() = runBlocking {
        val fixture = fixture()
        val session = "legacy-session-42"
        val row = fixture.store.rows.single()
        for (other in listOf(row.copy(superseded = true), row.copy(id = "other"))) {
            assertNull(
                resolveChatMessageHandoffSource(
                    FakeStore(listOf(other), emptyList()), session, fixture.reply, fixture.tree, listOf(fixture.reply),
                ),
            )
        }
    }

    @Test
    fun rejectsMessagesOutsideTheVisibleBranchAndWrongSession() = runBlocking {
        val fixture = fixture()
        val hidden = fixture.reply.copy(id = Uuid.random(), content = "another branch")
        val outside = resolveChatMessageHandoffSource(
            store = fixture.store,
            sessionId = "legacy-session-42",
            message = hidden,
            conversationTree = fixture.tree,
            visibleMessages = listOf(fixture.user, fixture.reply),
        )
        val wrongSession = resolveChatMessageHandoffSource(
            store = fixture.store,
            sessionId = "other-session",
            message = fixture.reply,
            conversationTree = fixture.tree,
            visibleMessages = listOf(fixture.user, fixture.reply),
        )

        assertNull(outside)
        assertNull(wrongSession)
    }

    @Test
    fun acceptsOnlyEnabledAssistants() = runBlocking {
        val store = FakeStore(emptyList(), listOf(
            AssistantEntity(id = "enabled", name = "Enabled", enabled = true),
            AssistantEntity(id = "disabled", name = "Disabled", enabled = false),
        ))

        assertNotNull(resolveChatMessageHandoffAssistant(store, "enabled"))
        assertNull(resolveChatMessageHandoffAssistant(store, "disabled"))
        assertNull(resolveChatMessageHandoffAssistant(store, ""))
    }

    @Test
    fun busConsumesOnceForTheTargetAndRejectsExpiredRequests() {
        assertTrue(
            PendingMessageHandoffBus.publish(
                targetAssistantId = "bot-1",
                sourceSessionId = "legacy-session-42",
                sourceMessageId = "legacy_msg_007",
                sourceBranchKey = "branch-1",
                nowNanos = 1_000L,
                ttlNanos = 100L,
            ),
        )
        assertTrue(
            PendingMessageHandoffBus.publish(
                targetAssistantId = "bot-1",
                sourceSessionId = "legacy-session-42",
                sourceMessageId = "legacy_msg_007",
                sourceBranchKey = "branch-1",
                nowNanos = 1_050L,
                ttlNanos = 100L,
            ),
        )
        assertNull(PendingMessageHandoffBus.consumeFor("bot-2", nowNanos = 1_099L))
        val consumed = PendingMessageHandoffBus.consumeFor("bot-1", nowNanos = 1_099L)
        assertEquals("legacy_msg_007", consumed?.sourceMessageId)
        assertNull(PendingMessageHandoffBus.consumeFor("bot-1", nowNanos = 1_099L))

        assertTrue(PendingMessageHandoffBus.publish("bot-1", "s", "m", nowNanos = 2_000L, ttlNanos = 100L))
        assertTrue(PendingMessageHandoffBus.publish("bot-1", "s", "m", nowNanos = 2_050L, ttlNanos = 100L))
        assertNull(PendingMessageHandoffBus.consumeFor("bot-1", nowNanos = 2_101L))

        assertTrue(PendingMessageHandoffBus.publish("bot-1", "s", "m", nowNanos = 3_000L, ttlNanos = 10L))
        assertNull(PendingMessageHandoffBus.consumeFor("bot-1", nowNanos = 3_011L))
        assertNull(PendingMessageHandoffBus.consumeFor("bot-1", nowNanos = 3_000L))
    }

    @Test
    fun routeAndUiKeepTheSourceOutOfDeepLinksAndRequireExplicitSelection() {
        val route = File("src/main/java/io/zer0/muse/ui/navigation/MuseDestinations.kt").readText()
        val routeDeclaration = route.substringAfter("internal data class AgentMessageHandoffRoute")
            .substringBefore("\n\n")
        val screen = File("src/main/java/io/zer0/muse/ui/chat/ChatScreen.kt").readText()
        val sheets = File("src/main/java/io/zer0/muse/ui/chat/ChatSheets.kt").readText()
        val picker = File("src/main/java/io/zer0/muse/ui/chat/ChatAssistantPicker.kt").readText()
        val host = File("src/main/java/io/zer0/muse/ui/agentbot/AgentMessageHandoffRouteHost.kt").readText()

        assertTrue(routeDeclaration.contains("val assistantId: String"))
        assertFalse(routeDeclaration.contains("sourceMessageId"))
        assertTrue(screen.contains("PendingMessageHandoffBus.publish"))
        assertTrue(screen.contains("navigateToAgent(target.id)"))
        assertTrue(screen.indexOf("sheetState.messageHandoffSource = null") <
            screen.indexOf("navigateToAgent(target.id)"))
        assertTrue(sheets.contains("ChatAssistantPicker("))
        assertTrue(picker.contains("assistants.filter { it.enabled }"))
        assertTrue(picker.contains("enabled = !action.pending"))
        assertTrue(host.contains("botViewModel.bind"))
        assertTrue(host.indexOf("botViewModel.bind") < host.indexOf("AgentBotScreen("))
        assertFalse(host.contains("updateInput("))
        assertTrue(host.contains("origin.restore("))
        assertTrue(host.contains("sharedViewModel.openTaskConversation(sessionId)"))
        assertTrue(host.contains("botViewModel?.awaitHandoffDraft()"))
        assertTrue(host.contains("sharedViewModel.markHandoffMirror("))
        assertFalse(host.contains("DisposableEffect("))
        assertTrue(host.contains("override fun onCleared()"))
        val graph = File("src/main/java/io/zer0/muse/ui/navigation/ChatNavGraph.kt").readText()
        assertTrue(graph.contains("koinViewModel(viewModelStoreOwner = backStackEntry)"))
        assertTrue(host.contains("PendingMessageHandoffBus::clearRequest"))
        assertTrue(host.indexOf("val boundSessionId") < host.indexOf("PendingMessageHandoffBus.consumeFor"))
        assertTrue(host.indexOf("PendingMessageHandoffBus.consumeFor") < host.indexOf("AgentBotScreen("))

        val bubble = File("src/main/java/io/zer0/muse/ui/chat/MessageBubble.kt").readText()
        val handoff = bubble.indexOf("R.string.hana_handoff_plan_action")
        assertTrue(bubble.indexOf("R.string.chat_delegate_action") in 0 until handoff)
        assertTrue(bubble.indexOf("R.string.chat_favorite_add") in 0 until handoff)
        assertTrue(bubble.indexOf("R.string.chat_favorite_remove") in 0 until handoff)
        assertTrue(sheets.contains("R.string.hana_handoff_picker_title"))
        val agentActions = File("src/main/java/io/zer0/muse/ui/agentbot/AgentMessageBubble.kt").readText()
        assertTrue(agentActions.contains("R.string.hana_handoff_action"))
        assertFalse(agentActions.contains("R.string.hana_handoff_plan_action"))
    }

    @Test
    fun sameTextAndSequenceDoNotAuthorizeAnotherDisplayId() = runBlocking {
        val fixture = fixture()
        val other = fixture.reply.copy(id = Uuid.random())
        val messages = listOf(fixture.user, other)
        assertNull(
            resolveChatMessageHandoffSource(fixture.store, "legacy-session-42", other, ConversationTree.build(messages), messages),
        )
    }

    private fun fixture(): Fixture {
        val userId = Uuid.random()
        val user = UIMessage(
            id = userId,
            role = MessageRole.USER,
            content = "请整理会议纪要",
            createdAt = 10L,
            seq = 1L,
        )
        val reply = UIMessage(
            id = Uuid.parse(projectedId("legacy_msg_007")),
            role = MessageRole.ASSISTANT,
            content = "已整理完成",
            createdAt = 20L,
            seq = 2L,
            variantGroupId = "grp",
            variantIndex = 0,
            variantCount = 1,
            parentMessageId = userId.toString(),
            parentGroupId = userId.toString(),
        )
        val tree = ConversationTree.build(listOf(user, reply))
        val row = MessageEntity(
            id = "legacy_msg_007",
            sessionId = "legacy-session-42",
            role = MessageRole.ASSISTANT.name,
            content = reply.content,
            createdAt = reply.createdAt,
            seq = reply.seq,
            variantGroupId = reply.variantGroupId,
            variantIndex = reply.variantIndex,
            variantCount = reply.variantCount,
            parentMessageId = reply.parentMessageId,
            parentGroupId = reply.parentGroupId,
        )
        return Fixture(user, reply, tree, FakeStore(listOf(row), emptyList()))
    }

    private data class Fixture(
        val user: UIMessage,
        val reply: UIMessage,
        val tree: ConversationTree,
        val store: FakeStore,
    )

    private companion object {
        fun projectedId(raw: String): String =
            java.util.UUID.nameUUIDFromBytes("saved:0:$raw".encodeToByteArray()).toString()
    }

    private class FakeStore(
        val rows: List<MessageEntity>,
        private val assistants: List<AssistantEntity>,
    ) : ChatMessageHandoffStore {
        override suspend fun source(sessionId: String, message: UIMessage, generation: Long): MessageEntity? =
            rows.singleOrNull {
                it.sessionId == sessionId && it.deletedAt == null &&
                    projectedId(it.id) == message.id.toString()
            }

        override suspend fun owner(sessionId: String): String = "author"

        override suspend fun assistant(assistantId: String): AssistantEntity? =
            assistants.firstOrNull { it.id == assistantId }
    }
}
