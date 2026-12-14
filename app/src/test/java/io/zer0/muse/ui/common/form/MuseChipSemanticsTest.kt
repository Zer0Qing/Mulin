package io.zer0.muse.ui.common.form

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import io.zer0.muse.R
import io.zer0.muse.ui.memory.MemoryActiveFiltersRow
import io.zer0.muse.ui.theme.MuseTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MuseChipSemanticsTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun singleChoiceAndIndependentCheckboxExposeTheirOwnState() {
        var choice by mutableStateOf("All")
        var firstTag by mutableStateOf(false)
        var secondTag by mutableStateOf(true)
        compose.setContent {
            MuseTheme {
                Column {
                    Column(Modifier.selectableGroup()) {
                        listOf("All", "Unsorted").forEach { label ->
                            MuseChip(choice == label, { choice = label }, label, chipRole = MuseChipRole.RadioButton)
                        }
                    }
                    MuseChip(firstTag, { firstTag = !firstTag }, "First tag")
                    MuseChip(secondTag, { secondTag = !secondTag }, "Second tag")
                }
            }
        }

        compose.onNodeWithText("All").assert(role(Role.RadioButton)).assertIsSelected()
        compose.onNodeWithText("Unsorted").performClick().assertIsSelected()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.ToggleableState))
        compose.onNodeWithText("All").assertIsNotSelected()
        val first = compose.onNodeWithText("First tag")
        first.assert(role(Role.Checkbox)).assertIsOff().performClick()
        first.assertIsOn().assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Selected))
        compose.onNodeWithText("Second tag").assertIsOn()
    }

    @Test
    fun clearFiltersAreButtonsEvenWhenTheChipIsHighlighted() {
        val clearAllLabel = compose.activity.getString(R.string.memory_hub_filter_clear_all)
        val calls = mutableListOf<String>()
        compose.setContent {
            MuseTheme {
                MemoryActiveFiltersRow(
                    scopeLabel = "Assistant",
                    spaceLabel = null,
                    importance = null,
                    timeRange = null,
                    onClearScope = { calls += "scope" },
                    onClearSpace = {},
                    onClearImportance = {},
                    onClearTimeRange = {},
                    onClearAll = { calls += "all" },
                )
            }
        }

        listOf("Assistant ×", clearAllLabel).forEach { label ->
            compose.onNodeWithText(label)
                .assert(role(Role.Button))
                .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Selected))
                .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.ToggleableState))
                .performClick()
        }
        compose.runOnIdle { assertEquals(listOf("scope", "all"), calls) }
    }

    private fun role(role: Role) = SemanticsMatcher.expectValue(SemanticsProperties.Role, role)
}
