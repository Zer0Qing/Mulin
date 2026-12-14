package io.zer0.muse.ui.agentbot

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.muse.computenode.BotLiveNodeCommand
import io.zer0.muse.computenode.BotLiveNodePhase
import io.zer0.muse.computenode.BotLiveNodeView
import io.zer0.muse.ui.theme.MuseTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BotLiveNodePanelDeviceTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun acknowledgedHumanControlCanReturnAndUnknownReceiptOnlyOffersRecovery() {
        var uncertain by mutableStateOf(false)
        val actions = mutableListOf<BotLiveNodeCommand>()
        compose.setContent {
            MuseTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    BotLiveNodeControls(
                        view = BotLiveNodeView("paired", "https://approved.test", BotLiveNodePhase.HUMAN, 0, 0, 0, false),
                        mayStart = true,
                        uncertain = uncertain,
                        busy = false,
                        onControl = { actions += it },
                    )
                }
            }
        }
        compose.onNodeWithTag("bot_live_node_return").assertIsEnabled().performClick()
        compose.onNodeWithTag("bot_live_node_takeover").assertDoesNotExist()
        compose.runOnIdle { uncertain = true }
        compose.onNodeWithTag("bot_live_node_return").assertDoesNotExist()
        compose.onNodeWithTag("bot_live_node_check").assertIsEnabled().performClick()
        compose.onNodeWithTag("bot_live_node_cancel").assertIsEnabled()
        compose.runOnIdle { assertEquals(listOf(BotLiveNodeCommand.RETURN, BotLiveNodeCommand.STATUS), actions) }
    }

    @Test
    fun disablingWebAccessLeavesCheckAndStopAvailable() {
        compose.setContent {
            MuseTheme {
                Column {
                    BotLiveNodeControls(
                        view = BotLiveNodeView("paired", "https://approved.test", BotLiveNodePhase.AGENT, 0, 0, 0, false),
                        mayStart = false,
                        uncertain = false,
                        busy = false,
                        onControl = {},
                    )
                }
            }
        }
        compose.onNodeWithTag("bot_live_node_takeover").assertDoesNotExist()
        compose.onNodeWithTag("bot_live_node_return").assertDoesNotExist()
        compose.onNodeWithTag("bot_live_node_check").assertIsEnabled()
        compose.onNodeWithTag("bot_live_node_pause").assertIsEnabled()
        compose.onNodeWithTag("bot_live_node_cancel").assertIsEnabled()
    }
}
