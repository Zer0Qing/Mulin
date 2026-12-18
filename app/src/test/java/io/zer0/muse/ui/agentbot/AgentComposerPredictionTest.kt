package io.zer0.muse.ui.agentbot

import io.zer0.muse.data.agentbot.AgentBotUiState
import io.zer0.muse.ui.chat.ChatInputDraft
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentComposerPredictionTest {
    @Test
    fun `a turn can call the model once and take the result once`() {
        val state = AgentComposerPredictionState()
        val turn = context()
        state.update(turn, blocked = false)
        assertTrue(state.claim(turn))
        state.update(turn.copy(), blocked = false)
        assertFalse(state.claim(turn))
        val prediction = checkNotNull(state.publish(turn, "也比较一下离线能力"))
        assertEquals("也比较一下离线能力", state.take(turn, prediction))
        state.update(turn, blocked = false)
        assertNull(state.take(turn, prediction))
        assertNull(state.prediction)
    }

    @Test
    fun `dismissed turn rejects a late response after the user clears input`() {
        val state = AgentComposerPredictionState()
        val turn = context()
        state.update(turn, blocked = false)
        assertTrue(state.claim(turn))
        state.update(turn, blocked = true)
        state.update(turn, blocked = false)
        assertNull(state.publish(turn, "Any offline limits?"))
        assertFalse(state.claim(turn))

        val next = context(replyId = "reply2")
        state.update(next, blocked = false)
        assertTrue(state.claim(next))
    }

    @Test
    fun `changing a message or changing the session invalidates a prediction`() {
        val state = AgentComposerPredictionState()
        val first = context()
        state.update(first, blocked = false)
        assertTrue(state.claim(first))
        val prediction = checkNotNull(state.publish(first, "And offline?"))
        val edited = first.copy(lines = first.lines.dropLast(1) + first.lines.last().copy(text = "New reply"))
        state.update(edited, blocked = false)
        assertNull(state.prediction)
        assertNull(state.take(edited, prediction))
        assertFalse(state.claim(edited))

        val second = context(session = "other-session", scope = 2)
        state.update(second, blocked = false)
        assertTrue(state.claim(second))
        assertNull(state.publish(first, "Late result"))
        assertNull(state.take(second, prediction))
    }

    @Test
    fun `result parsing accepts one editable suggestion and rejects structured or command content`() {
        assertEquals("Parle aussi du mode hors ligne", AgentComposerPredictionContent.parse("""{"suggestion":"Parle aussi du mode hors ligne"}"""))
        assertEquals("离线时有哪些限制？", AgentComposerPredictionContent.parse("""{"suggestion":"离线时有哪些限制？"}"""))
        assertEquals("也比较一下离线能力", AgentComposerPredictionContent.parse("""{"suggestion":"也比较一下离线能力"}"""))
        listOf(
            """{"suggestion":""}""",
            """{"suggestion":["first","second"]}""",
            """{"suggestion":"First. Second?"}""",
            """{"suggestion":"了解离线限制。再比较价格"}""",
            """{"suggestion":"First\nSecond"}""",
            """{"suggestion":"/表单示例"}""",
            """{"suggestion":"@Teammate review it"}""",
            """{"suggestion":"Approve"}""",
            """{"suggestion":"暂停任务"}""",
            """{"suggestion":"adb devices"}""",
            """{"suggestion":"Contact hello@example.com"}""",
            """{"suggestion":"example.com","extra":"second value"}""",
        ).forEach { assertNull(it, AgentComposerPredictionContent.parse(it)) }
    }

    @Test
    fun `adopted draft remains advisory across edits and reload until explicitly cleared`() {
        val ui = AgentBotUiState()
        ui.setComposerText("Any offline limits?", fromPrediction = true)
        ui.setComposerText("Any offline limits on Android?")
        assertTrue(ui.composer.value.fromPrediction)
        val draft = ChatInputDraft(text = ui.composer.value.text, fromAgentPrediction = ui.composer.value.fromPrediction)
        assertEquals(draft, ChatInputDraft.decode(draft.encode()))
        assertEquals("handwritten", ChatInputDraft(text = "handwritten").encode())
        assertFalse(ChatInputDraft.decode("old draft").fromAgentPrediction)

        ui.setComposerText("")
        ui.setComposerText("My next question")
        assertFalse(ui.composer.value.fromPrediction)
    }

    private fun context(session: String = "session", scope: Long = 1, replyId: String = "reply") =
        AgentComposerPredictionContext(
            AgentComposerPredictionTurn("bot", session, scope, 0, replyId),
            listOf(
                AgentComposerPredictionLine("question", user = true, text = "Compare Android app features"),
                AgentComposerPredictionLine(replyId, user = false, text = "Comparison ready"),
            ),
        )
}
