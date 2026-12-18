package io.zer0.muse.ui.media

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import io.zer0.muse.ui.theme.MuseMotion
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
class StudioParametersMotionTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun closingDisablesTheVisibleOptionAndReopeningRestoresItsAction() {
        var expanded by mutableStateOf(true)
        var selections = 0
        compose.setContent {
            MuseTheme {
                MuseMotion.WithAnimatorScale(1f) {
                    Column(Modifier.fillMaxWidth().testTag("studio")) {
                        Ui106StudioParameters(expanded) { enabled ->
                            Ui106MediaOption("Quality", selected = false, enabled = enabled) { selections++ }
                        }
                    }
                }
            }
        }
        val host = compose.onNodeWithTag("studio")
        val option = compose.onNodeWithText("Quality").assertIsDisplayed()
        val point = option.fetchSemanticsNode().boundsInRoot.center - host.fetchSemanticsNode().boundsInRoot.topLeft
        compose.mainClock.autoAdvance = false
        compose.runOnIdle { expanded = false }
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeByFrame()
        host.performTouchInput { click(point) }
        compose.runOnIdle { assertEquals(0, selections) }

        compose.runOnIdle { expanded = true }
        compose.mainClock.autoAdvance = true
        option.assertIsDisplayed().performTouchInput { click() }
        compose.runOnIdle { assertEquals(1, selections) }
    }
}
