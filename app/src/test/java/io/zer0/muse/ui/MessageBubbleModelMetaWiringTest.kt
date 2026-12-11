package io.zer0.muse.ui

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.muse.data.ChatPreferences
import io.zer0.muse.ui.chat.MessageBubble
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class, qualifiers = "en-w320dp-h640dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MessageBubbleModelMetaWiringTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun `model metadata is only shown for assistant replies with the preference enabled and aligns to the trailing edge`() {
        val showModelName = mutableStateOf(false)
        val role = mutableStateOf(MessageRole.ASSISTANT)
        val modelLabel = "Test model"
        compose.setContent {
            MuseTheme {
                Box(Modifier.width(300.dp).testTag("message-frame")) {
                    val message = remember(role.value) { UIMessage(role = role.value, content = "Message body") }
                    MessageBubble(
                        msg = message,
                        modelName = modelLabel,
                        chatPrefs = ChatPreferences(showModelName = showModelName.value, showReasoningReceipt = false),
                        isStreaming = false,
                        isLastAssistant = true,
                        isTranslating = false,
                        onEdit = {},
                        onQuote = {},
                        onRegenerate = {},
                        onTranslate = {},
                        rendersBody = false,
                        rendersHeader = false,
                    )
                }
            }
        }

        val metadata = compose.onNodeWithText(modelLabel, useUnmergedTree = true)
        metadata.assertDoesNotExist()
        compose.runOnIdle { showModelName.value = true }
        metadata.assertIsDisplayed()
        val layoutResults = mutableListOf<TextLayoutResult>()
        metadata.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { read -> assertTrue(read(layoutResults)) }
        val layout = layoutResults.single()
        assertEquals(1, layout.lineCount)
        assertEquals(layout.size.width.toFloat(), layout.getLineRight(0), 1f)
        val messageFrame = compose.onNodeWithTag("message-frame").fetchSemanticsNode().boundsInRoot
        val inset = with(compose.density) { MusePaddings.screen.toPx() }
        assertEquals(messageFrame.right - inset, metadata.fetchSemanticsNode().boundsInRoot.right, 1f)

        compose.runOnIdle { role.value = MessageRole.USER }
        metadata.assertDoesNotExist()
    }
}
