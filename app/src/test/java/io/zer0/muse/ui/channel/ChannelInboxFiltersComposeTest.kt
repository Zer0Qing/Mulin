package io.zer0.muse.ui.channel

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import io.zer0.muse.R
import io.zer0.muse.channel.ChannelPlatform
import io.zer0.muse.ui.theme.MuseTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "en-rUS-w520dp-h840dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ChannelInboxFiltersComposeTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun wideFiltersDisplayTheirLabelsAndExposeSelection() {
        showFilters()

        option(R.string.channel_inbox_filter_all).assertIsDisplayed().assertIsSelected()
        option(R.string.channel_inbox_filter_issues).assertIsDisplayed().assertIsNotSelected().performClick()
        option(R.string.channel_inbox_filter_issues).assertIsSelected()
        option(R.string.channel_inbox_filter_all).assertIsNotSelected()
    }

    @Test
    @Config(qualifiers = "en-rUS-w320dp-h840dp-mdpi")
    fun narrowLargeTextFiltersOpenASelectableList() {
        showFilters(fontScale = 2f)

        compose.onNodeWithText(label(R.string.channel_inbox_filter_all)).assertIsDisplayed().performClick()
        option(R.string.channel_inbox_filter_all).assertIsSelected()
        option(R.string.channel_inbox_filter_issues).assertIsDisplayed().performClick()
        compose.onNodeWithText(label(R.string.channel_inbox_filter_issues)).assertIsDisplayed().performClick()
        option(R.string.channel_inbox_filter_issues).assertIsSelected()
    }

    private fun showFilters(fontScale: Float = 1f) {
        compose.setContent {
            MuseTheme {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                    var selected by remember { mutableStateOf<UnifiedInboxFilter>(UnifiedInboxFilter.All) }
                    UnifiedInboxFilterRow(
                        filters = listOf(
                            UnifiedInboxFilter.All,
                            UnifiedInboxFilter.Issues,
                            UnifiedInboxFilter.PlatformFilter(ChannelPlatform.WECLAW),
                        ),
                        current = selected,
                        onSelect = { selected = it },
                    )
                }
            }
        }
    }

    private fun option(id: Int) = compose.onNode(
        hasText(label(id)) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton),
    )

    private fun label(id: Int) = compose.activity.getString(id)
}
