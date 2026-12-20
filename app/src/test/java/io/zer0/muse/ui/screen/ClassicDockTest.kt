package io.zer0.muse.ui.screen

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import io.zer0.muse.ui.theme.LiquidGlassConfig
import io.zer0.muse.ui.theme.MuseTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class, qualifiers = "zh-rCN-w360dp-h720dp-xhdpi")
class ClassicDockTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun solidDockCancelsChangedTarget() = verifyDock(LiquidGlassConfig.MODE_OFF)

    @Test fun frostedDockCancelsChangedTarget() = verifyDock(LiquidGlassConfig.MODE_FROST)

    private fun verifyDock(mode: String) {
        var page by mutableIntStateOf(2)
        val created = mutableListOf<Int>()
        val tabs = listOf("对话", "助手", "群聊")
        compose.setContent {
            MuseTheme {
                ClassicHomeBottomBar(
                    tabs = tabs,
                    selectedIndex = page,
                    onSelect = { page = it },
                    createLabel = "add-$page",
                    onCreate = { created += page },
                    pageOffset = { 0f },
                    glassConfig = LiquidGlassConfig(mode = mode),
                )
            }
        }
        val widths = tabs.map { compose.onNodeWithText(it).fetchSemanticsNode().boundsInRoot.width }
        assertTrue(widths.max() - widths.min() <= 1f)
        compose.onNodeWithContentDescription("add-2").performTouchInput { down(center) }
        compose.runOnIdle { page = 0 }
        compose.onNodeWithContentDescription("add-0").performTouchInput { up() }
        compose.runOnIdle { assertTrue(created.isEmpty()) }
        compose.onNodeWithText(tabs.last()).performTouchInput {
            down(center)
            moveTo(center.copy(y = -height.toFloat()))
            up()
        }
        compose.onNodeWithText(tabs.first()).assertIsSelected()
        tabs.forEachIndexed { index, tab ->
            compose.onNodeWithText(tab).performTouchInput { click() }
            compose.onNodeWithText(tab).assertIsSelected()
            compose.onNodeWithContentDescription("add-$index").performTouchInput { click() }
        }
        compose.runOnIdle { assertEquals(listOf(0, 1, 2), created) }
    }
}
