package io.zer0.muse.ui

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.LayoutDirection
import io.zer0.muse.R
import io.zer0.muse.ui.chat.ChatConversationMenuState
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.screen.DrawerConversationTopBar
import io.zer0.muse.ui.screen.DrawerFloatingCircleButton
import io.zer0.muse.ui.screen.rememberDrawerResumeMotion
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class, qualifiers = "zh-rCN-w390dp-h720dp-mdpi")
class DrawerConversationTopBarTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val menu = ChatConversationMenuState()
    private var showModel by mutableStateOf(false)
    private var model by mutableStateOf("Model-X")
    private var modelClicks = 0

    private fun show(
        title: String,
        direction: LayoutDirection = LayoutDirection.Ltr,
        insets: WindowInsets = WindowInsets(left = 0),
        resumed: Boolean = false,
    ) {
        val drawerLabel = compose.activity.getString(R.string.home_drawer_open_cd)
        compose.setContent {
            MuseTheme(fontSizeScale = "large") {
                CompositionLocalProvider(LocalLayoutDirection provides direction) {
                    DrawerConversationTopBar(
                        drawerButton = { DrawerFloatingCircleButton(MuseIcons.menu, drawerLabel, {}) },
                        drawerTransition = rememberDrawerResumeMotion(false, false) {}.transition,
                        resumedTitleId = if (resumed) "task" else null,
                        title = title,
                        modelLabel = model,
                        showModelName = showModel,
                        onOpenModelSheet = { modelClicks++ },
                        menu = menu,
                        onOpenSearch = {},
                        insets = insets,
                    )
                }
            }
        }
    }

    private fun assertCentered(label: String) {
        val root = compose.onRoot().fetchSemanticsNode().boundsInRoot
        val text = compose.onNodeWithText(label, useUnmergedTree = true).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertEquals(root.center.x, text.center.x, 1f)
        val actions = listOf(R.string.home_drawer_open_cd, R.string.home_drawer_global_search, R.string.chat_top_menu_cd)
        for (id in actions) {
            val control = compose.onNodeWithContentDescription(compose.activity.getString(id)).assertIsDisplayed()
                .fetchSemanticsNode().boundsInRoot
            assertTrue(text.right <= control.left || text.left >= control.right || text.top >= control.bottom)
        }
    }

    @Test
    fun titleAndOptionalSecondLineStayOnTheScreenAxisAndShareOneModelAction() {
        val title = "新对话"
        show(title, insets = WindowInsets(left = 20, right = 6))
        assertCentered(title)
        compose.onNodeWithText(model).assertDoesNotExist()
        val button = compose.onNodeWithText(title).assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        val semantics = button.fetchSemanticsNode()
        assertEquals(compose.activity.getString(R.string.home_drawer_switch_model_cd), semantics.config[SemanticsActions.OnClick].label)
        assertTrue(semantics.boundsInRoot.height >= with(compose.density) { MuseIconSizes.touchTarget.toPx() })
        button.performClick()
        compose.runOnIdle { showModel = true }
        assertCentered(title)
        assertCentered(model)
        val first = compose.onNodeWithText(title, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val second = compose.onNodeWithText(model, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        assertTrue(first.bottom <= second.top)
        compose.onNodeWithText(model).performClick()
        compose.runOnIdle {
            assertEquals(2, modelClicks)
            showModel = false
        }
        assertCentered(title)
        compose.onNodeWithText(model).assertDoesNotExist()
    }

    @Config(qualifiers = "zh-rCN-w320dp-h680dp-mdpi")
    @Test
    fun resumedLongTitleAndModelStayClearOfBothControlsInRtl() {
        val title = "窄屏长标题".repeat(8)
        model = "Long model name ".repeat(8).trim()
        showModel = true
        show(title, direction = LayoutDirection.Rtl, insets = WindowInsets(left = 8, right = 0), resumed = true)
        assertCentered(title)
        assertCentered(model)
    }

    @Config(qualifiers = "zh-rCN-w240dp-h580dp-mdpi")
    @Test
    fun titleMovesBelowTheControlsWhenTheCenterCannotFitATouchTarget() {
        val title = "周末计划".repeat(6)
        showModel = true
        show(title)
        assertCentered(title)
        assertCentered(model)
        val search = compose.onNodeWithContentDescription(compose.activity.getString(R.string.home_drawer_global_search))
        val button = compose.onNodeWithText(title).fetchSemanticsNode().boundsInRoot
        assertTrue(button.top >= search.fetchSemanticsNode().boundsInRoot.bottom)
        compose.runOnIdle { model = " " }
        compose.onNodeWithText(" ").assertDoesNotExist()
        assertCentered(title)
    }
}
