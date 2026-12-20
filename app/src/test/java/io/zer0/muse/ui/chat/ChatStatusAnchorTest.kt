package io.zer0.muse.ui.chat

import android.app.Application
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.muse.R
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.ui.common.chat.ConversationStatusEvent
import io.zer0.muse.ui.common.chat.ConversationStatusKind
import io.zer0.muse.ui.common.chat.ConversationStatusLine
import io.zer0.muse.ui.common.chat.ConversationStatusPresentation
import io.zer0.muse.ui.common.surface.MusePageScaffold
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseTheme
import java.io.File
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class, qualifiers = "zh-rCN-w360dp-h640dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ChatStatusAnchorTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val thinking = ConversationStatusEvent("t", ConversationStatusKind.THINKING, "思考中")
    private val activity = ConversationStatusEvent("a", ConversationStatusKind.COLLABORATION, "协作中")
    private val pending = ConversationStatusEvent("p", ConversationStatusKind.ACTION, "待确认")
    private val statuses = mutableStateOf(emptyList<ConversationStatusEvent>())
    private val session = mutableStateOf("one")
    private val switching = mutableStateOf(false)
    private val scale = mutableStateOf(0f)
    private val jump = mutableStateOf(false)
    private val height = mutableStateOf(460.dp)
    private val width = mutableStateOf(300.dp)
    private val light = mutableStateOf(false)
    private val list = LazyListState()
    private var details = 0
    private var taps = 0
    private var jumps = 0

    private enum class Placement { ORIGINAL, COMPACT }

    private val placementState = mutableStateOf(Placement.COMPACT)

    private fun show(surface: ChatSurface, font: Float = 1f, placement: Placement = Placement.COMPACT, conversation: Boolean = false, dark: Boolean = false) {
        placementState.value = placement
        val presentation = { ConversationStatusPresentation(statuses.value, { details++ }, {}) }
        val assistant = AssistantEntity(id = "fixture", name = "小助手")
        val history = List(20) { index ->
            val text = when (index) {
                0 -> "请把周末行程按时间整理一下。"
                1 -> "上午先去公园，下午去书店。"
                5 -> "周六有雨的话，就把公园改成博物馆。"
                6 -> "已记录备用行程，其他安排照旧。"
                19 -> "行程已整理，你可以出发前再核对天气。"
                else -> "行程补充记录 ${index + 1}"
            }
            UIMessage(role = if (index % 2 == 0) MessageRole.USER else MessageRole.ASSISTANT, content = text)
        }
        compose.setContent {
            MuseTheme(darkTheme = dark && !light.value) {
                CompositionLocalProvider(LocalDensity provides Density(1f, font)) {
                    MuseMotion.WithAnimatorScale(scale.value) {
                        Box(Modifier.width(width.value).height(height.value)) {
                            val scope = rememberCoroutineScope()
                            val installedPlacement = placementState.value
                            MusePageScaffold(
                                enableAutoBackdrop = false,
                                topBar = {
                                    Column {
                                        ConversationTitleBar(null, false, {}, museClassic = surface == ChatSurface.FULL) {
                                            Text("周末安排", Modifier.testTag("title"))
                                        }
                                        when (installedPlacement) {
                                            Placement.ORIGINAL -> ConversationStatusLine(presentation())
                                            Placement.COMPACT -> ChatStatusAnchor(session.value, switching.value, presentation())
                                        }
                                    }
                                },
                                bottomBar = {
                                    Box(Modifier.testTag("composer")) {
                                        InputBar(state = MuseInputState(autoFocus = false), useTonalContainer = true)
                                    }
                                },
                            ) { padding ->
                                val viewport = ChatMessageViewport(
                                    padding, surface, floatingBlurHeader = true, keepStatusClear = installedPlacement == Placement.COMPACT,
                                )
                                Box(Modifier.fillMaxSize()) {
                                    LazyColumn(
                                        state = list,
                                        modifier = Modifier.fillMaxSize().then(viewport.modifier),
                                        contentPadding = viewport.contentPadding,
                                    ) {
                                        items(history.size, key = { history[it].id.toString() }) { i ->
                                            if (conversation) {
                                                Box(Modifier.fillMaxWidth().testTag("message-$i")) {
                                                    MessageBubble(
                                                        msg = history[i],
                                                        assistant = assistant,
                                                        isStreaming = false,
                                                        isLastAssistant = false,
                                                        isTranslating = false,
                                                        showTimestamp = false,
                                                        onEdit = null,
                                                        onQuote = {},
                                                        onRegenerate = null,
                                                        onTranslate = {},
                                                    )
                                                }
                                            } else {
                                                Box(Modifier.fillMaxWidth().height(MuseIconSizes.touchTarget)
                                                    .clickable { taps++ }.testTag("message-$i")) {
                                                    Text(history[i].content, Modifier.align(Alignment.Center))
                                                }
                                            }
                                        }
                                    }
                                    if (jump.value && list.canScrollForward) {
                                        ChatJumpToBottom(
                                            onClick = {
                                                jumps++
                                                scope.launch { list.snapToAbsoluteBottom() }
                                            },
                                            modifier = Modifier.align(Alignment.BottomCenter)
                                                .padding(bottom = padding.calculateBottomPadding() + MusePaddings.screen),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private fun rect(tag: String) = compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot
    private fun line(text: String) = compose.onNodeWithText(text, useUnmergedTree = true)
    private fun verifyCoordinates(surface: ChatSurface) {
        show(surface)
        val title = rect("title")
        val message = rect("message-0")
        compose.runOnIdle { statuses.value = listOf(activity) }
        val first = line(activity.detail).fetchSemanticsNode().boundsInRoot.top
        compose.runOnIdle { statuses.value = listOf(activity, thinking, thinking) }
        compose.onAllNodesWithText(thinking.detail, useUnmergedTree = true).assertCountEquals(1)
        assertEquals(first, line(thinking.detail).fetchSemanticsNode().boundsInRoot.top, 0f)
        val last = line(activity.detail).fetchSemanticsNode().boundsInRoot
        assertTrue(last.top > first && last.bottom <= message.top)
        assertEquals(title, rect("title"))
        assertEquals(message, rect("message-0"))
        compose.onNode(hasText(thinking.detail) and hasClickAction())
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
            .performTouchInput { click() }
        compose.onNodeWithTag("message-1").performTouchInput { click() }
        compose.runOnIdle {
            assertEquals(1, details)
            assertEquals(1, taps)
            statuses.value = emptyList()
        }
        line(thinking.detail).assertDoesNotExist()
        assertEquals(message, rect("message-0"))
        compose.runOnIdle {
            list.requestScrollToItem(6, 10)
            jump.value = true
        }
        val scrolled = rect("message-6")
        val anchor = compose.runOnIdle { list.firstVisibleItemIndex to list.firstVisibleItemScrollOffset }
        compose.runOnIdle { statuses.value = listOf(activity, thinking, pending) }
        line(pending.detail).assertIsDisplayed()
        line(thinking.detail).assertIsDisplayed()
        line(activity.detail).assertDoesNotExist()
        line(compose.activity.resources.getQuantityString(R.plurals.chat_status_remaining, 1, 1)).assertIsDisplayed()
        assertEquals(scrolled, rect("message-6"))
        assertEquals(anchor, compose.runOnIdle { list.firstVisibleItemIndex to list.firstVisibleItemScrollOffset })
        val button = compose.onNodeWithContentDescription(compose.activity.getString(R.string.chat_scroll_to_bottom_cd))
        assertTrue(button.fetchSemanticsNode().boundsInRoot.bottom <= rect("composer").top)
        button.performTouchInput { click() }
        compose.runOnIdle { assertEquals(1, jumps) }
        compose.onNodeWithTag("message-19").assertIsDisplayed()
        button.assertDoesNotExist()
    }

    @Test
    fun compactStatusKeepsTheChineseConversationReadableAndStill() {
        show(ChatSurface.FULL, placement = Placement.ORIGINAL, conversation = true)
        val original = rect("message-0")
        compose.runOnIdle { placementState.value = Placement.COMPACT }
        val compact = rect("message-0")
        assertTrue("Original $original compact $compact", compact.top - original.top in 20f..44f)
        saveFrame("01-idle")
        val originalTitle = rect("title")
        compose.runOnIdle { statuses.value = listOf(activity, thinking) }
        assertEquals(originalTitle, rect("title"))
        assertEquals(compact, rect("message-0"))
        assertTrue(line(activity.detail).fetchSemanticsNode().boundsInRoot.bottom <= compact.top)
        compose.onNodeWithText("请把周末行程按时间整理一下。").assertIsDisplayed()
        saveFrame("02-two-statuses")
        compose.runOnIdle {
            list.requestScrollToItem(5, 12)
            jump.value = true
        }
        val scrolled = rect("message-5")
        assertTrue(scrolled.top >= line(activity.detail).fetchSemanticsNode().boundsInRoot.bottom)
        saveFrame("03-scrolled")
        val button = compose.onNodeWithContentDescription(compose.activity.getString(R.string.chat_scroll_to_bottom_cd))
        assertTrue(button.fetchSemanticsNode().boundsInRoot.bottom <= rect("composer").top)
        button.performTouchInput { click() }
        compose.onNodeWithText("行程已整理，你可以出发前再核对天气。").assertIsDisplayed()
        button.assertDoesNotExist()
        saveFrame("04-return-bottom")
        compose.runOnIdle {
            statuses.value = emptyList()
            list.requestScrollToItem(0)
            jump.value = false
        }
        assertEquals(compact, rect("message-0"))
        assertEquals(originalTitle, rect("title"))
        saveFrame("05-closed")
        val output = System.getenv("MULIN_CHAT152_EVIDENCE") ?: return
        File(output, "ChatStatusAnchorTest/layout.tsv").writeText(
            "layout\tfirstMessageTopPx\n329\t${original.top}\ncompact\t${compact.top}\nclosed\t${rect("message-0").top}\n",
        )
    }

    @Test
    fun darkAndLargeTypeKeepTheStatusSeparateFromTheConversation() {
        show(ChatSurface.HOME_DRAWER_TASK, font = 2f, conversation = true, dark = true)
        val top = rect("message-0").top
        compose.runOnIdle { statuses.value = listOf(activity, pending) }
        val status = line(pending.detail).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue(status.bottom <= top)
        assertEquals(top, rect("message-0").top, 0f)
        compose.onNodeWithText("请把周末行程按时间整理一下。").assertIsDisplayed()
        saveFrame("06-dark-large")
        compose.runOnIdle { light.value = true }
        assertEquals(top, rect("message-0").top, 0f)
        saveFrame("07-light-large")
        compose.runOnIdle {
            statuses.value = emptyList()
            width.value = 240.dp
        }
        val narrowTop = rect("message-0").top
        compose.runOnIdle { statuses.value = listOf(activity, pending) }
        assertEquals(narrowTop, rect("message-0").top, 0f)
        assertTrue(line(pending.detail).fetchSemanticsNode().boundsInRoot.bottom <= narrowTop)
        compose.onNode(hasText(pending.detail) and hasClickAction()).performTouchInput { click() }
        compose.runOnIdle {
            assertEquals(1, details)
            list.requestScrollToItem(5)
            jump.value = true
        }
        val button = compose.onNodeWithContentDescription(compose.activity.getString(R.string.chat_scroll_to_bottom_cd))
        assertTrue(button.fetchSemanticsNode().boundsInRoot.bottom <= rect("composer").top)
        button.performTouchInput { click() }
        compose.onNodeWithText("行程已整理，你可以出发前再核对天气。").assertIsDisplayed()
        button.assertDoesNotExist()
        saveFrame("08-light-large-return-bottom")
        compose.runOnIdle { light.value = false }
        compose.onNodeWithText("行程已整理，你可以出发前再核对天气。").assertIsDisplayed()
        saveFrame("09-dark-large-return-bottom")
    }

    private fun saveFrame(name: String) {
        val base = System.getenv("MULIN_CHAT152_EVIDENCE") ?: return
        val dir = File(base, "ChatStatusAnchorTest")
        check(dir.exists() || dir.mkdirs())
        File(dir, "$name.png").outputStream().use {
            check(compose.drawChat152Frame().compress(Bitmap.CompressFormat.PNG, 100, it))
        }
    }

    @Test fun classicTitleAndFirstMessageKeepTheirBounds() = verifyCoordinates(ChatSurface.FULL)
    @Test fun drawerTitleAndFirstMessageKeepTheirBounds() = verifyCoordinates(ChatSurface.HOME_DRAWER_TASK)

    @Test
    fun largeFontShowsOneLineAndKeepsOverflowReachableAfterResize() {
        show(ChatSurface.HOME_DRAWER_TASK, font = 2f)
        val top = rect("message-0").top
        val long = pending.copy(detail = "An exceptionally long synthetic operation ".repeat(5))
        compose.runOnIdle {
            statuses.value = listOf(long, thinking, activity, pending.copy(id = "p2"))
            height.value = 280.dp
        }
        val bounds = line(long.detail).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue(bounds.bottom <= top && bounds.top >= rect("title").bottom)
        assertEquals(top, rect("message-0").top, 0f)
        line(compose.activity.resources.getQuantityString(R.plurals.chat_status_remaining, 3, 3)).assertIsDisplayed()
        compose.onNodeWithText(long.detail).assertHasClickAction().performTouchInput { click() }
        compose.runOnIdle { assertEquals(1, details) }
    }

    @Test
    fun reversingThenLeavingDropsOutgoingSemanticsAndDisabledMotionIsImmediate() {
        scale.value = 1f
        show(ChatSurface.FULL)
        val top = rect("message-0")
        compose.mainClock.autoAdvance = false
        fun change(rows: List<ConversationStatusEvent>) {
            compose.runOnUiThread { statuses.value = rows }
            compose.mainClock.advanceTimeBy(64)
        }
        change(listOf(activity))
        change(emptyList())
        compose.onNode(hasText(activity.detail) and hasClickAction()).assertDoesNotExist()
        change(listOf(activity))
        assertEquals(top, rect("message-0"))
        compose.runOnUiThread { switching.value = true }
        compose.mainClock.advanceTimeByFrame()
        line(activity.detail).assertDoesNotExist()
        compose.runOnUiThread {
            session.value = "two"
            switching.value = false
            scale.value = 0f
            statuses.value = listOf(pending)
            androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
        }
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
        line(pending.detail).assertIsDisplayed()
        line(activity.detail).assertDoesNotExist()
        change(emptyList())
        line(pending.detail).assertDoesNotExist()
        assertEquals(top, rect("message-0"))
    }
}
