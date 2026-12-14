package io.zer0.muse.ui.common.form

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import io.zer0.muse.R
import io.zer0.muse.ui.settings.Ui106SearchLimit
import io.zer0.muse.ui.theme.MuseTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class, qualifiers = "zh-rCN-w390dp-h840dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MuseFormControlsTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun searchFieldAcceptsInputFromTheLeadingAreaAndRestoresItsPlaceholderOnClear() {
        var query by mutableStateOf("")
        val placeholder = compose.activity.getString(R.string.ui106_extension_skill_search)
        val clear = compose.activity.getString(R.string.audit_log_clear_search)
        compose.setContent {
            MuseTheme {
                MuseSearchField(query, { query = it }, placeholder, modifier = Modifier.testTag("skill-search"))
            }
        }

        compose.onNodeWithText(placeholder, useUnmergedTree = true).assertIsDisplayed()
        val field = compose.onNode(hasSetTextAction())
        compose.onNodeWithTag("skill-search", useUnmergedTree = true)
            .performTouchInput { click(Offset(left + 1f, centerY)) }
        field.assertIsFocused().performTextInput("planner")
        compose.runOnIdle { assertEquals("planner", query) }
        compose.onNodeWithText(placeholder, useUnmergedTree = true).assertDoesNotExist()

        compose.onNodeWithContentDescription(clear).performClick()
        compose.runOnIdle { assertEquals("", query) }
        compose.onNodeWithText(placeholder, useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithContentDescription(clear).assertDoesNotExist()
        field.assertIsFocused().performTextInput("plan again")
        compose.runOnIdle { assertEquals("plan again", query) }
    }

    @Test
    fun dropdownClosesAndReopensWithCurrentSelectionBeforeTheEnterAnimationFinishes() {
        var value by mutableStateOf("First")
        compose.setContent {
            MuseTheme {
                MuseDropdown(value, { value = it }, "Mode", listOf("First" to "First", "Second" to "Second"))
            }
        }

        compose.mainClock.autoAdvance = false
        compose.onNodeWithText("First").performClick()
        compose.mainClock.advanceTimeByFrame()
        compose.onNode(hasText("Second") and hasAnyAncestor(isPopup())).performClick()
        compose.mainClock.advanceTimeByFrame()
        compose.onNode(isPopup()).assertDoesNotExist()

        compose.onNodeWithText("Second").performClick()
        compose.mainClock.advanceTimeByFrame()
        compose.onNode(hasText("Second") and hasAnyAncestor(isPopup())).assertIsSelected()
    }

    @Test
    fun changingSelectionWhileTheMenuIsOpenDoesNotScrollAwayFromTheUser() {
        val labels = (1..16).map { "Option $it" }
        var value by mutableStateOf(labels.first())
        compose.setContent {
            MuseTheme {
                MuseDropdown(value, { value = it }, "Mode", labels.map { it to it })
            }
        }

        compose.onNodeWithText(labels.first()).performClick()
        val last = compose.onNode(hasText(labels.last()) and hasAnyAncestor(isPopup()))
        last.performScrollTo().assertIsDisplayed()
        val before = last.getUnclippedBoundsInRoot()
        compose.runOnIdle { value = labels[1] }
        last.assertIsDisplayed()
        assertEquals(before, last.getUnclippedBoundsInRoot())
    }

    @Test
    fun propertyNameAndCurrentSelectionSurviveTheChangeFromSegmentsToDropdown() {
        val title = compose.activity.getString(R.string.ui106_files_artifact_type)
        val all = compose.activity.getString(R.string.artifact_filter_all)
        val media = compose.activity.getString(R.string.artifact_filter_media)
        val chart = compose.activity.getString(R.string.artifact_filter_chart)
        var narrow by mutableStateOf(false)
        var selected by mutableIntStateOf(0)
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, if (narrow) 1.6f else 1f)) {
                MuseTheme {
                    MusePropertyOptions(
                        title = title,
                        options = listOf(all, media, chart),
                        selectedIndex = selected,
                        onSelect = { selected = it },
                        modifier = Modifier.width(if (narrow) 280.dp else 390.dp),
                        showDropdownLabel = true,
                    )
                }
            }
        }

        val named = hasContentDescription(title)
        val radio = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton)
        val button = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)
        compose.onAllNodes(named).assertCountEquals(1)
        compose.onNode(radio and hasText(all) and hasAnyAncestor(named)).assertIsDisplayed().assertIsSelected()

        compose.runOnIdle { narrow = true }
        compose.onAllNodes(named).assertCountEquals(1)
        val trigger = compose.onNode(named and button, useUnmergedTree = true)
        trigger.assertIsDisplayed()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Text))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, all))
        val hiddenFromTalkBack = SemanticsMatcher.keyIsDefined(SemanticsProperties.HideFromAccessibility)
        val titleText = compose.onNodeWithText(title, useUnmergedTree = true).assertIsDisplayed().assert(hiddenFromTalkBack)
        val valueText = compose.onNodeWithText(all, useUnmergedTree = true).assertIsDisplayed().assert(hiddenFromTalkBack)
        val titleBounds = titleText.getUnclippedBoundsInRoot()
        val valueBounds = valueText.getUnclippedBoundsInRoot()
        assertTrue(titleBounds.right <= valueBounds.left)
        assertTrue(titleBounds.top < valueBounds.bottom && valueBounds.top < titleBounds.bottom)

        trigger.performSemanticsAction(SemanticsActions.Expand)
        val inPopup = hasAnyAncestor(isPopup())
        compose.onNode(hasText(all) and hasClickAction() and inPopup).assertIsSelected()
        trigger.performSemanticsAction(SemanticsActions.Collapse)
        compose.onNode(isPopup()).assertDoesNotExist()

        titleText.performTouchInput { click() }
        compose.onNode(hasText(media) and hasClickAction() and inPopup).performClick()
        compose.onNode(isPopup()).assertDoesNotExist()
        trigger.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, media))
        compose.runOnIdle { assertEquals(1, selected) }
    }

    @Test
    @Config(qualifiers = "en-w280dp-h840dp-mdpi")
    fun propertyDropdownWrapsALongEnglishValueAndRestoresTheSavedChoiceAtLargeText() {
        val title = compose.activity.getString(R.string.ui106_files_artifact_type)
        val all = compose.activity.getString(R.string.artifact_filter_all)
        val longOption = "Presentation export with embedded images and speaker notes"
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.6f)) {
                MuseTheme {
                    var selection by rememberSaveable { mutableIntStateOf(0) }
                    MusePropertyOptions(
                        title = title,
                        options = listOf(all, longOption),
                        selectedIndex = selection,
                        onSelect = { selection = it },
                        showDropdownLabel = true,
                    )
                }
            }
        }

        val trigger = compose.onNodeWithContentDescription(title)
        val option = compose.onNode(hasText(longOption) and hasAnyAncestor(isPopup()))
        trigger.performClick()
        option.performScrollTo().assertIsDisplayed().performClick()
        trigger.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, longOption))

        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(longOption, useUnmergedTree = true).assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { getResults -> assertTrue(getResults(layouts)) }
        val layout = layouts.single()
        assertTrue(layout.lineCount > 1)
        assertFalse(layout.hasVisualOverflow)

        restoration.emulateSavedInstanceStateRestore()
        trigger.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, longOption)).performClick()
        option.performScrollTo().assertIsSelected()
    }

    @Test
    fun choiceRowReservesTheCheckColumnAtEverySelection() {
        var selected by mutableStateOf(false)
        compose.setContent {
            MuseTheme {
                Column {
                    MuseChoiceRow(title = "Choose mode", singleLine = true, selected = selected) {
                        selected = !selected
                    }
                }
            }
        }

        val row = compose.onNodeWithText("Choose mode")
        val before = row.getUnclippedBoundsInRoot()
        row.performClick().assertIsSelected()
        assertEquals(before, row.getUnclippedBoundsInRoot())
    }

    @Test
    fun searchLimitKeepsLabelAndLegacyValueOnTheSameRowAndOpensFromTheLabel() {
        var limit by mutableIntStateOf(7)
        compose.setContent {
            MuseTheme {
                Ui106SearchLimit(R.string.settings_web_search_max_results, limit, listOf(3, 5, 8, 10)) { limit = it }
            }
        }

        val label = compose.activity.getString(R.string.settings_web_search_max_results)
        val labelNode = compose.onNodeWithText(label, useUnmergedTree = true)
        val labelBounds = labelNode.getUnclippedBoundsInRoot()
        val valueBounds = compose.onNodeWithText("7", useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue(labelBounds.right < valueBounds.left)
        assertTrue(labelBounds.top < valueBounds.bottom && valueBounds.top < labelBounds.bottom)
        labelNode.performTouchInput { click() }

        compose.onNode(hasText("7") and hasAnyAncestor(isPopup())).assertIsSelected()
        compose.onNode(hasText("10") and hasAnyAncestor(isPopup())).performClick()
        compose.runOnIdle { assertEquals(10, limit) }
        compose.onNode(isPopup()).assertDoesNotExist()
    }
}
