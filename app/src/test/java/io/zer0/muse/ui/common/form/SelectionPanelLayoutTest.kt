package io.zer0.muse.ui.common.form

import android.app.Application
import android.content.Context
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.test.core.app.ApplicationProvider
import io.zer0.muse.R
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "en-w360dp-h480dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SelectionPanelLayoutTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun compactDialogChoicesRemainSeparatedAndReachableAtLargeFont() {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, 1.6f)) {
                MuseTheme(darkTheme = false) {
                    MuseDialog(
                        title = "Interface language",
                        onDismissRequest = {},
                        dismissText = "Cancel",
                        content = {
                            MuseSelectionGroup {
                                repeat(8) { index ->
                                    MuseChoiceRow(
                                        title = "Language $index",
                                        modifier = Modifier.fillMaxWidth(),
                                        selected = index == 7,
                                        onClick = {},
                                    )
                                }
                            }
                        },
                    )
                }
            }
        }

        val first = compose.onNodeWithText("Language 0").assertIsNotSelected()
            .fetchSemanticsNode().boundsInRoot
        val second = compose.onNodeWithText("Language 1").fetchSemanticsNode().boundsInRoot
        val minTarget = with(compose.density) { MusePaddings.touchTarget.toPx() }
        val gap = with(compose.density) { MusePaddings.tinyGap.toPx() }
        assertTrue(first.height >= minTarget - 1f)
        assertEquals(gap, second.top - first.bottom, 1f)

        compose.onNodeWithText("Language 7").performScrollTo().assertIsSelected().assertIsDisplayed()
        compose.onNodeWithText("Cancel").assertIsDisplayed()
    }

    @Test
    fun selectionSheetKeepsItsHeaderAndCloseActionVisibleWhileContentScrolls() {
        val closeLabel = ApplicationProvider.getApplicationContext<Context>().getString(R.string.common_close)
        compose.setContent {
            MuseTheme(darkTheme = false) {
                MuseSelectionSheet(title = "Selection", onDismissRequest = {}, maxHeightFraction = 0.5f) {
                    repeat(30) { index -> Text("Option $index") }
                }
            }
        }

        val title = compose.onNodeWithText("Selection")
        val initialTop = title.assertIsDisplayed().fetchSemanticsNode().boundsInRoot.top
        compose.onNodeWithText("Option 29").performScrollTo().assertIsDisplayed()
        assertEquals(initialTop, title.assertIsDisplayed().fetchSemanticsNode().boundsInRoot.top, 1f)
        compose.onNodeWithContentDescription(closeLabel).assertIsDisplayed()
    }
}
