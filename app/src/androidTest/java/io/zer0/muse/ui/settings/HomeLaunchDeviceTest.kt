package io.zer0.muse.ui.settings

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.muse.R
import io.zer0.muse.data.HomeLayoutMode
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.ui.screen.HomeScreen
import io.zer0.muse.ui.theme.MuseTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext

@RunWith(AndroidJUnit4::class)
class HomeLaunchDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val settings get() = GlobalContext.get().get<SettingsRepository>()

    @Test
    fun savedDefaultIsUsedOnEntryWithoutMovingAnOpenHome() {
        val appearance = settings.appearance
        val original = runBlocking { appearance.homeLaunchPreferencesFlow.first() }
        try {
            runBlocking {
                appearance.saveHomeLayoutMode(HomeLayoutMode.CLASSIC)
                appearance.saveDefaultHomePage(2)
            }
            var showPicker by mutableStateOf(false)
            var homeMounted by mutableStateOf(true)
            compose.setContent {
                MuseTheme(darkTheme = false) {
                    if (homeMounted) HomeScreen(onOpenSettings = {})
                    if (showPicker) DefaultHomePageSection(settings)
                }
            }
            awaitSelected(R.string.home_tab_group_chat)
            runBlocking { appearance.saveDefaultHomePage(0) }
            compose.waitForIdle()
            awaitSelected(R.string.home_tab_group_chat)

            compose.runOnIdle {
                homeMounted = false
                showPicker = true
            }
            awaitSelected(R.string.home_drawer_navigation_title)
            compose.onNodeWithText(context.getString(R.string.home_tab_group_chat)).performClick()
            compose.runOnIdle { showPicker = false }
            compose.waitUntil(10_000) { runBlocking { appearance.defaultHomePageFlow.first() == 2 } }

            compose.runOnIdle { homeMounted = true }
            awaitSelected(R.string.home_tab_group_chat)
        } finally {
            runBlocking {
                appearance.saveHomeLayoutMode(original.layout)
                appearance.saveDefaultHomePage(original.defaultPage)
            }
        }
    }

    private fun awaitSelected(label: Int) {
        val description = context.getString(label) + context.getString(R.string.settings_selected_suffix)
        compose.waitUntil(15_000) {
            compose.onAllNodes(hasContentDescription(description) and isSelected()).fetchSemanticsNodes().isNotEmpty()
        }
    }
}
