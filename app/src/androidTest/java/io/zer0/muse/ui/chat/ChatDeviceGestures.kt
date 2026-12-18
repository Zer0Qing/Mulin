package io.zer0.muse.ui.chat

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight

internal fun ComposeTestRule.doubleTapMessageBody(text: String, substring: Boolean = false) {
    // The selectable text owns the gesture. A merged bubble can center the tap on a control.
    onNodeWithText(text, substring = substring, useUnmergedTree = true)
        .assertIsDisplayed().performTouchInput {
            // Start a separate gesture after the preceding menu action or text selection.
            advanceEventTime(500)
            doubleClick()
        }
}

internal fun ComposeTestRule.tapChatSheetAction(label: String) {
    // The same action may also be exposed on the shortcut row behind the sheet.
    val item = hasAnyAncestor(isDialog()) and hasText(label) and hasClickAction()
    waitUntil(5_000) { onAllNodes(item).fetchSemanticsNodes().size == 1 }
    val action = onNode(item)
    // A horizontal tool row inside a vertical sheet can make performScrollTo loop on
    // the outer vertical parent. Swipe the specific row a bounded number of times.
    val horizontal = SemanticsMatcher.keyIsDefined(SemanticsProperties.HorizontalScrollAxisRange) and hasAnyDescendant(item)
    if (!action.isDisplayed() && onAllNodes(horizontal).fetchSemanticsNodes().size == 1) {
        val row = onNode(horizontal)
        for (page in 0 until 8) {
            if (action.isDisplayed()) break
            val reverse = row.fetchSemanticsNode().config[SemanticsProperties.HorizontalScrollAxisRange].reverseScrolling
            row.performTouchInput { if (reverse) swipeRight() else swipeLeft() }
            waitForIdle()
        }
    } else if (!action.isDisplayed()) {
        action.performScrollTo()
    }
    action.assertIsDisplayed().assertIsEnabled().performClick()
}
