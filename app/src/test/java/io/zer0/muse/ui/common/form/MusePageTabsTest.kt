package io.zer0.muse.ui.common.form

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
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
@Config(sdk = [33])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MusePageTabsTest {
    @get:Rule
    val compose = createComposeRule()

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
