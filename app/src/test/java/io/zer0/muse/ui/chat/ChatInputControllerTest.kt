package io.zer0.muse.ui.chat

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.common.ProcessWriteGate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 内存实现的 [ChatStateAccessor],供 Controller 纯逻辑测试。 */
private class FakeAccessor(initial: ChatUiState) : ChatStateAccessor {
    private val state = MutableStateFlow(initial)
    override val snapshot: ChatUiState get() = state.value
    override fun update(transform: (ChatUiState) -> ChatUiState) = state.update(transform)
    override val messagesSnapshot: List<UIMessage> get() = emptyList()
    override fun updateMessages(transform: (List<UIMessage>) -> List<UIMessage>) = Unit
    override val coroutineScope: CoroutineScope get() = CoroutineScope(Dispatchers.Unconfined)
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ChatInputControllerTest {

    private val appContext: Context get() = ApplicationProvider.getApplicationContext()

    private fun controller(
        state: ChatUiState,
        onSend: (List<PendingMessage>, String) -> Boolean = { _, _ -> true },
        persistQueueChange: suspend (ComposerQueueChange) -> Boolean = { true },
    ): Pair<ChatInputController, FakeAccessor> {
        val accessor = FakeAccessor(state)
        return ChatInputController(accessor, appContext, onSend, persistQueueChange) to accessor
    }

    @Test
    fun `updateInput does not mark typing as draft`() {
        // v2.6.7: 这是用户反馈的直接回归——“打什么字进去它都会显示是草稿”。
        // 输入就是输入，不是草稿状态；只有从持久化恢复的内容才算草稿。
        // 草稿标记不再点亮，hasDraft 保持进入时的值（false）。
        val (controller, accessor) = controller(
            ChatUiState(inputState = ChatInputState(input = "x", hasDraft = false, inputHistoryIndex = 0)),
        )
        controller.updateInput("y")
        assertEquals("y", accessor.snapshot.input)
        assertFalse("用户键入不应点亮草稿标记", accessor.snapshot.hasDraft)
        assertEquals(null, accessor.snapshot.inputHistoryIndex)
    }

    @Test
    fun `updateInput preserves restored draft flag`() {
        // 从持久化恢复的草稿（hasDraft=true）在用户继续编辑时不应被当成“新输入”而洗掉，
        // 也不应反过来把普通输入升格为草稿——两边都保持各管各的。
        val (controller, accessor) = controller(
            ChatUiState(inputState = ChatInputState(input = "恢复的草稿", hasDraft = true)),
        )
        controller.updateInput("恢复的草稿改")
        assertEquals("恢复的草稿改", accessor.snapshot.input)
        assertTrue("仍是草稿内容", accessor.snapshot.hasDraft)
    }

    @Test
    fun `updating input with a screenshot keeps existing pending images`() {
        val (controller, accessor) = controller(
            ChatUiState(inputState = ChatInputState(input = "原草稿", pendingImages = listOf("existing"))),
        )

        controller.updateInput("原草稿\n\n屏幕资料", imageBase64 = "screenshot")

        assertEquals("原草稿\n\n屏幕资料", accessor.snapshot.input)
        assertEquals(listOf("existing", "screenshot"), accessor.snapshot.pendingImages)
    }

    @Test
    fun `updateInput with blank text clears input`() {
        val (controller, accessor) = controller(
            ChatUiState(inputState = ChatInputState(input = "x", hasDraft = true)),
        )
        controller.updateInput("")
        assertEquals("", accessor.snapshot.input)
        // v2.6.7: 清空输入不再改动草稿标记（草稿的生死由持久化层管，不由键入管）。
        assertTrue("清空文本不重置草稿来源标记", accessor.snapshot.hasDraft)
    }

    @Test
    fun `enqueuePendingSend moves input and images into queue`() = runBlocking {
        val (controller, accessor) = controller(
            ChatUiState(
                inputState = ChatInputState(input = "hello", pendingImages = listOf("img1")),
                sessionState = ChatSessionState(currentSessionId = "s1"),
            ),
        )
        controller.enqueuePendingSend()
        val queue = accessor.snapshot.sendQueue
        assertEquals(1, queue.size)
        assertEquals("hello", queue[0].text)
        assertFalse(queue[0].autoSteer)
        assertTrue(accessor.claimSteeringMessages("s1").isEmpty())
        assertEquals(listOf("img1"), queue[0].images)
        assertEquals("", accessor.snapshot.input)
        assertTrue(accessor.snapshot.pendingImages.isEmpty())
    }

    @Test
    fun `enqueuePendingSend ignores blank input without images`() = runBlocking {
        val (controller, accessor) = controller(
            ChatUiState(
                inputState = ChatInputState(input = "   "),
                sessionState = ChatSessionState(currentSessionId = "s1"),
            ),
        )
        controller.enqueuePendingSend()
        assertTrue(accessor.snapshot.sendQueue.isEmpty())
    }

    @Test
    fun `queued reply keeps its quote and can only be edited or sent from its own conversation`() = runBlocking {
        val source = UIMessage(role = MessageRole.ASSISTANT, content = "Previewed excerpt")
        val document = PendingDocument(name = "notes.txt", content = "Attached notes", charCount = 14)
        var sent: PendingMessage? = null
        val (controller, accessor) = controller(
            ChatUiState(
                inputState = ChatInputState(input = "Follow up", replyingTo = source, pendingDocuments = listOf(document)),
                sessionState = ChatSessionState(currentSessionId = "original"),
            ),
            onSend = { items, _ ->
                sent = items.single()
                true
            },
        )
        controller.enqueuePendingSend()
        assertEquals(null, accessor.snapshot.replyingTo)
        assertTrue(accessor.snapshot.pendingDocuments.isEmpty())
        val queued = accessor.snapshot.sendQueue.single()
        assertTrue(queued.outgoingText().contains("> Previewed excerpt"))
        assertTrue(queued.outgoingText().contains("Attached notes"))

        accessor.update { it.copy(currentSessionId = "other") }
        assertTrue(accessor.snapshot.visiblePendingMessages().isEmpty())
        controller.editPendingSend(queued.id, "Edited follow up")
        controller.sendPendingSend(queued.id)
        controller.removePendingSend(queued.id)
        assertEquals(1, accessor.snapshot.sendQueue.size)
        assertEquals(null, sent)
        assertEquals(null, accessor.snapshot.replyingTo)

        accessor.update { it.copy(currentSessionId = "original") }
        controller.editPendingSend(queued.id, "Edited follow up")
        assertEquals(null, accessor.snapshot.replyingTo)
        assertTrue(accessor.snapshot.pendingDocuments.isEmpty())
        controller.sendPendingSend(queued.id)
        assertEquals(queued.copy(text = "Edited follow up").outgoingText(), sent?.outgoingText())
        assertEquals(source, sent?.replySource)
        assertEquals(listOf(document), sent?.documents)
        assertTrue(accessor.snapshot.sendQueue.isEmpty())
    }

    @Test
    fun `navigateInputHistory walks older then newer`() {
        val (controller, accessor) = controller(
            ChatUiState(inputState = ChatInputState(input = "", inputHistory = listOf("recent", "older"))),
        )
        controller.navigateInputHistory(-1)
        assertEquals("recent", accessor.snapshot.input)
        assertEquals(0, accessor.snapshot.inputHistoryIndex)
        controller.navigateInputHistory(-1)
        assertEquals("older", accessor.snapshot.input)
        assertEquals(1, accessor.snapshot.inputHistoryIndex)
    }

    @Test
    fun `history returns to the original draft even after recalling multiline text`() {
        val (controller, accessor) = controller(
            ChatUiState(
                inputState = ChatInputState(input = "Draft", inputHistory = listOf("Past\nmessage")),
            ),
        )
        assertFalse(controller.navigateInputHistory(1))
        assertTrue(controller.navigateInputHistory(-1))
        assertEquals("Past\nmessage", accessor.snapshot.input)
        assertEquals("Draft", ChatInputDraft.capture(accessor.snapshot).text)
        assertTrue(controller.navigateInputHistory(1))
        assertEquals("Draft", accessor.snapshot.input)
        assertEquals(null, accessor.snapshot.inputHistoryIndex)
        assertEquals(null, accessor.snapshot.inputHistoryDraft)
    }

    @Test
    fun `editing recalled history replaces the draft and exits navigation`() {
        val (controller, accessor) = controller(
            ChatUiState(
                inputState = ChatInputState(input = "Original draft", inputHistory = listOf("Past message")),
            ),
        )
        assertTrue(controller.navigateInputHistory(-1))
        controller.updateInput("Edited past message")
        assertFalse(controller.navigateInputHistory(1))
        assertEquals("Edited past message", ChatInputDraft.capture(accessor.snapshot).text)
    }

    @Test
    fun `editing an unsent message keeps its place and leaves input history intact`() = runBlocking {
        val pending = PendingMessage("Queued", sessionId = "s1")
        val (controller, accessor) = controller(
            ChatUiState(
                inputState = ChatInputState(input = "Original draft", inputHistory = listOf("Past message"), sendQueue = listOf(pending)),
                sessionState = ChatSessionState(currentSessionId = "s1"),
            ),
        )
        assertTrue(controller.navigateInputHistory(-1))
        assertTrue(controller.editPendingSend(pending.id, "Edited"))

        assertEquals("Past message", accessor.snapshot.input)
        assertEquals("Original draft", accessor.snapshot.inputHistoryDraft)
        val edited = accessor.snapshot.sendQueue.single()
        assertEquals(pending.id, edited.id)
        assertEquals(pending.queueOrder, edited.queueOrder)
        assertEquals("Edited", edited.text)
    }

    @Test
    fun `clearPendingQueue removes only the current conversation's messages`() = runBlocking {
        val other = PendingMessage("b", sessionId = "s2")
        val (controller, accessor) = controller(
            ChatUiState(
                inputState = ChatInputState(sendQueue = listOf(PendingMessage("a", sessionId = "s1"), other)),
                sessionState = ChatSessionState(currentSessionId = "s1"),
            ),
        )
        controller.clearPendingQueue("s2")
        assertEquals(2, accessor.snapshot.sendQueue.size)
        controller.clearPendingQueue("s1")
        assertEquals(listOf(other), accessor.snapshot.sendQueue)
    }

    @Test
    fun `sendPendingSend dequeues and invokes send callback`() = runBlocking {
        val sent = mutableListOf<Pair<PendingMessage, String>>()
        val item = PendingMessage("hi", listOf("p"), sessionId = "s1")
        val next = PendingMessage("next", sessionId = "s1")
        val (controller, accessor) = controller(
            ChatUiState(
                inputState = ChatInputState(input = "Draft", sendQueue = listOf(item, next)),
                sessionState = ChatSessionState(currentSessionId = "s1"),
            ),
            onSend = { message, session -> sent.add(message.single() to session) },
        )
        controller.sendPendingSend(item.id)
        controller.sendPendingSend(item.id)
        controller.removePendingSend(item.id)
        assertEquals(listOf(next), accessor.snapshot.sendQueue)
        assertEquals(listOf(item to "s1"), sent)
        assertEquals("Draft", accessor.snapshot.input)
    }

    // ── P0-7: 待发队列"单独发送"护栏 ──

    @Test
    fun `sendPendingSend in agent mode uses agent session id`() {
        val item = PendingMessage("agent msg", sessionId = "agent-session")
        var sent: Pair<PendingMessage, String>? = null
        val (controller, accessor) = controller(
            ChatUiState(
                inputState = ChatInputState(sendQueue = listOf(item)),
                sessionState = ChatSessionState(currentSessionId = "task-session"),
                agentState = ChatAgentState(isAgentMode = true, agentSessionId = "agent-session"),
            ),
            onSend = { message, session ->
                sent = message.single() to session
                true
            },
        )
        controller.sendPendingSend(item.id)
        assertTrue(accessor.snapshot.sendQueue.isEmpty())
        // P0-7: Agent 模式必须发到 agentSessionId,不得串到任务会话
        assertEquals(item to "agent-session", sent)
    }

    @Test
    fun `sendPendingSend while streaming is blocked and message stays queued`() {
        var sent = false
        val item = PendingMessage("queued", sessionId = "s1")
        val (controller, accessor) = controller(
            ChatUiState(
                inputState = ChatInputState(sendQueue = listOf(item)),
                sessionState = ChatSessionState(currentSessionId = "s1"),
                streamState = ChatStreamState(isStreaming = true),
            ),
            onSend = { _, _ ->
                sent = true
                true
            },
        )
        controller.sendPendingSend(item.id)
        // P0-7: 流式中禁止"单独发送"(会 cancel 当前生成),消息保留在队列
        assertFalse("流式中单独发送不得触发发送", sent)
        assertEquals("流式中单独发送不得出队", 1, accessor.snapshot.sendQueue.size)
    }

    @Test
    fun `rejected send restores the same message with its attachments`() {
        val document = PendingDocument(name = "notes.txt", content = "notes", charCount = 5)
        val earlier = PendingMessage("first", sessionId = "s1")
        val item = PendingMessage("queued", sessionId = "s1", documents = listOf(document))
        val (controller, accessor) = controller(
            ChatUiState(
                inputState = ChatInputState(input = "Draft", sendQueue = listOf(earlier, item)),
                sessionState = ChatSessionState(currentSessionId = "s1"),
            ),
            onSend = { _, _ -> false },
        )

        controller.sendPendingSend(item.id)

        assertEquals(listOf(earlier, item), accessor.snapshot.sendQueue)
        assertEquals("Draft", accessor.snapshot.input)
    }

    @Test
    fun `editing with a draft preserves the complete composer and queued attachments`() = runBlocking {
        val quote = UIMessage(role = MessageRole.ASSISTANT, content = "source")
        val document = PendingDocument(name = "draft.txt", content = "draft", charCount = 5)
        val item = PendingMessage("queued", sessionId = "s1", images = listOf("queued image"))
        val (controller, accessor) = controller(
            ChatUiState(
                inputState = ChatInputState(
                    input = "Draft",
                    pendingImages = listOf("image"),
                    pendingDocuments = listOf(document),
                    replyingTo = quote,
                    replyQuoteOverride = "excerpt",
                    sendQueue = listOf(item),
                ),
                sessionState = ChatSessionState(currentSessionId = "s1"),
            ),
        )

        assertTrue(controller.editPendingSend(item.id, "Edited"))

        val edited = accessor.snapshot.sendQueue.single()
        assertEquals("Edited", edited.text)
        assertEquals(listOf("queued image"), edited.images)
        assertFalse(edited.autoSteer)
        assertEquals("Draft", accessor.snapshot.input)
        assertEquals(listOf("image"), accessor.snapshot.pendingImages)
        assertEquals(listOf(document), accessor.snapshot.pendingDocuments)
        assertEquals(quote, accessor.snapshot.replyingTo)
        assertEquals("excerpt", accessor.snapshot.replyQuoteOverride)
    }

    @Test
    fun `rejected storage leaves both the draft and queued message unchanged`() = runBlocking {
        val item = PendingMessage("queued", sessionId = "s1")
        val state = ChatUiState(
            inputState = ChatInputState(input = "Draft", pendingImages = listOf("image"), sendQueue = listOf(item)),
            sessionState = ChatSessionState(currentSessionId = "s1"),
        )
        val (controller, accessor) = controller(state, persistQueueChange = { false })

        assertFalse(controller.enqueuePendingSend())
        assertFalse(controller.editPendingSend(item.id, "Edited"))
        assertFalse(controller.removePendingSend(item.id))
        assertFalse(controller.clearPendingQueue("s1"))
        assertEquals(state, accessor.snapshot)
    }

    @Test
    fun `group claims the displayed drafts once in stored order and leaves input untouched`() {
        val first = PendingMessage("First", sessionId = "s1", autoSteer = false)
        val second = PendingMessage("Second", sessionId = "s1", autoSteer = false)
        val other = PendingMessage("Other", sessionId = "s2", autoSteer = false)
        val sent = mutableListOf<List<PendingMessage>>()
        val (controller, accessor) = controller(
            ChatUiState(
                inputState = ChatInputState(input = "Unconfirmed", sendQueue = listOf(second, other, first)),
                sessionState = ChatSessionState(currentSessionId = "s1"),
            ),
            onSend = { messages, _ -> sent.add(messages) },
        )

        controller.sendPendingGroup(listOf(first.id, other.id))
        assertTrue(sent.isEmpty())
        controller.sendPendingGroup(listOf(second.id, first.id))
        controller.sendPendingGroup(listOf(second.id, first.id))
        assertEquals(listOf(listOf(first, second)), sent)
        assertEquals(listOf(other), accessor.snapshot.sendQueue)
        assertEquals("Unconfirmed", accessor.snapshot.input)
    }

    @Test
    fun `confirmed split stores all bubbles and keeps attachments on the opening bubble`() = runBlocking {
        val quote = UIMessage(role = MessageRole.ASSISTANT, content = "Quoted")
        val document = PendingDocument("one.txt", "Document", 8)
        val (controller, accessor) = controller(
            ChatUiState(
                inputState = ChatInputState(
                    input = "First\n\nSecond",
                    pendingImages = listOf("one", "two"),
                    pendingDocuments = listOf(document),
                    replyingTo = quote,
                ),
                sessionState = ChatSessionState(currentSessionId = "s1"),
                streamState = ChatStreamState(isStreaming = true),
            ),
        )
        val preview = ChatDraftSplitPreview("s1", accessor.snapshot.currentComposerSnapshot(), listOf("First", "Second"))
        controller.updateInput("Changed")
        assertFalse(controller.enqueuePendingSend(preview))
        assertTrue(accessor.snapshot.sendQueue.isEmpty())
        controller.updateInput(preview.composer.input)
        assertTrue(controller.enqueuePendingSend(preview))
        val (first, second) = accessor.snapshot.sendQueue
        assertEquals(listOf("First", "Second"), accessor.snapshot.sendQueue.map(PendingMessage::text))
        assertEquals(listOf("one", "two"), first.images)
        assertEquals(listOf(document), first.documents)
        assertEquals(quote, first.replySource)
        assertTrue(second.images.isEmpty())
        assertTrue(second.documents.isEmpty())
        assertEquals(null, second.replySource)
        assertTrue(accessor.claimSteeringMessages("s1").isEmpty())
        assertEquals("", accessor.snapshot.input)
    }

    @Test
    fun `automatic claim respects the displayed conversation and restore generation`() {
        val current = PendingMessage("current", sessionId = "a")
        val old = PendingMessage("old", sessionId = "a", storageGeneration = ProcessWriteGate.generation - 1)
        val parked = PendingMessage("parked", sessionId = "a", autoSteer = false)
        val other = PendingMessage("other", sessionId = "b")
        val (_, accessor) = controller(
            ChatUiState(
                inputState = ChatInputState(sendQueue = listOf(current, old, parked, other)),
                sessionState = ChatSessionState(currentSessionId = "a"),
            ),
        )

        assertTrue(accessor.claimSteeringMessages("b").isEmpty())
        assertEquals(listOf(current), accessor.claimSteeringMessages("a"))
        assertTrue(accessor.claimSteeringMessages("a").isEmpty())
        accessor.restorePendingMessages(listOf(current, old))
        assertEquals(listOf(current, parked), accessor.snapshot.visiblePendingMessages())
    }
}
