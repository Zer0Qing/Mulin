package io.zer0.muse.ui.groupchat

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.zer0.muse.R
import io.zer0.muse.data.groupchat.GroupChatEntity
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class, qualifiers = "en-rUS-w320dp-h720dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GroupChatContextMemoryRowTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun memoryLabelAndSwitchFitAtDoubleFontScale() {
        val previousScale = RuntimeEnvironment.getFontScale()
        RuntimeEnvironment.setFontScale(2f)
        try {
            var chat by mutableStateOf(GroupChatEntity(id = "layout-fixture", name = "Layout fixture", memberIdsJson = "[]"))
            val viewModel = mockk<GroupChatViewModel>()
            every { viewModel.parseSharedDocs(any()) } returns emptyList()
            every { viewModel.parseMemberPrivateContext(any()) } returns emptyMap()
            coEvery { viewModel.setChatMemoryEnabled("layout-fixture", false) } coAnswers {
                chat = chat.copy(ignoreMemory = true)
                true
            }
            compose.setContent {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 2f)) {
                    MuseTheme {
                        GroupChatContextSheet(chat, emptyList(), viewModel, onDismiss = {})
                    }
                }
            }

            val label = compose.activity.getString(R.string.groupchat_memory_switch)
            val labelNode = compose.onNodeWithText(label, useUnmergedTree = true).assertIsDisplayed()
            val switch = compose.onNodeWithContentDescription(label, useUnmergedTree = true).assertIsOn().assertIsDisplayed()
            val nearbyTitle = compose.onNodeWithText(
                compose.activity.getString(R.string.groupchat_context_shared_docs),
                useUnmergedTree = true,
            ).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            val labelBounds = labelNode.fetchSemanticsNode().boundsInRoot
            val switchBounds = switch.fetchSemanticsNode().boundsInRoot
            val layouts = mutableListOf<TextLayoutResult>()
            labelNode.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            val layout = layouts.single()
            val touchTarget = with(compose.density) { MuseIconSizes.touchTarget.toPx() }

            assertEquals(2f, layout.layoutInput.density.fontScale, 0.01f)
            assertTrue(layout.lineCount in 1..2)
            assertFalse(layout.hasVisualOverflow)
            assertTrue(labelBounds.right <= switchBounds.left + 1f)
            assertTrue(switchBounds.width >= touchTarget - 1f && switchBounds.height >= touchTarget - 1f)
            val rowBottom = maxOf(labelBounds.bottom, switchBounds.bottom)
            assertTrue("Heading starts at ${nearbyTitle.top}, memory row ends at $rowBottom", nearbyTitle.top >= rowBottom - 1f)
            switch.performClick().assertIsOff()
        } finally {
            RuntimeEnvironment.setFontScale(previousScale)
        }
    }
}
