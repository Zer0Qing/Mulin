package io.zer0.muse.ui.agentbot

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.muse.R
import io.zer0.muse.data.agentbot.AgentBotUiState.PublishedMessage
import io.zer0.muse.data.agentbot.AgentBotUiState.Role
import io.zer0.muse.ui.theme.MuseIconSizes
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BotCasualTranscriptDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun incomingMessageKeepsHistoryAnchorAndJumpUsesTheUpdatedPrefix() {
        val rows = mutableStateOf((1..12).map { message(it) })
        val prefixCount = mutableStateOf(1)
        lateinit var follow: AgentTranscriptFollow
        compose.setContent {
            MaterialTheme {
                val state = rememberLazyListState(initialFirstVisibleItemIndex = 3)
                follow = remember(state) { AgentTranscriptFollow(state, mutableStateOf(false)) }
                val messages = rows.value
                val timeline = remember(messages) { BotCasualTimeline(messages) { false } }
                val unread = rememberBotCasualUnread("bot:session", timeline, state, true, true) { true }
                Box(Modifier.fillMaxWidth().height(MuseIconSizes.touchTarget * 4)) {
                    LazyColumn(state = state) {
                        items(prefixCount.value, key = { "prefix-$it" }) { TestLine("Header") }
                        items(timeline.messages, key = { it.messageId }) { TestLine(it.text) }
                        items(8, key = { "tail-$it" }) { TestLine("Task") }
                    }
                    BotCasualTranscriptJump(
                        unreadState = unread,
                        timeline = timeline,
                        firstMessageIndex = prefixCount.value,
                        follow = follow,
                        isConversationVisible = true,
                        autoScroll = true,
                        reducedMotion = true,
                        isCurrentConversation = { true },
                        modifier = Modifier.align(Alignment.BottomCenter),
                    )
                }
            }
        }

        compose.runOnIdle {
            assertEquals("message-3", follow.list.layoutInfo.visibleItemsInfo.first().key)
            prefixCount.value = 2
            rows.value = rows.value + listOf(message(13), message(14))
        }
        compose.runOnIdle { assertEquals("message-3", follow.list.layoutInfo.visibleItemsInfo.first().key) }
        val jump = compose.onNodeWithTag("bot_casual_transcript_jump")
        jump.assertContentDescriptionEquals(compose.activity.resources.getQuantityString(R.plurals.ux91_casual_unread, 2, 2))
        jump.performClick()
        compose.runOnIdle { assertEquals("message-13", follow.list.layoutInfo.visibleItemsInfo.first().key) }
        jump.assertContentDescriptionEquals(compose.activity.getString(R.string.agent_hub_scroll_bottom_cd))
    }

    @Composable
    private fun TestLine(text: String) {
        Box(Modifier.fillMaxWidth().height(MuseIconSizes.touchTarget), contentAlignment = Alignment.CenterStart) {
            Text(text)
        }
    }

    private fun message(index: Int) = PublishedMessage(
        messageId = "message-$index",
        role = Role.BOT,
        text = "Message $index",
        createdAt = index.toLong(),
        seq = index.toLong(),
    )
}
