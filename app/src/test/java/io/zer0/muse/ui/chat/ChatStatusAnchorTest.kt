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
import io.zer0.muse.R
import io.zer0.muse.ui.common.chat.ConversationStatusEvent
import io.zer0.muse.ui.common.chat.ConversationStatusKind
import io.zer0.muse.ui.common.chat.ConversationStatusLine
import io.zer0.muse.ui.common.chat.ConversationStatusPresentation
import io.zer0.muse.ui.common.surface.MusePageScaffold
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MuseTheme
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class, qualifiers = "en-rUS-w360dp-h640dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ChatStatusAnchorTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val thinking = ConversationStatusEvent("t", ConversationStatusKind.THINKING, "Processing")
    private val activity = ConversationStatusEvent("a", ConversationStatusKind.COLLABORATION, "Collaborating")
    private val pending = ConversationStatusEvent("p", ConversationStatusKind.ACTION, "Pending")
    private val statuses = mutableStateOf(emptyList<ConversationStatusEvent>())
    private val session = mutableStateOf("one")
    private val switching = mutableStateOf(false)
    private val scale = mutableStateOf(0f)
    private val jump = mutableStateOf(false)
    private val height = mutableStateOf(460.dp)
    private val list = LazyListState()
    private var details = 0
    private var taps = 0
    private var jumps = 0

    private enum class Placement { ORIGINAL, FIXED, OVERLAY }

    private val placementState = mutableStateOf(Placement.OVERLAY)

    private fun show(surface: ChatSurface, font: Float = 1f, placement: Placement = Placement.OVERLAY) {
        placementState.value = placement
        val presentation = { ConversationStatusPresentation(statuses.value, { details++ }, {}) }
        compose.setContent {
            MuseTheme {
                CompositionLocalProvider(LocalDensity provides Density(1f, font)) {
                    MuseMotion.WithAnimatorScale(scale.value) {
                        Box(Modifier.width(300.dp).height(height.value)) {
                            val installedPlacement = placementState.value
                            MusePageScaffold(
                                enableAutoBackdrop = false,
                                topBar = {
                                    Column {
                                        ConversationTitleBar(null, false, {}, museClassic = surface == ChatSurface.FULL) {
                                            Text("Title", Modifier.testTag("title"))
                                        }
                                        when (installedPlacement) {
                                            Placement.ORIGINAL -> ConversationStatusLine(presentation())
                                            Placement.FIXED -> ChatStatusAnchor(session.value, switching.value, presentation(), null)
                                            Placement.OVERLAY -> Unit
                                        }
                                    }
                                },
                            ) { padding ->
                                val viewport = ChatMessageViewport(padding, surface, floatingBlurHeader = installedPlacement != Placement.FIXED)
                                Box(Modifier.fillMaxSize()) {
                                    LazyColumn(
                                        state = list,
                                        modifier = Modifier.fillMaxSize().then(viewport.modifier),
                                        contentPadding = viewport.contentPadding,
                                    ) {
                                        items(20) { i ->
                                            Box(Modifier.fillMaxWidth().height(MuseIconSizes.touchTarget)
                                                .clickable { taps++ }.testTag("message-$i")) {
                                                Text("Synthetic historical message $i", Modifier.align(Alignment.Center))
                                            }
                                        }
                                    }
                                    if (installedPlacement == Placement.OVERLAY) {
                                        ChatStatusAnchor(
                                            session.value, switching.value, presentation(),
                                            if (jump.value) ({ jumps++ }) else null,
                                            modifier = Modifier.align(Alignment.TopCenter)
                                                .padding(top = padding.calculateTopPadding()),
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
        assertTrue(last.top > first)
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
        line(activity.detail).assertIsDisplayed()
        assertEquals(scrolled, rect("message-6"))
        assertEquals(anchor, compose.runOnIdle { list.firstVisibleItemIndex to list.firstVisibleItemScrollOffset })
        val button = compose.onNodeWithContentDescription(compose.activity.getString(R.string.chat_scroll_to_bottom_cd))
        assertTrue(button.fetchSemanticsNode().boundsInRoot.top >= title.bottom)
        button.performTouchInput { click() }
        compose.runOnIdle { assertEquals(1, jumps) }
    }

    @Test
    fun idleHeaderDoesNotReserveTheFixedStatusStrip() {
        show(ChatSurface.FULL, placement = Placement.ORIGINAL)
        val original = rect("message-0")
        saveFrame("01-original-idle")
        compose.runOnIdle { placementState.value = Placement.FIXED }
        val fixed = rect("message-0")
        saveFrame("02-fixed-idle")
        compose.runOnIdle { placementState.value = Placement.OVERLAY }
        val overlay = rect("message-0")
        saveFrame("03-overlay-idle")
        assertTrue("Original $original fixed $fixed overlay $overlay", fixed.top - original.top >= 48f)
        assertEquals(original, overlay)
        val originalTitle = rect("title")
        compose.runOnIdle { statuses.value = listOf(activity, thinking) }
        assertEquals(originalTitle, rect("title"))
        assertEquals(overlay, rect("message-0"))
        saveFrame("04-overlay-two-statuses")
        compose.runOnIdle {
            list.requestScrollToItem(5, 12)
            jump.value = true
        }
        saveFrame("05-overlay-scrolled-with-jump")
        val output = System.getenv("MULIN_CHAT152_EVIDENCE") ?: return
        File(output, "ChatStatusAnchorTest/layout.tsv").writeText(
            "layout\tfirstMessageTopPx\noriginal\t${original.top}\nfixed\t${fixed.top}\noverlay\t${overlay.top}\n",
        )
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
        assertTrue(bounds.top >= rect("title").bottom)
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
