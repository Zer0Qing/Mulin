package io.zer0.muse.ui.common

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.test.swipeUp
import io.mockk.mockk
import io.zer0.muse.R
import io.zer0.muse.data.BriefingConversations
import io.zer0.muse.data.DailyBriefingRecord
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MuseTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class, qualifiers = "en-w390dp-h760dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DailyPaperInteractionTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val selectedByMenu = mutableListOf<String>()
    private val entries = listOf(
        DailyBriefingRecord("2026-12-14", "Morning notes", read = true),
        DailyBriefingRecord("2026-12-13", "Reading list", read = true),
        DailyBriefingRecord("2026-12-12", "Trip outline", read = true),
    )

    private fun render(
        pages: List<DailyBriefingRecord>,
        animatorScale: Float = 1f,
        refresh: (() -> Unit)? = null,
        switch: (() -> Unit)? = null,
    ) {
        val conversations = mockk<BriefingConversations>()
        val settings = mockk<SettingsRepository>()
        compose.setContent {
            MuseTheme {
                MuseMotion.WithAnimatorScale(animatorScale) {
                    DailyBriefingPaperReader(
                        entries = pages,
                        conversations = conversations,
                        settings = settings,
                        space = "default",
                        modalOpen = false,
                        onRefreshBriefing = refresh,
                        onSwitchToFeed = switch,
                        actions = { entry ->
                            BriefingRecordActions(
                                onMenu = { selectedByMenu.add(entry.date) },
                                onPreview = { it() },
                                onOpenSource = { error("Unexpected source navigation") },
                            )
                        },
                        modifier = Modifier.testTag("papers"),
                    )
                }
            }
        }
    }

    @Test
    fun turnOverAndReturnKeepsTheMenuOnTheTopPaper() {
        render(entries)
        val papers = compose.onNodeWithTag("papers")
        compose.onNodeWithText(entries.first().text).assertIsDisplayed()
        papers.performTouchInput { swipeLeft() }
        compose.onNodeWithText(entries[1].text).assertIsDisplayed()
        papers.performTouchInput { longClick() }
        papers.performTouchInput { swipeRight() }
        compose.onNodeWithText(entries.first().text).assertIsDisplayed()
        papers.performTouchInput { longClick() }
        compose.runOnIdle { assertEquals(listOf("2026-12-13", "2026-12-14"), selectedByMenu) }
    }

    @Test
    fun verticalReadingAndAccessibilityNavigationRespectTheEndsOfTheStack() {
        val longStory = (1..60).joinToString("\n") { "Paragraph $it" }
        render(listOf(entries[0].copy(text = longStory), entries[1]))
        compose.onNodeWithTag("papers").performTouchInput { swipeUp() }
        val scrolled = compose.onNode(hasScrollAction()).fetchSemanticsNode()
            .config[SemanticsProperties.VerticalScrollAxisRange].value()
        assertTrue(scrolled > 0f)
        val first = compose.activity.getString(R.string.mu316_dailyui_page, 1, 2)
        val next = compose.onNodeWithText(first).assertIsDisplayed().fetchSemanticsNode()
            .config[SemanticsActions.CustomActions].single()
        assertEquals(compose.activity.getString(R.string.mu316_dailyui_next), next.label)
        compose.runOnIdle { assertTrue(next.action()) }
        compose.onNodeWithText(entries[1].text).assertIsDisplayed()
        val second = compose.activity.getString(R.string.mu316_dailyui_page, 2, 2)
        val previous = compose.onNodeWithText(second).fetchSemanticsNode()
            .config[SemanticsActions.CustomActions].single()
        assertEquals(compose.activity.getString(R.string.mu316_dailyui_previous), previous.label)
        compose.runOnIdle { assertTrue(previous.action()) }
        compose.onNodeWithText(first).assertIsDisplayed()
        val restored = compose.onNode(hasScrollAction()).fetchSemanticsNode()
            .config[SemanticsProperties.VerticalScrollAxisRange].value()
        assertEquals(scrolled, restored, 0f)
    }

    @Test
    fun reducedMotionTurnsInBothDirectionsWithOnlyTheSelectedStoryExposed() {
        render(entries, animatorScale = 0f)
        val papers = compose.onNodeWithTag("papers")
        papers.performTouchInput { swipeLeft() }
        compose.onNodeWithText(entries[1].text).assertIsDisplayed()
        compose.onNodeWithText(entries[0].text).assertDoesNotExist()
        papers.performTouchInput { swipeLeft() }
        compose.onNodeWithText(entries[2].text).assertIsDisplayed()
        compose.onNodeWithText(entries[1].text).assertDoesNotExist()
        papers.performTouchInput { swipeRight() }
        compose.onNodeWithText(entries[1].text).assertIsDisplayed()
        papers.performTouchInput { longClick() }
        compose.runOnIdle { assertEquals(listOf(entries[1].date), selectedByMenu) }
    }

    @Test fun finaleActionsBelongToTheSettledPaperOnly() {
        var checked = 0
        var switched = 0
        render(entries.take(1), refresh = { checked++ }, switch = { switched++ })
        val refresh = compose.activity.getString(R.string.briefing_paper_refresh_cta)
        val feed = compose.activity.getString(R.string.briefing_paper_switch_to_feed)
        compose.onNodeWithText(feed).assertDoesNotExist()
        compose.onNodeWithText(refresh).assertDoesNotExist()
        compose.onNodeWithTag("papers").performTouchInput { swipeLeft() }
        compose.onNodeWithText(refresh).performClick()
        compose.onNodeWithText(feed).performClick()
        compose.runOnIdle {
            assertEquals(1, checked)
            assertEquals(1, switched)
        }
        compose.onNodeWithTag("papers").performTouchInput { swipeRight() }
        compose.onNodeWithText(feed).assertDoesNotExist()
        compose.onNodeWithText(refresh).assertDoesNotExist()
    }
}
