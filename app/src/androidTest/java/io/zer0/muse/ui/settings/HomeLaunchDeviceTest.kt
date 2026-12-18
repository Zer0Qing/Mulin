package io.zer0.muse.ui.settings

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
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
                    if (showPicker) {
                        Column(Modifier.verticalScroll(rememberScrollState())) { DefaultHomePageSection(settings) }
                    }
                }
            }
            compose.awaitClassicHomeTab(context.getString(R.string.home_tab_group_chat))
            runBlocking { appearance.saveDefaultHomePage(0) }
            compose.waitForIdle()
            compose.awaitClassicHomeTab(context.getString(R.string.home_tab_group_chat))

            compose.runOnIdle {
                homeMounted = false
                showPicker = true
            }
            compose.selectAppearanceOption(
                context.getString(R.string.home_drawer_navigation_title),
                context.getString(R.string.home_tab_group_chat),
                context.getString(R.string.common_close),
            )
            compose.runOnIdle { showPicker = false }
            compose.waitUntil(10_000) { runBlocking { appearance.defaultHomePageFlow.first() == 2 } }

            compose.runOnIdle { homeMounted = true }
            compose.awaitClassicHomeTab(context.getString(R.string.home_tab_group_chat))
        } finally {
            runBlocking {
                appearance.saveHomeLayoutMode(original.layout)
                appearance.saveDefaultHomePage(original.defaultPage)
            }
        }
    }
}
