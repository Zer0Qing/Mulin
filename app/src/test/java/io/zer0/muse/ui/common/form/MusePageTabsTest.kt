package io.zer0.muse.ui.common.form

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MuseSpacing
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.roundToInt

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MusePageTabsTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val tabRole = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)

    @Test
    fun clickChangesTheSelectedTabAndItsContent() {
        compose.setContent {
            MaterialTheme {
                var selected by remember { mutableIntStateOf(0) }
                val labels = listOf("Memories", "Constellation", "Groups")
                Column {
                    MusePageTabs(labels, selected, { selected = it })
                    Text("Showing ${labels[selected]}")
                }
            }
        }

        compose.onNode(tabRole and hasText("Memories")).assertIsSelected()
        compose.onNode(tabRole and hasText("Groups")).assertIsNotSelected().performClick()
        compose.onNode(tabRole and hasText("Groups")).assertIsSelected()
        compose.onNode(tabRole and hasText("Memories")).assertIsNotSelected()
        compose.onNodeWithText("Showing Groups").assertIsDisplayed()
    }

    @Test
    fun externalSelectionRevealsTheFullLongLabelAtDoubleFontScale() {
        val selected = mutableIntStateOf(0)
        val label = "Long-term assistant preferences"
        val labels = listOf("Follow-up", "Spaces", "Automation", "Assistants", label)
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 2f)) {
                    Box(Modifier.width(224.dp)) {
                        MusePageTabs(labels, selected.intValue, { selected.intValue = it })
                    }
                }
            }
        }

        compose.runOnIdle { selected.intValue = labels.lastIndex }
        val tab = compose.onNode(tabRole and hasText(label)).assertIsSelected().assertIsDisplayed()
        val node = tab.fetchSemanticsNode()
        assertEquals(node.size.width.toFloat(), node.boundsInRoot.width, 1f)
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(label, useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        val layout = layouts.single()
        assertTrue(layout.lineCount > 1)
        assertFalse(layout.hasVisualOverflow)
    }

    @Test
    fun widerEarlierLabelKeepsTheSelectedTabFullyVisible() {
        val firstLabel = mutableStateOf("All")
        val selectedLabel = "Experience library"
        compose.setContent {
            MaterialTheme {
                Box(Modifier.width(224.dp)) {
                    MusePageTabs(listOf(firstLabel.value, "Conversation summaries", selectedLabel), 2, {})
                }
            }
        }

        val tab = compose.onNode(tabRole and hasText(selectedLabel))
        val before = tab.assertIsSelected().assertIsDisplayed().fetchSemanticsNode()
        assertEquals(before.size.width.toFloat(), before.boundsInRoot.width, 1f)

        compose.runOnIdle { firstLabel.value = "All saved memories and conversation summaries" }

        val after = tab.assertIsSelected().assertIsDisplayed().fetchSemanticsNode()
        assertEquals(after.size.width.toFloat(), after.boundsInRoot.width, 1f)
    }

    @Test
    fun indicatorTravelsAsSelectionReversesAcrossUnequalTabsInRtl() {
        val selected = mutableIntStateOf(0)
        compose.mainClock.autoAdvance = false
        compose.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                MaterialTheme(colorScheme = lightColorScheme(primary = Color.Black, background = Color.White)) {
                    Box(Modifier.width(320.dp).background(Color.White).testTag("tabs")) {
                        MusePageTabs(listOf("A", "Longer tab", "End"), selected.intValue, { selected.intValue = it })
                    }
                }
            }
        }

        compose.mainClock.advanceTimeBy(64)
        val start = indicatorCenter()
        val endTab = compose.onNode(tabRole and hasText("End"))
        val end = endTab.fetchSemanticsNode().boundsInRoot.center.x
        selectTabOnPausedClock(endTab)
        compose.mainClock.advanceTimeBy(64)
        val outbound = indicatorCenter()
        assertTrue("Outbound line center $outbound lies between $start and $end", outbound < start && outbound > end)

        selectTabOnPausedClock(compose.onNode(tabRole and hasText("A")))
        val interrupted = indicatorCenter()
        assertTrue("Reversal starts between the two tabs", interrupted < start && interrupted > end)
        compose.mainClock.advanceTimeBy(96)
        val inbound = indicatorCenter()
        assertTrue("Inbound line center $inbound moves from $interrupted toward $start", inbound > interrupted && inbound < start)

        compose.mainClock.advanceTimeBy(280)
        assertEquals(start.toDouble(), indicatorCenter().toDouble(), 1.0)
    }

    @Test
    fun reducedMotionDrawsTheSelectedIndicatorWithoutWaitingForAnimation() {
        val selected = mutableIntStateOf(0)
        compose.setContent {
            MuseMotion.WithAnimatorScale(0f) {
                MaterialTheme(colorScheme = lightColorScheme(primary = Color.Black, background = Color.White)) {
                    Box(Modifier.background(Color.White).testTag("tabs")) {
                        MusePageTabs(listOf("First", "Second"), selected.intValue, { selected.intValue = it })
                    }
                }
            }
        }

        compose.mainClock.autoAdvance = false
        val secondTab = compose.onNode(tabRole and hasText("Second"))
        selectTabOnPausedClock(secondTab)
        val second = secondTab.fetchSemanticsNode()
        assertEquals(second.boundsInRoot.center.x.toDouble(), indicatorCenter().toDouble(), 2.0)
    }

    @Test
    fun twoPageIndicatorTracksTheGestureInBothDirectionsAndSettlesWithThePage() {
        val pagePosition = mutableStateOf<Float?>(null)
        compose.setContent {
            MaterialTheme(colorScheme = lightColorScheme(primary = Color.Black)) {
                Box(Modifier.width(320.dp).background(Color.White).testTag("tabs")) {
                    MuseTwoPageTabs("First", "Second", selectedIndex = 0, onSelect = {}, pagePosition = pagePosition.value)
                }
            }
        }

        val start = indicatorCenter(Dp.Hairline)
        compose.runOnIdle { pagePosition.value = 0.7f }
        val outbound = indicatorCenter(Dp.Hairline)
        assertTrue(outbound > start)
        compose.runOnIdle { pagePosition.value = 0.2f }
        val inbound = indicatorCenter(Dp.Hairline)
        assertTrue(inbound > start && inbound < outbound)
        compose.runOnIdle { pagePosition.value = null }
        assertEquals(start.toDouble(), indicatorCenter(Dp.Hairline).toDouble(), 1.0)
    }

    private fun selectTabOnPausedClock(tab: SemanticsNodeInteraction) {
        tab.performClick()
        compose.runOnIdle { Snapshot.sendApplyNotifications() }
        compose.waitUntil {
            compose.mainClock.advanceTimeByFrame()
            tab.fetchSemanticsNode().config[SemanticsProperties.Selected]
        }
    }

    private fun indicatorCenter(bottomGap: Dp = MuseSpacing.xs): Float {
        val bounds = compose.onNodeWithTag("tabs").fetchSemanticsNode().boundsInRoot
        val lineInset = with(compose.density) { bottomGap.roundToPx() + MuseSpacing.xxs.roundToPx() / 2 }
        val y = bounds.bottom.roundToInt() - lineInset
        val content = compose.activity.findViewById<View>(android.R.id.content)
        return compose.runOnIdle {
            val pixels = Bitmap.createBitmap(content.width, content.height, Bitmap.Config.ARGB_8888)
            try {
                content.draw(Canvas(pixels))
                val linePixels = (bounds.left.roundToInt() until bounds.right.roundToInt())
                    .filter { x -> pixels.getPixel(x, y) == android.graphics.Color.BLACK }
                assertTrue("The short line should be visible", linePixels.isNotEmpty())
                assertEquals(linePixels.last() - linePixels.first() + 1, linePixels.size)
                linePixels.average().toFloat()
            } finally {
                pixels.recycle()
            }
        }
    }

    @Test
    fun disabledTabsKeepTheirRoleAndSelection() {
        compose.setContent {
            MaterialTheme {
                MusePageTabs(listOf("Sessions", "Messages"), 1, {}, enabled = false)
            }
        }

        compose.onNodeWithText("Messages").assert(tabRole).assertIsNotEnabled().assertIsSelected()
        compose.onNodeWithText("Sessions").assert(tabRole).assertIsNotEnabled().assertIsNotSelected()
    }
}
