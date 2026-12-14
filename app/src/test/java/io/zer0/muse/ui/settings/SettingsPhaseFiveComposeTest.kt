package io.zer0.muse.ui.settings

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.Density
import androidx.test.core.app.ApplicationProvider
import io.zer0.muse.R
import io.zer0.muse.ui.common.form.MuseDropdown
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.settings.PresetThemePicker
import io.zer0.muse.ui.common.settings.SettingsSegmentedRow
import io.zer0.muse.ui.common.settings.SettingsSliderRow
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w320dp-h680dp-xhdpi")
class SettingsPhaseFiveComposeTest {
    @get:Rule
    val compose = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    @Config(qualifiers = "en-w320dp-h680dp-xhdpi")
    fun v4AccentPickerShowsAllEnglishNamesAndSelectsTheMatchingTheme() {
        var selected by mutableStateOf("mono")
        compose.setContent {
            MuseTheme(themeId = selected) {
                PresetThemePicker(selectedThemeId = selected, onSelect = { selected = it })
            }
        }
        listOf(
            "Ink" to "mono",
            "Forest" to "forest",
            "Slate" to "slate",
            "Amber" to "amber",
            "Plum" to "mulin.v4.plum",
            "Terracotta" to "mulin.v4.terracotta",
        ).forEach { (label, id) ->
            compose.onNodeWithText(label).assertIsDisplayed().performClick().assertIsSelected()
            compose.runOnIdle { assertEquals(id, selected) }
        }
    }

    @Test
    @Config(qualifiers = "zh-rCN-w320dp-h680dp-xhdpi")
    fun v4AccentPickerShowsTheApprovedChineseNames() {
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) {
                MuseTheme(darkTheme = true, fontSizeScale = "1.6") {
                    CardGroup(modifier = Modifier.testTag("palette")) {
                        content {
                            PresetThemePicker(
                                selectedThemeId = "mulin.v4.terracotta",
                                modifier = Modifier.padding(MusePaddings.cardInner),
                                onSelect = {},
                            )
                        }
                    }
                }
            }
        }
        listOf("纯墨", "森木", "岩蓝", "暖珀", "烟梅", "陶红").forEach { label ->
            compose.onNodeWithText(label).assertIsDisplayed()
        }
        val palette = compose.onNodeWithTag("palette").getUnclippedBoundsInRoot()
        val last = compose.onNodeWithText("陶红").assertIsSelected().getUnclippedBoundsInRoot()
        assertTrue(last.left > palette.left && last.right < palette.right && last.bottom < palette.bottom)
    }

    @Test
    fun lastChoiceInTallDropdownCanScrollClearOfTheBottomAndBeSelected() {
        var selected by mutableStateOf("1")
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) {
                MuseTheme {
                    MuseDropdown(
                        value = selected,
                        onValueChange = { selected = it },
                        label = "Options",
                        options = (1..16).map { it.toString() to "Option $it" },
                    )
                }
            }
        }
        compose.onNodeWithText("Option 1").performClick()
        compose.onNode(isPopup()).assertExists()
        compose.onNodeWithText("Option 16").performScrollTo().assertIsDisplayed().performClick()
        compose.onNodeWithText("Option 16").assertIsDisplayed()
        compose.runOnIdle { assertEquals("16", selected) }
        compose.onNode(isPopup()).assertDoesNotExist()
    }

    @Test
    fun dropdownClosesAndDisablesWhenOptionsDisappear() {
        var choices by mutableStateOf(listOf("1" to "First", "2" to "Second"))
        compose.setContent {
            MuseTheme {
                MuseDropdown(
                    value = "",
                    onValueChange = { error("Changing availability must not select a value") },
                    label = "Options",
                    options = choices,
                )
            }
        }
        compose.onNodeWithText("Options").performClick()
        compose.onNodeWithText("Second").assertIsDisplayed()
        compose.runOnIdle { choices = emptyList() }
        compose.onNodeWithText("Options").assertIsNotEnabled()
        compose.onNode(isPopup()).assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "en-w320dp-h680dp-xhdpi")
    fun interfaceFontSliderKeepsOldScaleAndPersistsAnIntermediateValue() {
        var wire by mutableStateOf("large")
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.5f)) {
                MuseTheme(fontSizeScale = wire) {
                    InterfaceFontSizeSection(wire) { wire = it }
                }
            }
        }
        compose.onNodeWithText("115%").assertIsDisplayed()
        val slider = compose.onNodeWithContentDescription(text(R.string.settings_theme_font_size))
        slider.performSemanticsAction(SemanticsActions.SetProgress) { change -> change(1.237f) }
        compose.runOnIdle { assertEquals(1.237f, wire.toFloat(), 0.001f) }
        compose.onNodeWithText(text(R.string.settings_font_reset_size)).performClick()
        compose.runOnIdle { assertEquals(1f, wire.toFloat(), 0.001f) }
    }

    @Test
    fun darkCompactFormKeepsDraftAfterCancelAndSavesFromToolbar() {
        var stored = ""
        var dismissals = 0
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.5f)) {
                MuseTheme(darkTheme = true) {
                    var draft by remember { mutableStateOf("") }
                    var saved by remember { mutableStateOf("") }
                    SettingsFormScaffold(
                        title = "Proxy",
                        dirty = draft != saved,
                        saveEnabled = draft.isNotBlank(),
                        onSave = {
                            saved = draft
                            stored = draft
                        },
                        onDismiss = { dismissals++ },
                    ) {
                        item("fields") {
                            CardGroup {
                                content {
                                    MuseTextField(value = draft, onValueChange = { draft = it }, label = { Text("Host label") })
                                }
                            }
                        }
                    }
                }
            }
        }
        compose.onNodeWithText(text(R.string.common_save)).assertIsNotEnabled()
        compose.onNode(hasSetTextAction(), useUnmergedTree = true).performTextInput("local draft")
        compose.onNodeWithContentDescription(text(R.string.action_back)).performClick()
        compose.onNodeWithText(text(R.string.settings_unsaved_changes_title)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.common_cancel)).performClick()
        compose.onNodeWithText("local draft", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.common_save)).performClick()
        compose.onNodeWithContentDescription(text(R.string.action_back)).performClick()
        compose.onNodeWithText(text(R.string.settings_unsaved_changes_title)).assertDoesNotExist()
        compose.runOnIdle {
            assertEquals("local draft", stored)
            assertEquals(1, dismissals)
        }
    }

    @Test
    fun lightCompactOptionsOpenSelectorAndNumericInputRejectsInvalidValues() {
        var choice = 0
        var numeric = 5f
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.5f)) {
                MuseTheme(darkTheme = false) {
                    Column {
                        CardGroup {
                            content {
                                var selected by remember { mutableStateOf(0) }
                                SettingsSegmentedRow(
                                    title = "Response style",
                                    options = listOf("Concise", "Balanced", "Detailed", "Extended"),
                                    selectedIndex = selected,
                                    onSelectedChange = {
                                        selected = it
                                        choice = it
                                    },
                                )
                            }
                            content {
                                var value by remember { mutableStateOf(5f) }
                                SettingsSliderRow(
                                    title = "Length",
                                    value = value,
                                    valueRange = 1f..10f,
                                    steps = 8,
                                    valueText = value.toInt().toString(),
                                    onValueChange = {
                                        value = it
                                        numeric = it
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
        compose.onNodeWithText("Concise").performClick()
        compose.onNodeWithText("Extended").performClick()
        compose.onNodeWithText("Extended").assertIsDisplayed()

        compose.onNodeWithText("5").performClick()
        compose.onNodeWithText(text(R.string.settings_slider_input_hint)).assertIsDisplayed()
        val input = compose.onNode(hasSetTextAction(), useUnmergedTree = true)
        input.performTextClearance()
        input.performTextInput("99")
        compose.onNodeWithText(text(R.string.settings_slider_input_confirm)).assertIsNotEnabled()
        input.performTextClearance()
        input.performTextInput("7")
        compose.onNodeWithText(text(R.string.settings_slider_input_confirm)).performClick()
        compose.onNodeWithText("7").assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(3, choice)
            assertEquals(7f, numeric, 0f)
        }
    }

    private fun text(resId: Int) = context.getString(resId)
}
