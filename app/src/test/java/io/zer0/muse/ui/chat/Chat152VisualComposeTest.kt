package io.zer0.muse.ui.chat

import android.app.Application
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Surface
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.ToolCallInfo
import io.zer0.ai.core.ToolProcessEvidence
import io.zer0.ai.core.UIMessage
import io.zer0.muse.data.ChatPreferences
import io.zer0.muse.ui.common.chat.ReplyProcessTags
import io.zer0.muse.ui.theme.MuseTheme
import java.io.File
import org.junit.Assert.assertEquals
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
class Chat152VisualComposeTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val owner = UIMessage(role = MessageRole.ASSISTANT, content = "", reasoning = "Synthetic reasoning.")
    private val receipts = listOf(
        receipt("discover-1", "find_tools", true),
        receipt("discover-2", "find_tools", true),
        receipt("lookup", "web_search", true),
        receipt("read-failed", "read_file", false),
    )

    private fun receipt(id: String, tool: String, succeeded: Boolean) = UIMessage(
        role = MessageRole.ASSISTANT,
        content = "",
        parentMessageId = owner.id.toString(),
        toolCallInfo = ToolCallInfo(
            toolName = tool,
            arguments = """{"query":"synthetic fixture"}""",
            result = if (succeeded) "Synthetic result." else "Synthetic read failure.",
            isSuccess = succeeded,
            processEvidence = ToolProcessEvidence(
                id, "synthetic-generation", if (succeeded) "SUCCEEDED" else "FAILED", 1_000L, 1_500L,
            ),
        ),
    )

    @Test
    fun processOnlyAndVisibleProgressUseTheSameReachableDisclosure() {
        val expanded = mutableStateOf(false)
        val reply = mutableStateOf(owner)
        val dark = mutableStateOf(false)
        compose.setContent {
            MuseTheme(darkTheme = dark.value) {
                Surface(Modifier.fillMaxSize()) {
                    LazyColumn(Modifier.fillMaxSize()) {
                        item(key = owner.id.toString()) {
                            MessageBubble(
                                msg = reply.value,
                                isStreaming = false,
                                isLastAssistant = true,
                                isTranslating = false,
                                onEdit = null,
                                onQuote = {},
                                onRegenerate = null,
                                onTranslate = {},
                                showTimestamp = false,
                                chatPrefs = ChatPreferences(showReasoning = true),
                                showToolCallDetails = true,
                                replyTrace = ChatReplyTrace(receipts, false, false, null, "synthetic-generation"),
                                isReasoningExpanded = expanded.value,
                                onToggleReasoningExpanded = { expanded.value = !expanded.value },
                            )
                        }
                    }
                }
            }
        }

        val header = compose.onNodeWithTag(ReplyProcessTags.HEADER)
        val timeline = compose.onNodeWithTag(ReplyProcessTags.TIMELINE)
        val progress = compose.onNodeWithText("First verified finding.")
        val initialTop = header.assertIsDisplayed().fetchSemanticsNode().boundsInRoot.top
        progress.assertDoesNotExist()
        timeline.assertDoesNotExist()
        frame("01-process-only", expanded.value)

        compose.mainClock.autoAdvance = false
        try {
            header.performTouchInput { click(center) }
            compose.mainClock.advanceTimeByFrame()
            frame("02-first-frame", expanded.value)
            compose.mainClock.advanceTimeBy(96)
            frame("03-mid-transition", expanded.value)
        } finally {
            compose.mainClock.autoAdvance = true
        }
        timeline.assertIsDisplayed()
        assertEquals(initialTop, header.fetchSemanticsNode().boundsInRoot.top, 0f)
        frame("04-expanded-with-failure", expanded.value)

        header.performTouchInput { click(center) }
        timeline.assertDoesNotExist()
        compose.runOnIdle { reply.value = owner.copy(content = "First verified finding.") }
        progress.assertIsDisplayed()
        assertEquals(initialTop, header.fetchSemanticsNode().boundsInRoot.top, 0f)
        frame("05-visible-progress", expanded.value)
        compose.runOnIdle { dark.value = true }
        progress.assertIsDisplayed()
        frame("06-visible-progress-dark", expanded.value)
    }

    private fun frame(name: String, expanded: Boolean) {
        val basePath = System.getenv("MULIN_CHAT152_EVIDENCE") ?: return
        val dir = File(basePath, javaClass.simpleName)
        check(dir.exists() || dir.mkdirs()) { "Cannot create frame output directory" }
        val bitmap = compose.drawChat152Frame()
        File(dir, "$name.png").outputStream().use {
            assertTrue("PNG encoding failed", bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
        val header = compose.onNodeWithTag(ReplyProcessTags.HEADER).fetchSemanticsNode().boundsInRoot
        File(dir, "$name.tsv").writeText(
            "clockMs\tleft\ttop\tright\tbottom\texpanded\n" +
                "${compose.mainClock.currentTime}\t${header.left}\t${header.top}\t${header.right}\t${header.bottom}\t$expanded\n",
        )
    }
}
