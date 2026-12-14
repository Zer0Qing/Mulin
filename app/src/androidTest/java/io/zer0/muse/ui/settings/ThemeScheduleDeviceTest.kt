package io.zer0.muse.ui.settings

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.ThemeScheduleConfig
import io.zer0.muse.ui.theme.MuseTheme
import io.zer0.muse.ui.theme.ThemeAutoPolicy
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext

@RunWith(AndroidJUnit4::class)
class ThemeScheduleDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val settings get() = GlobalContext.get().get<SettingsRepository>()

    @Test
    fun crossMidnightAndEqualTimesAreExplainedAndOffReturnsToTheBaseMode() {
        val previousMode = runBlocking { settings.themeModeFlow.first() }
        val previousSchedule = readSchedule()
        try {
            runBlocking {
                settings.saveThemeMode("light")
                settings.saveThemeSchedule(ThemeScheduleConfig(wakeUpHour = 20, sleepHour = 19))
            }
            compose.setContent {
                MuseTheme {
                    Column(Modifier.verticalScroll(rememberScrollState())) { ThemeScheduleSection(settings) }
                }
            }
            val dark = label(R.string.settings_theme_dark)
            awaitSelected(R.string.settings_theme_policy_off)
            click(R.string.settings_theme_policy_custom_time)
            await(label(R.string.settings_theme_cross_midnight))
            click(R.string.settings_theme_sleep_time_title)
            val increaseHour = "${label(R.string.time_picker_increase)} ${label(R.string.time_picker_hour)}"
            compose.onNodeWithContentDescription(increaseHour).performScrollTo().assertIsDisplayed().performClick()
            assertEquals(19, readSchedule().sleepHour)
            click(R.string.common_confirm)

            await(label(R.string.settings_theme_same_time))
            await(context.getString(R.string.settings_theme_current_appearance, dark))
            assertEquals(20, readSchedule().sleepHour)
            assertEquals("light", runBlocking { settings.themeModeFlow.first() })

            click(R.string.settings_theme_policy_off)
            awaitSelected(R.string.settings_theme_policy_off)
            compose.waitUntil(10_000) { readSchedule().autoPolicy == ThemeAutoPolicy.OFF }
            compose.onNodeWithText(context.getString(R.string.settings_theme_current_appearance, dark)).assertDoesNotExist()
            assertEquals(20, readSchedule().sleepHour)
        } finally {
            runBlocking {
                settings.saveThemeSchedule(previousSchedule)
                settings.saveThemeMode(previousMode)
            }
        }
    }

    private fun await(text: String) =
        compose.waitUntil(10_000) { compose.onAllNodes(hasText(text), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }

    private fun awaitSelected(resource: Int) {
        val selected = hasText(label(resource)) and SemanticsMatcher.expectValue(SemanticsProperties.Selected, true)
        compose.waitUntil(10_000) { compose.onAllNodes(selected).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun click(resource: Int) = compose.onNodeWithText(label(resource)).performScrollTo().assertIsDisplayed().performClick()

    private fun readSchedule() = runBlocking { settings.themeScheduleFlow.first() }

    private fun label(resource: Int) = context.getString(resource)
}
