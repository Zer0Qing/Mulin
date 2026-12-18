package io.zer0.muse.ui.settings

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo

internal fun classicHomeTab(label: String) = hasText(label) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)

internal fun ComposeTestRule.awaitClassicHomeTab(label: String) {
    val tab = classicHomeTab(label) and isSelected()
    waitUntil(15_000) { onAllNodes(tab).fetchSemanticsNodes().size == 1 }
    onNode(tab).assertIsDisplayed()
}

// The measured labels decide whether these choices stay inline or move into a sheet.
internal fun ComposeTestRule.selectAppearanceOption(current: String, next: String, close: String) =
    checkAppearanceOption(current, close, next)

internal fun ComposeTestRule.assertAppearanceOption(current: String, close: String) = checkAppearanceOption(current, close, null)

private fun ComposeTestRule.checkAppearanceOption(current: String, close: String, next: String?) {
    val radio = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton)
    val button = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)
    val inSheet = hasAnyAncestor(isDialog())
    val trigger = hasText(current) and button and !inSheet
    val selected = hasText(current) and radio and isSelected()
    waitUntil(10_000) { onAllNodes(trigger or selected).fetchSemanticsNodes().size == 1 }
    val compact = onAllNodes(trigger).fetchSemanticsNodes().isNotEmpty()
    fun open(label: String) {
        onNode(hasText(label) and button and !inSheet).performScrollTo().assertIsDisplayed().performClick()
        waitUntil(10_000) {
            onAllNodes(hasText(label) and radio and isSelected() and inSheet).fetchSemanticsNodes().size == 1
        }
    }
    if (compact) open(current)
    if (next != null) {
        onNode(hasText(next) and radio).performScrollTo().assertIsDisplayed().performClick()
        if (compact) {
            waitUntil(10_000) {
                onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() &&
                    onAllNodes(hasText(next) and button).fetchSemanticsNodes().size == 1
            }
            open(next)
        }
    }
    val expected = hasText(next ?: current) and radio and isSelected()
    waitUntil(10_000) { onAllNodes(expected).fetchSemanticsNodes().size == 1 }
    onNode(expected).performScrollTo().assertIsDisplayed()
    if (compact) {
        onNode(hasContentDescription(close) and inSheet).performScrollTo().assertIsDisplayed().performClick()
        waitUntil(10_000) { onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() }
    }
}
