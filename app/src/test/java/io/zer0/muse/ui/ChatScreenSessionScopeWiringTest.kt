package io.zer0.muse.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path

/**
 * Guard the UI-only pending-tool recovery callbacks from regressing to task-session scope.
 */
class ChatScreenSessionScopeWiringTest {

    @Test
    fun `pending tool recovery uses the displayed mode-aware session`() {
        val path = locateChatScreenSource()
        val source = path.toFile().readText()

        assertFalse(source.contains("ChatToolRecoveryPanel("))
        assertTrue(source.contains("remember(messages, preferences) { restartRecoveryTarget(messages, preferences) }"))
        assertTrue(source.contains("restartRecoveryNote(state, it, it.reply, recoverySpace)"))
        assertTrue(source.contains("message.id == recoveryNoteOwner || isRenderableChatWindowMessage("))
        assertFalse(
            source.contains("SessionTodoBar(sessionId = state.currentSessionId ?: \"\")"),
        )
        assertTrue(
            Regex(
                """SessionTodoBar\(\s*sessionId = effectiveChatSessionId\(state\)\.orEmpty\(\),\s*showSettled = preferences\.showProcess,\s*\)""",
            ).containsMatchIn(source),
        )
        assertFalse(source.contains("LaunchedEffect(state.currentSessionId)"))
        assertFalse(source.contains("LaunchedEffect(state.hasDraft, state.currentSessionId)"))
        assertFalse(source.contains("LaunchedEffect(state.targetMessageId, state.currentSessionId)"))
        assertTrue(source.contains("LaunchedEffect(effectiveChatSessionId(state))"))
        // v2.6.7: 草稿恢复到不弹 toast、不显示标签 —— 用户要求“不要任何提示，把输入框持久化就行”。
        // 原来这里断言存在 LaunchedEffect(state.hasDraft, effectiveChatSessionId(state))，
        // 那条 toast 已按要求删除，断言随之反转为“不该出现”。
        assertFalse(
            source.contains("LaunchedEffect(state.hasDraft, effectiveChatSessionId(state))"),
        )
        assertTrue(source.contains("val effectiveSessionId = effectiveChatSessionId(state)"))
        assertTrue(source.contains("LaunchedEffect(state.targetMessageId, state.searchHighlightQuery, effectiveSessionId, locationResumed)"))
        assertFalse(source.contains("trackedSessionId = state.currentSessionId"))
        assertFalse(source.contains("val sessionId = state.currentSessionId"))
    }

    @Test
    fun `ordinary continuation affordance and click use the same reply projection`() {
        val source = locateChatScreenSource().toFile().readText()
        assertTrue(source.contains("latestActionableAssistantReply(messages, preferences)?.id"))
        assertTrue(source.contains("canContinue = message.id == latestReplyId"))
        val callback = source.substringAfter("onContinue = effectiveSessionId?.takeIf")
            .substringBefore("selectionMode = state.selectionMode")
        assertTrue(callback.contains("msg.id == latestReplyId"))
        assertTrue(callback.contains("viewModel.continueGeneration(sessionId, msg.id)"))
    }

    private fun locateChatScreenSource(): Path {
        val candidates =
            listOf(
                Path.of("src/main/java/io/zer0/muse/ui/chat/ChatScreen.kt"),
                Path.of("app/src/main/java/io/zer0/muse/ui/chat/ChatScreen.kt"),
            )
        return candidates.firstOrNull(Files::exists)
            ?: error("Unable to locate ChatScreen.kt from ${System.getProperty("user.dir")}")
    }
}
