package io.zer0.muse.ui.common.form

import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.zer0.muse.ui.theme.MuseSpacing
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class MuseJumpRailGestureTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun `short lists have no navigation action or active edge`() {
        val navigation = mutableListOf<Boolean>()
        showList(LazyListState(), rowCount = 2, onNavigationChanged = { navigation += it })
        val list = compose.onNodeWithTag("messages")
        list.performTouchInput { longClick(Offset(right - 1f, centerY)) }

        assertTrue(navigation.isEmpty())
        assertFalse(SemanticsActions.CustomActions in list.fetchSemanticsNode().config)
    }

    @Test
    fun `edge swipes scroll the list and message taps and holds reach the message`() {
        val state = LazyListState()
        val navigation = mutableListOf<Boolean>()
        var taps = 0
        var holds = 0
        showList(
            state,
            rowCount = 20,
            onNavigationChanged = { navigation += it },
            onTap = { taps++ },
            onHold = { holds++ },
        )
        val message = compose.onNodeWithTag("message-0")
        message.performTouchInput { click(Offset(right - 1f, centerY)) }
        message.performTouchInput { longClick(Offset(right - 1f, centerY)) }
        compose.onNodeWithTag("messages").performTouchInput {
            swipe(Offset(right - 1f, bottom - 10f), Offset(right - 1f, top + 10f), durationMillis = 180L)
        }

        compose.runOnIdle {
            assertEquals(1, taps)
            assertEquals(1, holds)
            assertTrue(state.canScrollBackward)
            assertTrue(navigation.isEmpty())
        }
    }

    @Test
    fun `a held edge drag reaches the end of a single tall message`() {
        val state = LazyListState()
        val navigation = mutableListOf<Boolean>()
        showList(state, rowCount = 1, rowHeight = 900.dp, onNavigationChanged = { navigation += it })
        compose.onNodeWithTag("messages").performTouchInput {
            down(Offset(right - 1f, centerY))
            advanceEventTime(750L)
            moveTo(Offset(right - 1f, bottom - 1f))
            up()
        }
        compose.runOnIdle {
            assertEquals(listOf(true, false), navigation)
            assertTrue(state.firstVisibleItemScrollOffset > 0)
            assertFalse(state.canScrollForward)
        }
    }

    @Test
    fun `the list exposes jump actions without touching the edge`() {
        val state = LazyListState()
        showList(state, rowCount = 20)
        val actions = compose.onNodeWithTag("messages").fetchSemanticsNode().config[SemanticsActions.CustomActions]
        compose.runOnIdle { assertTrue(actions.last().action()) }
        compose.runOnIdle {
            assertTrue(state.canScrollBackward)
            assertFalse(state.canScrollForward)
        }
        compose.runOnIdle { assertTrue(actions.first().action()) }
        compose.runOnIdle { assertFalse(state.canScrollBackward) }
    }

    private fun showList(
        state: LazyListState,
        rowCount: Int,
        rowHeight: Dp = 80.dp,
        onNavigationChanged: (Boolean) -> Unit = {},
        onTap: () -> Unit = {},
        onHold: () -> Unit = {},
    ) {
        compose.setContent {
            MaterialTheme {
                val anchors = remember(rowCount) {
                    JumpRailAnchors(List(rowCount) { index -> JumpRailAnchor(index, "row-$index") })
                }
                val padding = PaddingValues(horizontal = MuseSpacing.sm)
                LazyColumn(
                    state = state,
                    contentPadding = padding,
                    modifier = Modifier
                        .size(250.dp, 260.dp)
                        .testTag("messages")
                        .museJumpRail(state, "session", padding, MuseSpacing.sm, { anchors }, onNavigationChanged),
                ) {
                    items(rowCount, key = { index -> "row-$index" }) { index ->
                        Box(
                            Modifier.fillMaxWidth().height(rowHeight).testTag("message-$index")
                                .combinedClickable(onClick = onTap, onLongClick = onHold),
                        )
                    }
                }
            }
        }
    }
}
