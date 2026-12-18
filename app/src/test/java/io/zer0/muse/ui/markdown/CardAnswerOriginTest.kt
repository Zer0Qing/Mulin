package io.zer0.muse.ui.markdown

import io.zer0.muse.tools.ShowCardTool
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 卡片回答来源的冻结与放行（H54）。
 *
 * 点击时冻结卡片身份、数据版本、来源会话与一次性事件号：同名的另一张卡、
 * 已经换了版本的原卡、已经切走的会话都不能被旧操作修改。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class CardAnswerOriginTest {

    private fun idle() = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

    @Test
    fun `event number is admitted once and duplicates are rejected`() {
        val gate = CardAnswerGate()
        val origin = CardAnswerOrigin("msg-1", cardRevision = 3L, sourceSessionId = "s1", eventId = 7L)
        val target = CardAnswerTarget(cardId = "msg-1", cardRevision = 3L, sessionId = "s1")

        assertEquals(CardAnswerVerdict.Deliver, gate.admit(origin, target))
        assertEquals(
            CardAnswerVerdict.Reject(CardAnswerReject.DUPLICATE_EVENT),
            gate.admit(origin, target),
        )
    }

    @Test
    fun `switching session sends the old answer back to its own session`() {
        val gate = CardAnswerGate()
        val origin = CardAnswerOrigin("msg-1", cardRevision = 3L, sourceSessionId = "s1", eventId = 1L)

        val verdict = gate.admit(origin, CardAnswerTarget("msg-1", 3L, sessionId = "s2"))

        assertEquals(CardAnswerVerdict.ReturnToOrigin("s1"), verdict)
    }

    @Test
    fun `a same-titled card with another identity or version is not modified`() {
        val gate = CardAnswerGate()
        val origin = CardAnswerOrigin("msg-old", cardRevision = 3L, sourceSessionId = "s1", eventId = 2L)

        assertEquals(
            CardAnswerVerdict.Reject(CardAnswerReject.CARD_CHANGED),
            gate.admit(origin, CardAnswerTarget("msg-new", 3L, sessionId = "s1")),
        )
        assertEquals(
            CardAnswerVerdict.Reject(CardAnswerReject.VERSION_CHANGED),
            gate.admit(origin, CardAnswerTarget("msg-old", 4L, sessionId = "s1")),
        )
    }

    @Test
    fun `click freezes card identity revision and source session at the bridge`() {
        val actions = mutableListOf<CardAction>()
        var revision = 3L
        val bridge = MuseCardBridge(
            onAction = { actions += it },
            cardId = "msg-1",
            sourceSessionId = "s1",
            readCardRevision = { revision },
        )

        bridge.send("加一")
        idle()
        revision = 9L // 点击并派发后数据又变了，冻结的仍是点击那一刻的版本

        val send = actions.single() as CardAction.Send
        val event = checkNotNull(send.origin).eventId
        assertTrue(event > 0L)
        assertEquals(CardAnswerOrigin("msg-1", 3L, "s1", event), send.origin)
        bridge.send("again")
        idle()
        val second = checkNotNull((actions.last() as CardAction.Send).origin)
        assertTrue(second.eventId > event)
        assertEquals(9L, second.cardRevision)
        assertEquals("加一", send.text)
    }

    @Test
    fun `a revision that changed before delivery blocks the frozen answer`() {
        val actions = mutableListOf<CardAction>()
        var revision = 3L
        val bridge = MuseCardBridge(
            onAction = { actions += it },
            cardId = "msg-1",
            sourceSessionId = "s1",
            readCardRevision = { revision },
        )

        bridge.send("改一下")
        revision = 4L // 点击之后、派发之前数据已经换版
        idle()

        assertTrue("旧版本的回答不能落到新版本上：$actions", actions.isEmpty())
    }

    @Test
    fun `double click within the window only submits once`() {
        val actions = mutableListOf<CardAction>()
        var now = 1_000L
        val bridge = MuseCardBridge(
            onAction = { actions += it },
            cardId = "msg-1",
            sourceSessionId = "s1",
            readCardRevision = { 1L },
            clock = { now },
        )

        bridge.sendWithData("下一步", """{"n":2}""")
        now += 120L
        bridge.sendWithData("下一步", """{"n":2}""")
        idle()
        assertEquals(1, actions.size)

        now += 2_000L
        bridge.sendWithData("下一步", """{"n":2}""")
        idle()
        assertEquals(2, actions.size)
        assertEquals(2L, (actions.last() as CardAction.Send).origin?.eventId)
    }

    @Test
    fun `a closed card page cancels its pending answer`() {
        val actions = mutableListOf<CardAction>()
        var alive = true
        val bridge = MuseCardBridge(
            onAction = { actions += it },
            cardId = "msg-old",
            sourceSessionId = "s1",
            readCardRevision = { 1L },
            isOriginActive = { alive },
        )

        bridge.send("点一下")
        alive = false // 卡片被关闭或切助手，页面已不在
        idle()

        assertTrue("已关闭页面的挂起回答不能落到新卡/新会话：$actions", actions.isEmpty())
    }

    @Test
    fun `card version changes when the rendered content changes`() {
        val first = ShowCardTool.cardVersion("计数器", "<div>count 0</div>", """{"count":0}""")
        val same = ShowCardTool.cardVersion("计数器", "<div>count 0</div>", """{"count":0}""")
        val next = ShowCardTool.cardVersion("计数器", "<div>count 1</div>", """{"count":1}""")

        assertEquals(first, same)
        assertTrue(first != next)
        val receipt = ShowCardTool.execute(
            mapOf("title" to "计数器", "code" to "<div>count 0</div>", "data" to """{"count":0}"""),
            messageId = "msg-42",
        )
        assertTrue(receipt.contains("Card version $first"))
    }
}
