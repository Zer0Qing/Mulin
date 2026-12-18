package io.zer0.muse.ui.chat

import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.muse.R
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TokenStatsBarTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun rendersReportedMessageUsageWithoutAContextPercentage() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        composeTestRule.setContent {
            MaterialTheme {
                TokenStatsBar(
                    message = UIMessage(role = MessageRole.ASSISTANT, content = "hello", promptTokens = 100, completionTokens = 25),
                )
            }
        }
        composeTestRule.onNodeWithText(context.getString(R.string.chat_token_prompt) + " 100").assertExists()
        composeTestRule.onNodeWithText(context.getString(R.string.chat_token_output) + " 25").assertExists()
        composeTestRule.onNodeWithText("%", substring = true).assertDoesNotExist()
    }

    @Test
    fun estimatesOnlyTheVisibleReplyWhenUsageIsMissing() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val estimateLabel = context.getString(R.string.msg_info_reply_body) + " ≈"
        composeTestRule.setContent {
            MaterialTheme {
                TokenStatsBar(message = UIMessage(role = MessageRole.ASSISTANT, content = "Visible reply text"))
            }
        }
        composeTestRule.waitUntil(5_000) {
            composeTestRule.onAllNodes(hasText(estimateLabel, substring = true)).fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onNodeWithText(context.getString(R.string.chat_token_prompt), substring = true).assertDoesNotExist()
    }
}
