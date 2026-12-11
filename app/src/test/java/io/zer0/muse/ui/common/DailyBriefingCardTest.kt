package io.zer0.muse.ui.common

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import io.zer0.muse.ui.theme.MuseTheme
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.math.roundToInt

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class, qualifiers = "en-w411dp-h900dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DailyBriefingCardTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun standardKeepsGreetingAndDateWhileEmptyDrawerUsesNoSpace() {
        compose.setContent {
            MuseTheme {
                Column {
                    DailyBriefingCard(DailyBriefing("Good evening", "Dec 10", null, null))
                    DailyBriefingCard(DailyBriefing("Drawer greeting", "Dec 10", null, null), compact = true)
                }
            }
        }
        compose.onNodeWithText("Good evening").assertIsDisplayed()
        compose.onNodeWithText("Dec 10").assertIsDisplayed()
        compose.onNodeWithText("Drawer greeting").assertDoesNotExist()
    }

    @Test
    fun standardKeepsFullSummaryInLightTheme() = verifyFullSummary(compact = false, dark = false, fontScale = 1f)

    @Test
    fun compactKeepsFullSummaryOnNarrowDarkLayoutWithLargeText() =
        verifyFullSummary(compact = true, dark = true, fontScale = 1.45f)

    private fun verifyFullSummary(compact: Boolean, dark: Boolean, fontScale: Float) {
        val summary = "Finished the prototype review and wrote down the remaining accessibility checks.\n\n" +
            "The next review is on Friday."
        val reminder = "Bring the latest prototype."
        compose.setContent {
            MuseTheme(darkTheme = dark, themeId = "forest") {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                    Box(Modifier.background(MaterialTheme.colorScheme.background).padding(16.dp)) {
                        Column(
                            Modifier.width(if (compact) 248.dp else 340.dp).testTag("briefing"),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            DailyBriefingCard(DailyBriefing("Good evening", "Dec 10", summary, reminder), compact = compact)
                        }
                    }
                }
            }
        }
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(summary).assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        val layout = layouts.single()
        assertTrue(layout.lineCount > 2)
        assertFalse(layout.hasVisualOverflow)
        compose.onNodeWithText(reminder).assertIsDisplayed()
        val screenshotDirectory = System.getenv("MULIN_PHASE2_SCREENSHOTS") ?: return
        val bounds = compose.onNodeWithTag("briefing").fetchSemanticsNode().boundsInWindow
        val name = if (compact) "briefing-compact-dark-large.png" else "briefing-standard-light.png"
        compose.runOnIdle {
            val decor = compose.activity.window.decorView
            val image = Bitmap.createBitmap(bounds.width.roundToInt(), bounds.height.roundToInt(), Bitmap.Config.ARGB_8888)
            decor.draw(Canvas(image).apply { translate(-bounds.left, -bounds.top) })
            File(screenshotDirectory, name).outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }
}
