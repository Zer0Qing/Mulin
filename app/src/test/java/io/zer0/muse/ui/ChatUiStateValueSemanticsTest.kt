package io.zer0.muse.ui

import io.zer0.muse.ui.chat.ChatStreamState
import io.zer0.muse.ui.chat.ChatToolsState
import io.zer0.muse.ui.chat.ChatUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * BLK-8 结论的代码锚点。

 * 评估结论是「不改 `ChatUiState` 的值语义」。这个结论建立在两个事实上：

 *  1. `ChatUiState` 不是 `data class`（没有 `equals`）；
 *  2. 五个嵌套状态类**是** `data class`（有 `equals`）。

 * 两条一起意味着：一旦给顶层加 `equals`，`StateFlow` 的去重会走完整深比较 ——
 * 消息列表逐元素比，而 80 处 `_state.update` 每次都会触发。原来靠引用不等直接
 * 发射是 O(1)，改完变成 O(n)。**收益为负。**

 * 这个类钉住前提。如果哪天有人把 `ChatUiState` 改成 `data class`，或者把某个
 * 嵌套类改成普通 class，测试会失败并指向这段说明 —— 那时需要重新评估，
 * 而不是让一份过时的结论静静躺在计划里。
 */
class ChatUiStateValueSemanticsTest {

    private val source: String by lazy {
        File("src/main/java/io/zer0/muse/ui/chat/ChatViewModel.kt").readText()
    }

    @Test
    fun `ChatUiState stays a plain class`() {
        assertFalse(
            "ChatUiState 一旦变成 data class，BLK-8 的结论就失效了：" +
                "StateFlow 去重会走深比较，80 处 update 每次多一次 O(n) 开销。" +
                "若确实要改，先重新评估并更新 §16.85。",
            source.contains("data class ChatUiState("),
        )
        assertTrue(
            "ChatUiState 必须存在",
            source.contains("class ChatUiState("),
        )
    }

    @Test
    fun `nested state classes stay data classes`() {
        // 它们是深比较代价的来源。改成普通 class 会消除这个代价，
        // 但也意味着嵌套层的值变更不再能触发重组 —— 那是另一个方向的问题。
        listOf(
            "ChatStreamState",
            "ChatToolsState",
            "ChatInputState",
            "ChatSessionState",
            "ChatAgentState",
        ).forEach { name ->
            assertTrue(
                name + " 应当保持 data class；若被改掉，请重新评估 BLK-8 的代价分析",
                source.contains("data class " + name + "("),
            )
        }
    }

    @Test
    fun `copy forwards every constructor field and retains nested state`() {
        val declaration = source.substringAfter("class ChatUiState(", missingDelimiterValue = "")
        val constructor = declaration.lineSequence().takeWhile { it != ") {" }.joinToString("\n")
        val fields = Regex("(?m)^    val (\\w+): [^\\r\\n]+ = ")
            .findAll(constructor).map { it.groupValues[1] }.toSet()
        val copied = declaration.substringAfter("return ChatUiState(", missingDelimiterValue = "")
            .substringBefore("fun equalsExcludingInput")
        val forwarded = Regex("(?m)^            (\\w+) = ")
            .findAll(copied).map { it.groupValues[1] }.toSet()
        assertTrue(fields.isNotEmpty())
        assertEquals(fields, forwarded)

        val stream = ChatStreamState(reasoningStartedAtMs = 12L, reasoningDurationMs = 4L)
        val tools = ChatToolsState(isCompressing = true)
        val copy = ChatUiState(streamState = stream, toolsState = tools).copy(isDrawerOpen = true)
        assertTrue(copy.isDrawerOpen)
        assertSame(stream, copy.streamState)
        assertSame(tools, copy.toolsState)
    }
}
