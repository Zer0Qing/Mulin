package io.zer0.muse.ui.settings

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextInput
import androidx.navigation.NavHostController
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.zer0.muse.R
import io.zer0.muse.backup.BackupService
import io.zer0.muse.backup.CloudBackupConfig
import io.zer0.muse.backup.CloudBackupService
import io.zer0.muse.data.AppearanceSettingsStore
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.ThemeScheduleConfig
import io.zer0.muse.data.preset.PresetProviders
import io.zer0.muse.ui.chat.ChatViewModel
import io.zer0.muse.ui.navigation.HomeRoute
import io.zer0.muse.ui.navigation.SettingsAppearanceRoute
import io.zer0.muse.ui.navigation.SettingsAppearanceSectionRoute
import io.zer0.muse.ui.navigation.SettingsCloudBackupRoute
import io.zer0.muse.ui.navigation.SettingsDeviceBackupRoute
import io.zer0.muse.ui.navigation.SettingsLiquidGlassRoute
import io.zer0.muse.ui.navigation.SettingsModelRoute
import io.zer0.muse.ui.navigation.SettingsNewProviderRoute
import io.zer0.muse.ui.navigation.SettingsProviderPickerRoute
import io.zer0.muse.ui.navigation.SettingsRoute
import io.zer0.muse.ui.navigation.SettingsWebSearchRoute
import io.zer0.muse.ui.navigation.SettingsSearchRoute
import io.zer0.muse.ui.navigation.navigateSingleTop
import io.zer0.muse.ui.navigation.settingsNavGraph
import io.zer0.muse.ui.theme.BaseThemeMode
import io.zer0.muse.ui.theme.LiquidGlassConfig
import io.zer0.muse.ui.theme.LocalEffectiveThemeDecision
import io.zer0.muse.ui.theme.MuseTheme
import io.zer0.muse.ui.theme.ThemeDecision
import io.zer0.muse.ui.theme.ThemeDecisionSource
import io.zer0.muse.ui.theme.ThemeScheduler
import io.zer0.muse.ui.theme.ThemeSettingsSnapshot
import io.zer0.muse.update.UpdateNotifier
import io.zer0.muse.web.WebSearchConfig
import io.zer0.muse.web.WebSearchCoordinator
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.compose.KoinIsolatedContext
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "en-w320dp-h680dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SettingsNavigationTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private lateinit var navigation: NavHostController
    private val settings = mockk<SettingsRepository>()
    private val appearance = mockk<AppearanceSettingsStore>()
    private val chat = mockk<ChatViewModel>()
    private val presets = mockk<PresetProviders>()
    private val backup = mockk<BackupService>()
    private val cloud = mockk<CloudBackupService>()
    private val webSearch = mockk<WebSearchCoordinator> {
        every { lastResponse } returns MutableStateFlow(null)
    }
    private val schedule = ThemeScheduleConfig()
    private val services = koinApplication {
        modules(module {
            single { settings }
            single { mockk<ThemeScheduler>() }
            single { mockk<UpdateNotifier>() }
            single { presets }
            single { backup }
            single { cloud }
            single { webSearch }
        })
    }

    @Before
    fun dependencies() {
        every { settings.appearance } returns appearance
        every { appearance.baseThemeModeFlow } returns flowOf(BaseThemeMode.SYSTEM)
        every { appearance.themeSettingsFlow } returns flowOf(ThemeSettingsSnapshot(BaseThemeMode.SYSTEM, schedule))
        every { appearance.homeLaunchPreferencesFlow } returns emptyFlow()
        every { appearance.customThemesFlow } returns flowOf(emptyList())
        every { settings.accountStateFlow } returns emptyFlow()
        every { settings.providersFlow } returns flowOf(emptyList())
        every { settings.activeProviderIdFlow } returns flowOf(null)
        every { settings.providerConfigFlow } returns flowOf(null)
        every { settings.languageFlow } returns flowOf("")
        every { settings.getLanguageSync() } returns ""
        every { settings.highContrastFlow } returns flowOf(false)
        every { settings.liquidGlassFlow } returns flowOf(LiquidGlassConfig())
        every { settings.webSearchConfigFlow } returns flowOf(WebSearchConfig())
        every { settings.themeScheduleFlow } returns flowOf(schedule)
        every { settings.themeScheduleDiagnosticFlow } returns flowOf(null)
        every { presets.all } returns emptyList()
        every { presets.overseas } returns emptyList()
        every { presets.domestic } returns emptyList()
        every { settings.cloudBackupConfigFlow } returns flowOf(
            CloudBackupConfig(type = "webdav", webdavUrl = "fixture", webdavUsername = "fixture"),
        )
        coEvery { cloud.listBackups(any()) } returns emptyList()
        coEvery { backup.usesDeviceBackups() } returns false
        coEvery { backup.deviceBackupVault() } throws IllegalStateException("No device vault in this fixture")
    }

    @After
    fun cleanup() = services.close()

    @Test
    fun nestedAppearancePagesReturnOneLevelForBothBackControls() {
        start()
        compose.runOnIdle { navigation.navigateSingleTop(SettingsRoute) }
        compose.onNodeWithText(label(R.string.settings_screen_appearance_label)).performScrollTo().performClick()
        assertRoute<SettingsAppearanceRoute>()
        compose.onNodeWithText(label(R.string.settings_theme_liquid_glass)).assertDoesNotExist()
        compose.onNodeWithText(label(R.string.settings_directory_display)).performClick()
        assertDisplay()
        openGlassFromDisplay()
        toolbarBack()
        assertDisplay()
        openGlassFromDisplay()
        systemBack()
        assertDisplay()
        toolbarBack()
        assertRoute<SettingsAppearanceRoute>()
        systemBack()
        assertRoute<SettingsRoute>()
        toolbarBack()
        assertRoute<HomeRoute>()
    }

    @Test
    fun addingProviderReturnsThroughPickerAndProviderList() {
        start()
        compose.runOnIdle { navigation.navigateSingleTop(SettingsRoute) }
        compose.onNodeWithTag(SETTINGS_SCROLL_CONTAINER_TAG).performScrollToIndex(3)
        compose.onNodeWithText(label(R.string.settings_paper_providers)).performScrollTo().performClick()
        assertRoute<SettingsModelRoute>()
        compose.onNodeWithContentDescription(label(R.string.settings_provider_add)).performClick()
        assertRoute<SettingsProviderPickerRoute>()
        compose.onNodeWithText(label(R.string.settings_preset_custom)).performClick()
        assertRoute<SettingsNewProviderRoute>()
        systemBack()
        assertRoute<SettingsProviderPickerRoute>()
        toolbarBack()
        assertRoute<SettingsModelRoute>()
        systemBack()
        assertRoute<SettingsRoute>()
    }

    @Test
    fun deviceBackupReturnsToCloudPageAndDirectCloudEntryReturnsHome() {
        start()
        compose.runOnIdle { navigation.navigateSingleTop(SettingsCloudBackupRoute()) }
        compose.onNodeWithTag(SETTINGS_SCROLL_CONTAINER_TAG).performScrollToIndex(2)
        compose.onNodeWithText(label(R.string.device_backup_title)).performScrollTo().performClick()
        assertRoute<SettingsDeviceBackupRoute>()
        toolbarBack()
        assertRoute<SettingsCloudBackupRoute>()
        systemBack()
        assertRoute<HomeRoute>()
    }

    @Test
    fun webSearchReturnsToTheDirectoryOrTheActiveSearch() {
        start()
        compose.runOnIdle { navigation.navigateSingleTop(SettingsRoute) }
        val title = label(R.string.settings_screen_web_search)
        compose.onNodeWithTag(SETTINGS_SCROLL_CONTAINER_TAG).performScrollToIndex(4)
        compose.onNodeWithText(title).performScrollTo().performClick()
        assertRoute<SettingsWebSearchRoute>()
        toolbarBack()
        assertRoute<SettingsRoute>()

        compose.onNodeWithContentDescription(label(R.string.settings_paper_search)).performClick()
        assertRoute<SettingsSearchRoute>()
        val search = compose.onNode(hasSetTextAction())
        search.performTextInput(title)
        compose.onNode(hasText(title) and !hasSetTextAction()).performClick()
        assertRoute<SettingsWebSearchRoute>()
        systemBack()
        assertRoute<SettingsSearchRoute>()
        search.assertIsDisplayed()
    }

    @Test
    fun searchAndDirectEntryReturnToTheirSource() {
        start()
        compose.runOnIdle { navigation.navigateSingleTop(SettingsRoute) }
        compose.onNodeWithContentDescription(label(R.string.settings_paper_search)).performClick()
        assertRoute<SettingsSearchRoute>()
        val search = compose.onNode(hasSetTextAction())
        val searchHint = compose.onNodeWithText(label(R.string.settings_search_empty_hint))
        searchHint.assertIsDisplayed()
        search.performTextInput("No such setting 7143")
        searchHint.assertDoesNotExist()
        compose.onNodeWithText(label(R.string.settings_search_no_results)).assertIsDisplayed()
        compose.onNodeWithContentDescription(label(R.string.common_clear)).performClick()
        val query = label(R.string.settings_theme_liquid_glass)
        search.performTextInput(query)
        compose.onNodeWithText(label(R.string.search_tab_message_content)).assertDoesNotExist()
        compose.onNodeWithText(label(R.string.search_tab_library)).assertDoesNotExist()
        // The query is also visible in the text field.
        compose.onNode(hasText(query) and !hasSetTextAction()).performClick()
        assertRoute<SettingsLiquidGlassRoute>()
        systemBack()
        assertRoute<SettingsSearchRoute>()
        search.assertIsDisplayed()
        compose.onNode(hasText(query) and !hasSetTextAction()).assertIsDisplayed()
        compose.onNode(hasText(query) and !hasSetTextAction()).performClick()
        toolbarBack()
        search.assertIsDisplayed()

        compose.onNodeWithContentDescription(label(R.string.common_clear)).performClick()
        compose.onNode(hasText(query) and !hasSetTextAction()).assertDoesNotExist()
        searchHint.assertIsDisplayed()
        toolbarBack()
        assertRoute<SettingsRoute>()
        systemBack()
        assertRoute<HomeRoute>()
        compose.runOnIdle {
            navigation.navigateSingleTop(SettingsAppearanceSectionRoute(AppearanceSection.MATERIALS.name))
        }
        compose.onNodeWithText(label(R.string.settings_theme_liquid_glass)).assertIsDisplayed()
        toolbarBack()
        assertRoute<HomeRoute>()
    }

    private fun start() {
        compose.setContent {
            val controller = rememberNavController()
            SideEffect { navigation = controller }
            val decision = ThemeDecision(false, null, ThemeDecisionSource.BASE_MODE)
            KoinIsolatedContext(services) {
                CompositionLocalProvider(LocalEffectiveThemeDecision provides decision) {
                    MuseTheme {
                        NavHost(controller, startDestination = HomeRoute) {
                            composable<HomeRoute> { Text("Home") }
                            settingsNavGraph(controller, chat)
                        }
                    }
                }
            }
        }
    }

    private fun openGlassFromDisplay() {
        val glass = label(R.string.settings_theme_liquid_glass)
        compose.onNodeWithText(glass).performScrollTo().performClick()
        assertRoute<SettingsLiquidGlassRoute>()
    }

    private fun assertDisplay() {
        assertRoute<SettingsAppearanceSectionRoute>()
        compose.runOnIdle {
            assertEquals(AppearanceSection.DISPLAY.name, navigation.currentBackStackEntry?.toRoute<SettingsAppearanceSectionRoute>()?.section)
        }
    }

    private inline fun <reified T : Any> assertRoute() {
        compose.runOnIdle { assertTrue(navigation.currentDestination?.hasRoute<T>() == true) }
    }

    private fun toolbarBack() = compose.onNodeWithContentDescription(label(R.string.action_back)).performClick()
    private fun systemBack() = compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
    private fun label(id: Int) = compose.activity.getString(id)
}
