package io.zer0.muse.ui.agentbot

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.muse.R
import io.zer0.muse.data.agentbot.AgentBotUiState.MessageCardUi
import io.zer0.muse.data.agentbot.BotCardKind
import io.zer0.muse.data.agentbot.ReconnectActionKind
import io.zer0.muse.data.agentbot.ReconnectTarget
import io.zer0.muse.ui.theme.MuseTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AgentReconnectCardDeviceTest {
    @get:Rule val compose = createComposeRule()
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun retryingATaskRequiresConfirmationAndShowsTheQueuedAttempt() {
        var pendingCard by mutableStateOf(true)
        var dispatched = 0
        var opened: String? = null
        compose.setContent {
            MuseTheme {
                if (pendingCard) {
                    AgentReconnectCard(
                        card = notice(ReconnectTarget.TASK),
                        fixActions = mapOf(ReconnectActionKind.COMPUTE_NODE to { error("Generic connection error opened cloud settings") }),
                        onRetry = {
                            dispatched++
                            pendingCard = false
                        },
                        onDismiss = {},
                    )
                } else {
                    AgentReconnectReceipt(AgentReconnectFeedback.Receipt.TaskQueued("attempt"), { opened = it }, {})
                }
            }
        }
        val redispatch = text(R.string.agent_screen_retry_task)
        compose.onNodeWithText(text(R.string.agent_reconnect_fix)).assertDoesNotExist()
        compose.onNodeWithText(redispatch).performClick()
        compose.onNodeWithText(text(R.string.agent_screen_retry_task_confirm_body)).assertIsDisplayed()
        compose.runOnIdle { assertEquals(0, dispatched) }
        compose.onNode(hasText(redispatch) and hasAnyAncestor(isDialog())).performClick()
        compose.onNodeWithText(text(R.string.agent_reconnect_queued)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.agent_task_open_retry)).performClick()
        compose.runOnIdle {
            assertEquals(1, dispatched)
            assertEquals("attempt", opened)
        }
    }

    @Test
    fun aFailedConnectionCheckKeepsTheNoticeAndReenablesRetryAndDismiss() {
        var feedback by mutableStateOf<AgentReconnectFeedback.CardState?>(null)
        var visible by mutableStateOf(true)
        compose.setContent {
            MuseTheme {
                if (visible) {
                    AgentReconnectCard(
                        card = notice(ReconnectTarget.COMPUTE_NODE),
                        fixActions = emptyMap(),
                        onRetry = { feedback = AgentReconnectFeedback.CardState.CHECKING },
                        onDismiss = { visible = false },
                        feedback = feedback,
                    )
                }
            }
        }
        val check = compose.onNodeWithText(text(R.string.agent_reconnect_check_connection))
        val dismiss = compose.onNodeWithContentDescription(text(R.string.agent_reconnect_dismiss_cd))
        check.performClick()
        check.assertIsNotEnabled()
        dismiss.assertIsNotEnabled()
        compose.onNodeWithText(text(R.string.agent_reconnect_checking)).assertIsDisplayed()
        compose.runOnIdle { feedback = AgentReconnectFeedback.CardState.NODE_OFFLINE }
        compose.onNodeWithText(text(R.string.agent_reconnect_still_offline)).assertIsDisplayed()
        check.assertIsEnabled()
        dismiss.assertIsEnabled().performClick()
        check.assertDoesNotExist()
    }

    private fun notice(target: ReconnectTarget) = MessageCardUi(
        cardId = "notice",
        anchorMessageId = "",
        taskId = "target",
        kind = BotCardKind.RECONNECT,
        title = "Connection failed",
        subtitle = "",
        payloadJson = """{"action":"COMPUTE_NODE","taskId":"target","reason":"connection failed"}""",
        reconnectTarget = target,
    )

    private fun text(id: Int) = context.getString(id)
}
