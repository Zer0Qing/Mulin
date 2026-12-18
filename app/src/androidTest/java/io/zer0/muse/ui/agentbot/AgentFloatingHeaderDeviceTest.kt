package io.zer0.muse.ui.agentbot

import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.ai.core.ChatStreamEvent
import io.zer0.muse.R
import io.zer0.muse.qa91.captureQa91
import io.zer0.muse.ui.chat.ChatQuickAction
import io.zer0.muse.ui.common.chat.ConversationStatusKind
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseTheme
import io.zer0.muse.util.withAppLanguage
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.flow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AgentFloatingHeaderDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun streamingChatDrawsUnderStatusWithoutEnteringTheSystemBar() {
        compose.activityRule.scenario.onActivity { it.enableEdgeToEdge() }
        val context = compose.activity.applicationContext
        val zh = context.withAppLanguage("zh")
        val question = "明天去公园拍照，给我想几组画面吧。"
        val scenes = listOf(
            "沿湖走一圈就够了。早上光线柔和，可以从东边的石桥开始拍。",
            "**石桥和倒影**\n\n站在岸边，等桥上有人撑伞经过。把桥洞和倒影一起放进画面，水面上留一点空。",
            "**树下的光斑**\n\n从树荫里往外拍。等人走到亮处再按快门，让树干挡住远处杂乱的背景。",
            "**一枝荷花**\n\n找一片颜色深的荷叶做背景。机位低一些，避开水面刺眼的反光。",
            "**窗边的茶客**\n\n坐到走廊尽头，借窗框把茶桌和窗外的湖面框在一起。",
            "**岸边的风**\n\n用慢一点的快门，留住柳枝摆动的痕迹。石栏杆可以帮你稳住相机。",
        )
        val answer = scenes.joinToString("\n\n")
        val mount = mutableStateOf(true)
        BotLiveConversationDeviceFixture(context, foregroundResponse = {
            flow {
                emit(ChatStreamEvent.ContentDelta(answer))
                awaitCancellation()
            }
        }).use { bot ->
            try {
                compose.setContent { if (mount.value) bot.Screen() }
                compose.waitUntil(20_000) { bot.viewModel.boundSessionId.value == bot.sessionId }
                bot.seedOlderTranscript(listOf("想拍点安静的风景。", "就带一支镜头，轻装出门。"))
                compose.onNode(hasSetTextAction()).performTextReplacement(question)
                compose.onNodeWithContentDescription(zh.getString(R.string.action_send)).performClick()
                val status = compose.onNodeWithTag(AGENT_STATUS_CURRENT_TAG, useUnmergedTree = true)
                compose.waitUntil(20_000) { bot.viewModel.streaming.value.text.contains("石栏杆") && status.isDisplayed() }
                compose.waitForIdle()
                val list = compose.onNodeWithTag("bot_conversation_transcript", useUnmergedTree = true)
                    .fetchSemanticsNode().boundsInWindow
                val avatar = compose.onNodeWithTag(AGENT_HEADER_AVATAR_TAG, useUnmergedTree = true)
                    .fetchSemanticsNode().boundsInWindow
                val bars = compose.runOnIdle {
                    val view = compose.activity.window.decorView
                    requireNotNull(androidx.core.view.ViewCompat.getRootWindowInsets(view))
                        .getInsets(androidx.core.view.WindowInsetsCompat.Type.statusBars()).top
                }
                assertTrue(list.top >= bars && list.top < avatar.bottom)
                assertTrue(status.fetchSemanticsNode().boundsInWindow.top > avatar.bottom)
                captureQa91("agent-header-stream")
            } finally {
                compose.runOnIdle { mount.value = false }
                compose.waitForIdle()
            }
        }
    }

    @Test
    fun hostedIslandsExposeScrolledRowsAndKeepTheirActions() {
        compose.activityRule.scenario.onActivity { it.enableEdgeToEdge() }
        val actions = mutableListOf<String>()
        val settings = compose.activity.getString(R.string.home_settings_cd)
        val search = compose.activity.getString(R.string.home_drawer_global_search)
        val more = compose.activity.getString(R.string.action_more)
        val reply = compose.activity.getString(R.string.agent_status_replying)
        val action = compose.activity.getString(R.string.agent_hub_open_workbench)
        lateinit var follow: AgentTranscriptFollow
        var rowColor = 0
        compose.setContent {
            MuseTheme(darkTheme = false) {
                val host = remember { AgentHeaderHost() }
                val height = remember { mutableIntStateOf(0) }
                val density = LocalDensity.current
                val state = rememberLazyListState()
                follow = remember { AgentTranscriptFollow(state, mutableStateOf(false)) }
                val ink = MaterialTheme.colorScheme.onBackground
                rowColor = ink.toArgb()
                Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
                    AgentConversationViewport(Modifier) {
                        LazyColumn(
                            modifier = agentConversationTranscriptBounds(follow).then(follow.transcriptModifier),
                            state = state,
                            contentPadding = agentConversationTranscriptPadding(
                                with(density) { height.intValue.toDp() }, Dp.Hairline, follow,
                            ),
                        ) {
                            items(12) {
                                Box(Modifier.fillMaxWidth().height(MuseIconSizes.touchTarget * 4).background(ink))
                            }
                        }
                        AgentConversationTopOverlay({ height.intValue = it }) {
                            AgentConversationHeader(host, museClassic = false, header = {
                                AgentFloatingHeader(
                                    assistant = agentProfileAssistant(null, "小聆", null),
                                    leadingIcon = ImageVector.vectorResource(R.drawable.ic_shortcut_settings),
                                    leadingLabel = settings,
                                    onLeadingClick = { actions += settings },
                                    onOpenProfile = { actions += "profile" },
                                    onOpenSearch = { actions += search },
                                    quickActions = listOf(ChatQuickAction("workbench", MuseIcons.computer, action) {}),
                                    sessionRows = emptyList(), toolRows = emptyList(), hasActivity = false,
                                )
                            }) {
                                AgentStatusCapsule(
                                    Ui106BotStatusItem("reply", ConversationStatusKind.THINKING, reply),
                                    1, { actions += reply }, {},
                                )
                            }
                        }
                    }
                    Column(Modifier.statusBarsPadding().onSizeChanged { host.height = with(density) { it.height.toDp() } }) {
                        host.content?.invoke()
                    }
                }
            }
        }
        val avatar = compose.onNodeWithTag(AGENT_HEADER_AVATAR_TAG, useUnmergedTree = true)
        val name = compose.onNodeWithTag(AGENT_HEADER_NAME_TAG, useUnmergedTree = true)
        val status = compose.onNodeWithTag(AGENT_STATUS_CURRENT_TAG, useUnmergedTree = true)
        val initial = avatar.fetchSemanticsNode().boundsInRoot
        compose.runOnIdle { follow.list.requestScrollToItem(2) }
        compose.waitForIdle()
        assertEquals(initial, avatar.fetchSemanticsNode().boundsInRoot)
        val badge = name.fetchSemanticsNode().boundsInRoot
        val pill = compose.onNodeWithTag(AGENT_STATUS_SURFACE_TAG, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        assertTrue(initial.bottom < badge.top && badge.bottom < pill.top)
        val left = compose.onNodeWithContentDescription(settings)
        val right = compose.onNodeWithContentDescription(search)
        val pixels = compose.onRoot().captureToImage().toPixelMap()
        val leadingGap = (left.fetchSemanticsNode().boundsInRoot.right + initial.left) / 2
        val trailingGap = (right.fetchSemanticsNode().boundsInRoot.left + initial.right) / 2
        for (x in listOf(leadingGap, trailingGap)) {
            for (y in listOf(initial.center.y, badge.center.y, pill.center.y)) {
                assertEquals(rowColor, pixels[x.toInt(), y.toInt()].toArgb())
            }
        }
        captureQa91("agent-header-contrast")
        listOf(left, avatar, name, status, right).forEach { it.performTouchInput { click() } }
        compose.runOnIdle { assertEquals(listOf(settings, "profile", "profile", reply, search), actions) }
        compose.onNodeWithContentDescription(more).performTouchInput { click() }
        compose.onNodeWithText(action, useUnmergedTree = true).assertIsDisplayed()
    }
}
