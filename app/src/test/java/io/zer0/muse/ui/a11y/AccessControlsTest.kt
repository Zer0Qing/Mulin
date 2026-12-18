package io.zer0.muse.ui.a11y

import android.app.Application
import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import io.zer0.muse.R
import io.zer0.muse.ui.chat.annotationRegion
import io.zer0.muse.ui.common.form.MuseSlider
import io.zer0.muse.ui.common.form.sliderAdjustment
import io.zer0.muse.ui.common.form.voiceControlKeys
import io.zer0.muse.ui.markdown.MarkdownText
import io.zer0.muse.ui.markdown.rememberChatLinkConsent
import io.zer0.muse.ui.memory.MemoryGraphNode
import io.zer0.muse.ui.memory.MemoryGraphView
import io.zer0.muse.ui.memory.MemoryGraphViewModel
import io.zer0.muse.ui.onboarding.PaperRow
import io.zer0.muse.ui.screen.SensitiveSourceSwitches
import io.zer0.muse.ui.stats.HourlyDistributionCard
import io.zer0.muse.ui.taskcard.TaskCard
import io.zer0.muse.ui.taskcard.TaskCardData
import io.zer0.muse.ui.taskcard.TaskCardPhase
import io.zer0.muse.ui.taskcard.TaskStep
import io.zer0.muse.ui.taskcard.TaskStepStatus
import io.zer0.muse.ui.theme.MuseTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "en-w420dp-h900dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AccessControlsTest {
    @get:Rule val compose = createComposeRule()
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun discreteProgressOnlyCommitsChangesAndMirrorsHorizontalKeys() {
        var current by mutableStateOf(50f)
        val commits = mutableListOf<Float>()
        compose.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                MuseTheme(darkTheme = false) {
                    MuseSlider(
                        value = current,
                        valueRange = 10f..100f,
                        steps = 17,
                        accessibilityLabel = "Probability",
                        onValueChange = { current = it },
                        onValueChangeFinished = { commits.add(current) },
                    )
                }
            }
        }
        val slider = compose.onNodeWithContentDescription("Probability")
        slider.performSemanticsAction(SemanticsActions.SetProgress) { assertFalse(it(51f)) }
        slider.performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(56f)) }
        slider.performSemanticsAction(SemanticsActions.RequestFocus)
        slider.performKeyInput { pressKey(Key.DirectionRight) }
        slider.performKeyInput { pressKey(Key.MoveHome) }
        slider.performKeyInput { pressKey(Key.MoveEnd) }
        compose.runOnIdle { assertEquals(listOf(55f, 50f, 10f, 100f), commits) }
        assertNull(sliderAdjustment(50f, Float.NaN, 10f..100f, 17))
        assertNull(sliderAdjustment(0f, 1f, 0f..0f, 0))
        assertEquals(45f, sliderAdjustment(30f, 46f, 30f..1440f, 93))
        assertEquals(1.237f, sliderAdjustment(1f, 1.237f, 0.8f..1.6f, 0))
    }

    @Test
    fun duplicateSourceNamesStillToggleTheCorrectPackage() {
        var unlocked by mutableStateOf(emptySet<String>())
        compose.setContent {
            MuseTheme(darkTheme = false) {
                Column {
                    SensitiveSourceSwitches(mapOf("one" to "Mail", "two" to "Mail"), unlocked) { pkg, checked ->
                        unlocked = if (checked) unlocked + pkg else unlocked - pkg
                    }
                }
            }
        }
        val two = compose.onNodeWithContentDescription("Mail (two)")
        two.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))
            .assertIsOff().performClick().assertIsOn()
        compose.onNodeWithContentDescription("Mail (one)").assertIsOff()
        assertEquals(setOf("two"), unlocked)
        two.performClick().assertIsOff()
        assertTrue(unlocked.isEmpty())
    }

    @Test
    fun retryNamesIdentifyStepOrAllAndStopIsSeparate() {
        val calls = mutableListOf<String>()
        var phase by mutableStateOf(TaskCardPhase.EXECUTING)
        val failed = listOf("first", "second").map { TaskStep(it, "Step $it", status = TaskStepStatus.FAILED) }
        compose.setContent {
            MuseTheme(darkTheme = false) {
                TaskCard(
                    TaskCardData("id", "Test", failed, phase = phase, isExpanded = true),
                    onRetryStep = { calls.add(it) },
                    onCancel = { calls.add("stop") },
                )
            }
        }
        fun click(label: String) {
            compose.onNodeWithContentDescription(label)
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)).performClick()
        }
        click(context.getString(R.string.chat_stop_generation_cd))
        compose.runOnIdle { phase = TaskCardPhase.DONE }
        click(context.getString(R.string.access_retry_step, "Step second"))
        click(context.getString(R.string.access_retry_all))
        assertEquals(listOf("stop", "second", "ALL_FAILED"), calls)
    }

    @Test
    fun nodeListCanChooseBothEndsWithoutTouchingCanvas() {
        val nodes = listOf("Alpha", "Beta").mapIndexed { index, title ->
            MemoryGraphNode(index + 1L, title, "other", 1, 1f, false, false)
        }
        val edges = mutableListOf<Triple<Long, Long, String>>()
        compose.setContent {
            MuseTheme(darkTheme = false) {
                MemoryGraphView(
                    state = MemoryGraphViewModel.GraphState(nodes = nodes),
                    onManualLink = { a, b, type -> edges.add(Triple(a.factId, b.factId, type)) },
                )
            }
        }
        val inSheet = hasAnyAncestor(isDialog())
        val picker = compose.onNode(hasScrollToIndexAction() and inSheet)
        fun openPicker() {
            compose.onNode(hasText(context.getString(R.string.memory_graph_browse_nodes)) and hasClickAction())
                .assertIsDisplayed().performClick()
        }
        fun row(title: String) = hasText(title) and hasClickAction() and inSheet
        fun choose(title: String) {
            picker.performScrollToNode(row(title))
            compose.onNode(row(title)).assertIsDisplayed().performClick()
        }

        openPicker()
        choose("Alpha")
        openPicker()
        choose("Alpha")
        compose.onNode(hasContentDescription(context.getString(R.string.settings_mcp_more)) and inSheet)
            .assertIsDisplayed().performClick()
        compose.onNode(
            hasText(context.getString(R.string.memory_constellation_action_link)) and
                hasClickAction() and hasAnyAncestor(isPopup()),
        ).assertIsDisplayed().performClick()

        openPicker()
        compose.onNodeWithText(context.getString(R.string.ui106_graph_pick_target)).assertIsDisplayed()
        compose.onNode(row("Alpha")).assertDoesNotExist()
        compose.onNodeWithText(context.getString(R.string.memory_graph_link_type_title)).assertDoesNotExist()
        assertTrue(edges.isEmpty())
        choose("Beta")
        compose.onNodeWithText(context.getString(R.string.memory_graph_link_type_related))
            .assertIsDisplayed().performClick()
        assertEquals(listOf(Triple(1L, 2L, "related_to")), edges)
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun voiceKeysActivateOnceAndEscapeCancelsWithoutSending() {
        val events = mutableListOf<String>()
        compose.setContent {
            Box(
                Modifier.testTag("voice").size(56.dp).voiceControlKeys(
                    activate = { events.add("activate") },
                    cancel = { events.add("cancel") },
                ),
            )
        }
        val control = compose.onNodeWithTag("voice")
        control.performSemanticsAction(SemanticsActions.RequestFocus)
        control.performKeyInput { pressKey(Key.Enter) }
        control.performKeyInput { pressKey(Key.Escape) }
        compose.runOnIdle { assertEquals(listOf("activate", "cancel"), events) }
    }

    @Test
    fun consentIsClearedOnChatSwitchIncludingBackToFirstChat() {
        var id by mutableStateOf("first")
        var current: MutableState<Boolean>? = null
        compose.setContent { current = rememberChatLinkConsent(id) }
        compose.runOnIdle {
            checkNotNull(current).value = true
            id = "second"
        }
        compose.runOnIdle {
            assertFalse(checkNotNull(current).value)
            id = "first"
        }
        compose.runOnIdle { assertFalse(checkNotNull(current).value) }
    }

    @Test
    fun selectedLanguageAndFormattedReceiptsUseUiResources() {
        compose.setContent {
            MuseTheme(darkTheme = false) { PaperRow("English", onClick = {}, enabled = true, isSelected = true) }
        }
        compose.onNodeWithText("English").assertIsSelected()
        assertFalse(context.getString(R.string.settings_rag_onnx_picked).contains("%"))
        val receipt = context.getString(R.string.access_terminal_receipt, "demo", "50%")
        assertTrue(receipt.contains("Command: demo"))
        assertTrue(receipt.endsWith("50%"))
    }

    @Test
    fun separateMarkdownLinksKeepConfirmationAfterCopy() {
        compose.setContent {
            MuseTheme(darkTheme = false) {
                MarkdownText("[First](https://one.invalid) and [Second](https://two.invalid)")
            }
        }
        val layout = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText("First and Second")
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { assertTrue(it(layout)) }
        val text = layout.single().layoutInput.text
        val links = text.getLinkAnnotations(0, text.length)
        assertEquals(2, links.size)
        fun activate(index: Int) {
            val link = links[index].item
            compose.runOnIdle { checkNotNull(link.linkInteractionListener).onClick(link) }
        }
        activate(0)
        compose.onNodeWithText("https://one.invalid").assertExists()
        compose.onNodeWithText(context.getString(R.string.access_skip_links)).performClick().assertIsOn()
        compose.onNodeWithText(context.getString(R.string.markdown_open_link_confirm_copy)).performClick()
        activate(1)
        compose.onNodeWithText("https://two.invalid").assertExists()
        compose.onNodeWithText(context.getString(R.string.access_skip_links)).assertIsOff()
    }

    @Test
    fun rtlHourlyLabelsFollowCanvasAndExposeCounts() {
        compose.setContent {
            MuseTheme(darkTheme = false) {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    HourlyDistributionCard(listOf(7))
                }
            }
        }
        val midnight = compose.onNodeWithText("0h").fetchSemanticsNode().boundsInRoot
        val late = compose.onNodeWithText("23h").fetchSemanticsNode().boundsInRoot
        assertTrue(midnight.left < late.left)
        val first = context.getString(R.string.stats_tooltip_messages, "0:00", 7)
        compose.onNodeWithContentDescription(first, substring = true).assertExists()
    }

    @Test
    fun framesAreClosedAndInsideTheImageEvenAtTheCorners() {
        for (x in listOf(0f, 50f, 100f)) for (y in listOf(0f, 50f, 100f)) {
            val points = annotationRegion(x, y)
            assertEquals(5, points.size)
            assertEquals(points.first(), points.last())
            assertTrue(points.all { it.x in 0f..1f && it.y in 0f..1f })
            assertEquals(4, points.distinct().size)
        }
    }
}
