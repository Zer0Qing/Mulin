package io.zer0.muse.ui.common.feedback

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import io.zer0.muse.ui.common.form.MuseAnchoredMenu
import io.zer0.muse.ui.common.form.MuseBottomSheet
import io.zer0.muse.ui.theme.MuseMotion
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MuseOverlayMotionTest {
    @get:Rule
    val rule = createComposeRule()

    @Test
    fun popupPivotFollowsTheActualAnchorAfterClamping() {
        val offset = IntOffset(60, 100)
        val size = IntSize(200, 120)
        assertEquals(TransformOrigin(0.1f, 0f), popupTransformOrigin(offset, size, Offset(80f, 92f)))
        assertEquals(TransformOrigin(1f, 1f), popupTransformOrigin(offset, size, Offset(270f, 230f)))
    }

    @Test
    fun closingMenuImmediatelyDropsItsSemanticsAndCanReopenMidExit() {
        val expanded = mutableStateOf(true)
        rule.mainClock.autoAdvance = false
        rule.setContent {
            MaterialTheme {
                MuseAnchoredMenu(expanded = expanded.value, onDismissRequest = { expanded.value = false }) {
                    Text("Menu action")
                }
            }
        }
        rule.mainClock.advanceTimeBy(250)
        rule.onNodeWithText("Menu action").assertExists()

        rule.runOnIdle { expanded.value = false }
        rule.mainClock.advanceTimeByFrame()
        rule.onNodeWithText("Menu action").assertDoesNotExist()

        rule.runOnIdle { expanded.value = true }
        rule.mainClock.advanceTimeByFrame()
        rule.onNodeWithText("Menu action").assertExists()
    }

    @Test
    fun closeRequestRemovesSheetAndCallsHostWithoutWaitingForMotion() {
        assertImmediateSheetClosure(1f)
    }

    @Test
    fun reducedMotionUsesTheSameCloseRequest() {
        assertImmediateSheetClosure(0f)
    }

    @Test
    fun canceledDragKeepsSheetOpenAndNextSwipeCanDismiss() {
        var dismissals = 0
        rule.setContent {
            MaterialTheme {
                MuseBottomSheet(onDismissRequest = { dismissals++ }) {
                    Spacer(Modifier.height(220.dp))
                }
            }
        }
        val handle = rule.onNodeWithTag("muse-sheet-handle")
        handle.performTouchInput {
            down(center)
            moveBy(Offset(0f, 150f))
            cancel()
        }
        rule.runOnIdle { assertEquals(0, dismissals) }

        handle.performTouchInput {
            down(center)
            moveBy(Offset(0f, 150f))
            up()
        }
        rule.runOnIdle { assertEquals(1, dismissals) }
    }

    private fun assertImmediateSheetClosure(scale: Float) {
        val closing = mutableStateOf(false)
        val dismissals = AtomicInteger()
        rule.mainClock.autoAdvance = false
        rule.setContent {
            MaterialTheme {
                MuseMotion.WithAnimatorScale(scale) {
                    MuseBottomSheet(
                        onDismissRequest = { dismissals.incrementAndGet() },
                        dismissRequested = closing.value,
                        returnToBottom = true,
                    ) { Text("Sheet action") }
                }
            }
        }
        rule.mainClock.advanceTimeBy(64)
        rule.onNodeWithText("Sheet action").assertExists()

        rule.runOnIdle { Snapshot.withMutableSnapshot { closing.value = true } }
        rule.mainClock.advanceTimeUntil(timeoutMillis = 96) { dismissals.get() == 1 }
        rule.waitForIdle()
        rule.onNodeWithText("Sheet action").assertDoesNotExist()
        assertEquals(1, dismissals.get())
    }
}
