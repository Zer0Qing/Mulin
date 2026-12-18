package io.zer0.muse.ui.markdown

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path

/**
 * 非单聊入口（群聊、中枢 Spaces）的卡片回传闸门。
 *
 * 单聊已按来源会话、卡片身份、数据版本与一次性事件号放行；群聊与 Spaces
 * 原本直接把 `window.muse.send` 的回传拼成消息发出去，绕过了同一套校验。
 * 这里锁住共享放行函数的行为，以及两处调用确实接在真正发送之前。
 */
class CardAnswerDeliveryTest {

    private fun origin(eventId: Long = 1L, session: String = "g1") =
        CardAnswerOrigin("msg-1", cardRevision = 3L, sourceSessionId = session, eventId = eventId)

    @Test
    fun `delivered once and the same event number is rejected afterwards`() {
        val gate = CardAnswerGate()
        val first = admitCardAnswerDelivery(gate, origin(), "msg-1", liveRevision = 3L, sessionId = "g1")
        assertEquals(CardAnswerVerdict.Deliver, first)

        val again = admitCardAnswerDelivery(gate, origin(), "msg-1", liveRevision = 3L, sessionId = "g1")
        assertEquals(CardAnswerVerdict.Reject(CardAnswerReject.DUPLICATE_EVENT), again)
    }

    @Test
    fun `read only and disabled hosts never deliver and do not consume the event`() {
        val gate = CardAnswerGate()
        assertEquals(
            CardAnswerVerdict.Reject(CardAnswerReject.READ_ONLY),
            admitCardAnswerDelivery(gate, origin(), "msg-1", 3L, "g1", readOnly = true),
        )
        assertEquals(
            CardAnswerVerdict.Reject(CardAnswerReject.DISABLED),
            admitCardAnswerDelivery(gate, origin(), "msg-1", 3L, "g1", disabled = true),
        )
        // 之前两次拒绝都没有记下事件号：恢复可交互后同一次点击仍能放行。
        assertEquals(
            CardAnswerVerdict.Deliver,
            admitCardAnswerDelivery(gate, origin(), "msg-1", 3L, "g1"),
        )
    }

    @Test
    fun `another session card version or blank card id is refused`() {
        val gate = CardAnswerGate()
        assertEquals(
            CardAnswerVerdict.ReturnToOrigin("g1"),
            admitCardAnswerDelivery(gate, origin(), "msg-1", 3L, sessionId = "g2"),
        )
        assertEquals(
            CardAnswerVerdict.Reject(CardAnswerReject.CARD_CHANGED),
            admitCardAnswerDelivery(gate, origin(), "msg-other", 3L, "g1"),
        )
        assertEquals(
            CardAnswerVerdict.Reject(CardAnswerReject.VERSION_CHANGED),
            admitCardAnswerDelivery(gate, origin(), "msg-1", 4L, "g1"),
        )
        assertEquals(
            CardAnswerVerdict.Reject(CardAnswerReject.SOURCE_INVALID),
            admitCardAnswerDelivery(gate, origin(), null, 3L, "g1"),
        )
        val invalid = CardAnswerVerdict.Reject(CardAnswerReject.SOURCE_INVALID)
        assertEquals(invalid, admitCardAnswerDelivery(gate, origin(), "msg-1", 3L, null))
        assertEquals(invalid, admitCardAnswerDelivery(gate, origin().copy(sourceSessionId = null), "msg-1", 3L, "g1"))
        assertEquals(CardAnswerVerdict.Deliver, admitCardAnswerDelivery(gate, origin(), "msg-1", 3L, "g1"))
    }

    @Test
    fun `group chat sends card answers through the gate before sending`() {
        val source = readApp("ui/groupchat/GroupChatViewModel.kt")
        val body = source.substringAfter("internal fun sendCardAnswer(")
            .substringBefore("internal fun composerSpeechRecipient(")
        assertTrue("群聊回传必须先过共享闸门", body.contains("admitCardAnswerDelivery("))
        assertTrue("多选态视为只读", body.contains("readOnly = state.selectedMessageIds.isNotEmpty()"))
        assertTrue("恢复中、读附件或已切群聊视为禁用", body.contains("disabled = ProcessWriteGate.restoring"))
        assertTrue(
            "闸门通过后才真正发消息",
            body.indexOf("admitCardAnswerDelivery(") < body.indexOf("return sendCardMessage(chatId, body)"),
        )

        val screen = readApp("ui/groupchat/GroupChatDetailScreen.kt")
        assertTrue(
            "群聊页面必须把所属群聊注入卡片来源会话",
            screen.contains("LocalCardSourceSession provides chatId"),
        )
        assertTrue(
            "群聊卡片 Send 必须走带闸门的 sendCardAnswer",
            screen.contains("viewModel.sendCardAnswer(chatId, action)"),
        )
        assertFalse(
            "不得绕过闸门直接调用 sendCardMessage",
            screen.contains("viewModel.sendCardMessage("),
        )
    }

    @Test
    fun `spaces card answers are gated before saving state or submitting`() {
        val source = readApp("ui/agentbot/AgentBotViewModel.kt")
        val body = source.substringAfter("fun handleSpaceCardAction(")
            .substringBefore("fun startTeachRecording(")
        val gateAt = body.indexOf("admitCardAnswerDelivery(")
        assertTrue("Spaces 回传必须先过共享闸门", gateAt >= 0)
        assertTrue(
            "闸门必须先于状态落盘与提交",
            gateAt < body.indexOf("saveCardState(") && gateAt < body.indexOf("submit(body"),
        )
        assertTrue("上下文切换与恢复中视为禁用", body.contains("disabled = restartingContext || ProcessWriteGate.restoring"))
        assertTrue("没有冻结来源时不放行", body.contains("val origin = action.origin ?: return"))

        val screen = readApp("ui/agentbot/AgentBotScreen.kt")
        assertTrue(
            "Spaces 边栏与工作台必须注入当前中枢会话",
            Regex("LocalCardSourceSession provides boundSessionId").findAll(screen).count() >= 2,
        )
    }

    private fun readApp(relative: String): String {
        val candidates = listOf(
            Path.of("src/main/java/io/zer0/muse/$relative"),
            Path.of("app/src/main/java/io/zer0/muse/$relative"),
        )
        val path = candidates.firstOrNull(Files::exists)
            ?: error("Unable to locate $relative from ${System.getProperty("user.dir")}")
        return Files.newBufferedReader(path).use { it.readText() }
    }
}
