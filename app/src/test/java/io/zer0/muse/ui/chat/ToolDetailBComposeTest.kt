package io.zer0.muse.ui.chat

import android.app.Application
import android.content.ClipboardManager
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import io.zer0.muse.R
import io.zer0.muse.tools.ToolDataPrivacy
import io.zer0.muse.ui.theme.MuseMotion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class, qualifiers = "en-rUS-w411dp-h891dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ToolDetailBComposeTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val clipboard get() = requireNotNull(compose.activity.getSystemService(ClipboardManager::class.java))

    private fun label(id: Int, vararg args: Any): String = compose.activity.getString(id, *args)

    private fun clipboardText(): String = clipboard.primaryClip?.getItemAt(0)?.text?.toString().orEmpty()

    private fun renderCard(
        toolName: String = "read_file",
        arguments: String = "{}",
        result: String = "",
        isSuccess: Boolean = true,
    ) {
        compose.setContent {
            MaterialTheme {
                MuseMotion.Provide {
                    ToolCallCard(
                        toolName = toolName,
                        arguments = arguments,
                        result = result,
                        isSuccess = isSuccess,
                    )
                }
            }
        }
    }

    @Test
    fun chunkingOneMegabyteIsLosslessBoundedAndSurrogateSafe() {
        val line = "工具结果 " + "x".repeat(113) + "😀e\u0301\n"
        val builder = StringBuilder(1_100_000)
        while (builder.length < 1_000_000) builder.append(line)
        val text = builder.toString()
        val chunks = ToolDetailChunks.chunk(text)
        assertEquals(text, chunks.joinToString(""))
        assertTrue(chunks.size > 1)
        assertTrue(chunks.all { it.length <= ToolDetailChunks.MAX_CHARS_PER_CHUNK })
        assertTrue(chunks.all { it.count { c -> c == '\n' } <= ToolDetailChunks.MAX_LINES_PER_CHUNK })
        assertFalse(chunks.any { hasLoneSurrogate(it) })

        // 1MB 单行也按字符预算切块，且不能拆开末尾代理对。
        val singleLine = "a".repeat(999_999) + "😀"
        val singleChunks = ToolDetailChunks.chunk(singleLine)
        assertEquals(singleLine, singleChunks.joinToString(""))
        assertTrue(singleChunks.size >= 250)
        assertTrue(singleChunks.all { it.length <= ToolDetailChunks.MAX_CHARS_PER_CHUNK })
        assertFalse(singleChunks.any { hasLoneSurrogate(it) })
    }

    @Test
    fun chunkAppliesLineBudgetToShortFinalWindow() {
        val text = (0 until 100).joinToString("\n") { "line$it" }
        assertTrue(text.length < ToolDetailChunks.MAX_CHARS_PER_CHUNK)
        val chunks = ToolDetailChunks.chunk(text)
        assertEquals(text, chunks.joinToString(""))
        assertEquals(3, chunks.size)
        assertTrue(chunks.all { it.count { c -> c == '\n' } <= ToolDetailChunks.MAX_LINES_PER_CHUNK })
    }

    @Test
    fun previewAndChunksNeverSplitCharactersAcrossBoundaries() {
        val limit = ToolDetailChunks.PREVIEW_CHARS
        val preview = ToolDetailChunks.preview("a".repeat(limit - 1) + "😀" + "tail")
        assertEquals("a".repeat(limit - 1) + "…", preview)
        assertFalse(hasLoneSurrogate(preview))

        val pairBoundary = "a".repeat(3999) + "😀" + "rest"
        val pairChunks = ToolDetailChunks.chunk(pairBoundary)
        assertEquals(3999, pairChunks[0].length)
        assertTrue(pairChunks[1].startsWith("😀"))
        assertEquals(pairBoundary, pairChunks.joinToString(""))

        val combiningBoundary = "a".repeat(3999) + "e\u0301" + "tail"
        val combiningChunks = ToolDetailChunks.chunk(combiningBoundary)
        assertEquals(3999, combiningChunks[0].length)
        assertTrue(combiningChunks[1].startsWith("e\u0301"))
        assertEquals(combiningBoundary, combiningChunks.joinToString(""))

        val zwjBoundary = "a".repeat(3997) + "\uD83D\uDC68\u200D\uD83D\uDC69" + "tail"
        val zwjChunks = ToolDetailChunks.chunk(zwjBoundary)
        assertEquals(3997, zwjChunks[0].length)
        assertTrue(zwjChunks[1].startsWith("\uD83D\uDC68\u200D\uD83D\uDC69"))
        assertEquals(zwjBoundary, zwjChunks.joinToString(""))

        val crlfBoundary = "a".repeat(3999) + "\r\nrest"
        val crlfChunks = ToolDetailChunks.chunk(crlfBoundary)
        assertEquals(3999, crlfChunks[0].length)
        assertEquals(crlfBoundary, crlfChunks.joinToString(""))

        val flagBoundary = "a".repeat(3998) + "\uD83C\uDDE8\uD83C\uDDF3" + "tail"
        val flagChunks = ToolDetailChunks.chunk(flagBoundary)
        assertEquals(3998, flagChunks[0].length)
        assertTrue(flagChunks[1].startsWith("\uD83C\uDDE8\uD83C\uDDF3"))
        assertEquals(flagBoundary, flagChunks.joinToString(""))

        val allChunks = pairChunks + combiningChunks + zwjChunks + crlfChunks + flagChunks
        assertFalse(allChunks.any { hasLoneSurrogate(it) })
    }

    @Test
    fun headerExposesButtonStateAndHeadingSemantics() {
        renderCard(toolName = "read_file", arguments = """{"path":"/data/a.txt"}""", result = "short result", isSuccess = true)
        val collapsed = label(
            R.string.chat_tool_detail_state,
            label(R.string.ux91_traceui_succeeded),
            label(R.string.ux91_traceui_collapsed),
        )
        val expanded = label(
            R.string.chat_tool_detail_state,
            label(R.string.ux91_traceui_succeeded),
            label(R.string.ux91_traceui_expanded),
        )
        compose.onNodeWithTag(ToolDetailTags.HEADER)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, collapsed))
            .performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(ToolDetailTags.HEADER)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, expanded))
        compose.onNodeWithText("short result").assertExists()
    }

    @Test
    fun headerAnnouncesRunningAndFailureStates() {
        var isSuccess by mutableStateOf(false)
        var result by mutableStateOf("")
        compose.setContent {
            MaterialTheme {
                MuseMotion.WithAnimatorScale(0f) {
                    ToolCallCard(
                        toolName = "read_file",
                        arguments = "{}",
                        result = result,
                        isSuccess = isSuccess,
                    )
                }
            }
        }
        val running = label(
            R.string.chat_tool_detail_state,
            label(R.string.ux91_traceui_running),
            label(R.string.ux91_traceui_collapsed),
        )
        compose.onNodeWithTag(ToolDetailTags.HEADER)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, running))
        compose.runOnIdle { result = "failed output" }
        val failed = label(
            R.string.chat_tool_detail_state,
            label(R.string.ux91_traceui_failed),
            label(R.string.ux91_traceui_collapsed),
        )
        compose.onNodeWithTag(ToolDetailTags.HEADER)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, failed))
    }

    @Test
    fun longResultExpandsIntoBoundedLazyChunks() {
        val longResult = buildString {
            var i = 0
            while (length < 1_000_000) {
                append("line ").append(i++).append(": ").append("x".repeat(64)).append('\n')
            }
        }
        val totalChunks = ToolDetailChunks.chunk(longResult).size
        assertTrue(totalChunks > 100)
        renderCard(toolName = "read_file", arguments = """{"path":"/data/a.txt"}""", result = longResult, isSuccess = true)
        compose.onNodeWithTag(ToolDetailTags.HEADER).performClick()
        val preview = ToolDetailChunks.preview(longResult)
        compose.onNodeWithText(preview).assertExists()
        compose.onAllNodesWithTag(ToolDetailTags.CHUNK).assertCountEquals(0)
        compose.onNodeWithText(label(R.string.chat_tool_result_expand, longResult.length)).performClick()
        compose.waitForIdle()
        val composedChunks = compose.onAllNodesWithTag(ToolDetailTags.CHUNK).fetchSemanticsNodes().size
        assertTrue("expected a small window of chunks, got $composedChunks", composedChunks in 1..8)
        assertTrue(composedChunks < totalChunks)
        compose.onNodeWithText(label(R.string.chat_tool_result_collapse)).assertExists()
    }

    @Test
    fun overlongArgumentsOpenRedactedDetailAndCopy() {
        val secret = "sk-live-secret-1234567890"
        val blob = "b".repeat(200)
        val arguments = """{"query":"weather","access_token":"$secret","blob":"$blob"}"""
        val safeArgs = ToolDataPrivacy.redactText(ToolDataPrivacy.safeArgumentsForPersistence("read_file", arguments))
        assertTrue(safeArgs.contains("[REDACTED]"))
        assertFalse(safeArgs.contains(secret))

        renderCard(toolName = "read_file", arguments = arguments, result = "done", isSuccess = true)
        compose.onNodeWithTag(ToolDetailTags.HEADER).performClick()
        compose.onNodeWithTag(ToolDetailTags.DETAIL_ENTRY).performClick()
        compose.waitForIdle()

        compose.onNodeWithTag(ToolDetailTags.SHEET_TITLE)
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        // 面板展示的完整脱敏原文与分块规则一致；敏感值不出现。
        assertEquals(safeArgs, ToolDetailChunks.chunk(safeArgs).joinToString(""))
        assertTrue(safeArgs.length < ToolDetailChunks.MAX_CHARS_PER_CHUNK)
        compose.onNodeWithText(safeArgs).assertExists()
        compose.onNodeWithText(secret, substring = true).assertDoesNotExist()
        compose.onNodeWithText("[REDACTED]", substring = true).assertExists()

        compose.onNodeWithTag(ToolDetailTags.COPY_ARGS).performClick()
        compose.waitUntil(timeoutMillis = 5_000) { clipboardText() == safeArgs }
        assertEquals(safeArgs, clipboardText())

        compose.onNodeWithTag(ToolDetailTags.COPY_RESULT).performClick()
        compose.waitUntil(timeoutMillis = 5_000) { clipboardText() == "done" }
        assertEquals("done", clipboardText())
    }

    @Test
    fun shortResultKeepsInlineBehaviourAndDisclosuresAnnounceState() {
        renderCard(toolName = "read_file", arguments = """{"path":"/data/a.txt"}""", result = "short ok", isSuccess = true)
        compose.onAllNodesWithTag(ToolDetailTags.DETAIL_ENTRY).assertCountEquals(0)
        compose.onNodeWithTag(ToolDetailTags.HEADER).performClick()
        compose.onNodeWithText("short ok").assertExists()
        compose.onAllNodesWithTag(ToolDetailTags.DETAIL_ENTRY).assertCountEquals(0)
        compose.onAllNodesWithTag(ToolDetailTags.CHUNK).assertCountEquals(0)
        val paramsToggle = compose.onNode(
            hasText(label(R.string.chat_tool_params)) and hasClickAction(),
        )
        paramsToggle
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, label(R.string.ux91_traceui_collapsed)))
            .performClick()
        compose.onNodeWithText("path").assertExists()
        compose.onNode(
            hasText(label(R.string.chat_tool_params)) and hasClickAction(),
        ).assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, label(R.string.ux91_traceui_expanded)))
    }

    private fun hasLoneSurrogate(text: String): Boolean {
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (c.isHighSurrogate()) {
                if (i + 1 >= text.length || !text[i + 1].isLowSurrogate()) return true
                i += 2
            } else if (c.isLowSurrogate()) {
                return true
            } else {
                i++
            }
        }
        return false
    }
}
