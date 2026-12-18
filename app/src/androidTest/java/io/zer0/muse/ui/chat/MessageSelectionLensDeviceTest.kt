package io.zer0.muse.ui.chat

import android.os.Build
import android.os.SystemClock
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.muse.qa91.captureQa91
import io.zer0.muse.ui.common.chat.SelectableMessageBody
import io.zer0.muse.ui.theme.MuseTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MessageSelectionLensDeviceTest {
    @get:Rule val compose = createComposeRule()

    @Test fun messageBodyShowsLensWhileHoldingAndDragging() {
        compose.setContent {
            MuseTheme(darkTheme = false) {
                Surface(Modifier.fillMaxSize()) {
                    Box(Modifier.padding(horizontal = 24.dp), contentAlignment = Alignment.Center) {
                        SelectableMessageBody {
                            Text(TEXT, modifier = Modifier.fillMaxWidth(), style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                }
            }
        }
        exerciseLens("lens-body")
    }

    @Test fun fullScreenPanelShowsLensWhileHoldingAndDragging() {
        compose.setContent {
            MuseTheme(darkTheme = true) {
                TextSelectionPanel(text = TEXT, onDismiss = {}, onCopyAll = {})
            }
        }
        exerciseLens("lens-panel")
    }

    private fun exerciseLens(prefix: String) {
        val body = compose.onNodeWithText(TEXT, useUnmergedTree = true)
        val first = body.characterCenter(TEXT.indexOf("潮水"))
        val second = body.characterCenter(TEXT.indexOf("明月") + 1)
        body.performTouchInput { down(first) }
        try {
            compose.mainClock.advanceTimeBy(750)
            compose.waitUntil(5_000) { nodesWithKey("SelectionHandleInfo").size == 2 }
            verifyAndCapture("$prefix-hold", true)
            body.performTouchInput {
                moveTo(first + (second - first) * 0.5f, 80)
                moveTo(second, 80)
            }
            verifyAndCapture("$prefix-drag", true)
        } finally {
            body.performTouchInput { up() }
        }
        verifyAndCapture("$prefix-up", false)
        val handles = nodesWithKey("SelectionHandleInfo")
        assertTrue("Selection should retain both handles after lift", handles.size == 2)
        // 每个手柄都有独立的弹窗，只有屏幕坐标共享原点。
        val start = handles.minBy { it.positionOnScreen.x }
        val end = handles.maxBy { it.positionOnScreen.x }
        val originalEnd = end.positionOnScreen.x
        val width = originalEnd - start.positionOnScreen.x - start.size.width
        assertTrue("Selection should span the dragged characters, width=$width", width > second.x - first.x)
        val handle = compose.onNode(
            SemanticsMatcher("right selection handle") { node -> node.id == end.id && node.root == end.root },
            useUnmergedTree = true,
        )
        // 等待系统工具栏的入场过渡结束，再模拟重新按住手柄。
        SystemClock.sleep(500)
        handle.performTouchInput { down(center) }
        try {
            compose.waitForIdle()
            SystemClock.sleep(250)
            // 先越过触摸阈值，再连续移动，跨过整词吸附边界。
            handle.performTouchInput {
                repeat(10) { moveBy(Offset(-width / 16f, 0f), 30) }
            }
            compose.waitUntil(5_000) {
                nodesWithKey("SelectionHandleInfo").maxOf { it.positionOnScreen.x } < originalEnd
            }
            SystemClock.sleep(460)
            verifyAndCapture("$prefix-handle", true)
        } finally {
            handle.performTouchInput { up() }
        }
        compose.waitUntil(5_000) { nodesWithKey("MagnifierPositionInRoot").isEmpty() }
        val newEnd = nodesWithKey("SelectionHandleInfo").maxOf { it.positionOnScreen.x }
        assertTrue("Dragging the handle should shrink the selected range", newEnd < originalEnd)
    }

    private fun verifyAndCapture(name: String, visible: Boolean) {
        compose.waitForIdle()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            compose.waitUntil(5_000) { nodesWithKey("MagnifierPositionInRoot").size == if (visible) 1 else 0 }
        }
        val menu = compose.onNodeWithTag("message-selection-menu", useUnmergedTree = true)
        if (visible) menu.assertDoesNotExist() else menu.assertExists()
        // The platform magnifier is a separate surface outside Compose's test clock.
        SystemClock.sleep(220)
        captureQa91(name)
    }

    private fun nodesWithKey(name: String) = compose.onAllNodes(
        SemanticsMatcher(name) { node -> node.config.any { it.key.name == name } },
        useUnmergedTree = true,
    ).fetchSemanticsNodes()

    private fun SemanticsNodeInteraction.characterCenter(index: Int): Offset {
        val layouts = mutableListOf<TextLayoutResult>()
        performSemanticsAction(SemanticsActions.GetTextLayoutResult) { read -> assertTrue(read(layouts)) }
        return layouts.single().getBoundingBox(index).center
    }

    private companion object {
        const val TEXT = "春江花月夜\n\n春江潮水连海平，海上明月共潮生。\n滟滟随波千万里，何处春江无月明。"
    }
}
