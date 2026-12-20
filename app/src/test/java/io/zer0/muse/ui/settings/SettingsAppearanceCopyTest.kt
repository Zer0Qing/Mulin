package io.zer0.muse.ui.settings

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.zer0.muse.R
import io.zer0.muse.data.AppearanceSettingsStore
import io.zer0.muse.data.ChatGradient
import io.zer0.muse.data.ChatPreferences
import io.zer0.muse.data.HomeLaunchPreferences
import io.zer0.muse.data.HomeLayoutMode
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.theme.MuseTheme
import java.io.IOException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.compose.KoinIsolatedContext
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class, qualifiers = "en-w320dp-h680dp-mdpi")
class SettingsAppearanceCopyTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun gradientChoicesStaySelectedAndOnlyShowTheExplanationForTheCurrentWallpaper() {
        val settings = mockk<SettingsRepository>()
        val light = MutableStateFlow<String?>(null)
        val dark = MutableStateFlow<String?>(null)
        val gradient = MutableStateFlow<ChatGradient?>(null)
        every { settings.chatBackgroundFlow } returns light
        every { settings.chatBackgroundDarkFlow } returns dark
        every { settings.chatGradientFlow } returns gradient
        every { settings.chatPreferencesFlow } returns flowOf(ChatPreferences())
        coEvery { settings.saveChatGradient(any()) } answers { gradient.value = firstArg() }
        var darkTheme by mutableStateOf(false)
        var showing by mutableStateOf(true)
        compose.setContent {
            MuseTheme(darkTheme = darkTheme) {
                if (showing) {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        ChatBackgroundSection(settings, rememberCoroutineScope())
                    }
                }
            }
        }

        val explanation = node(R.string.settings_chat_gradient_wallpaper_active)
        val ocean = node(R.string.settings_chat_gradient_ocean)
        node(R.string.settings_chat_gradient_subtitle).assertDoesNotExist()
        explanation.assertDoesNotExist()
        ocean.performScrollTo().assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .performClick().assertIsSelected()

        compose.runOnIdle { dark.value = "file:///dark-wallpaper-fixture" }
        explanation.assertDoesNotExist()
        compose.runOnIdle { darkTheme = true }
        explanation.performScrollTo().assertIsDisplayed()
        ocean.performScrollTo().assertIsSelected()

        compose.runOnIdle {
            light.value = "file:///common-wallpaper-fixture"
            dark.value = null
        }
        explanation.performScrollTo().assertIsDisplayed()
        compose.runOnIdle { darkTheme = false }
        explanation.assertIsDisplayed()
        compose.runOnIdle {
            light.value = null
            showing = false
        }
        compose.runOnIdle { showing = true }
        explanation.assertDoesNotExist()
        ocean.performScrollTo().assertIsSelected()
    }

    @Config(qualifiers = "en-w240dp-h840dp-mdpi")
    @Test
    fun startupPickerRemainsNamedAndPersistsAcrossTabLayoutsWithLargeText() {
        val settings = mockk<SettingsRepository>()
        val appearance = mockk<AppearanceSettingsStore>()
        val launch = MutableStateFlow(HomeLaunchPreferences(HomeLayoutMode.CLASSIC, 0))
        val defaultPage = MutableStateFlow(0)
        every { settings.appearance } returns appearance
        every { appearance.homeLaunchPreferencesFlow } returns launch
        every { settings.defaultHomePageFlow } returns defaultPage
        coEvery { settings.saveDefaultHomePage(1) } answers {
            defaultPage.value = 1
            launch.value = launch.value.copy(defaultPage = 1)
        }
        coEvery { settings.saveDefaultHomePage(2) } throws IOException("fixture")
        val services = koinApplication { modules(module { single { settings } }) }
        try {
            compose.setContent {
                KoinIsolatedContext(services) {
                    CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.7f)) {
                        MuseTheme {
                            SettingsAppearanceSectionPage(AppearanceSection.STARTUP, onBack = {}, onOpenMaterials = {})
                        }
                    }
                }
            }

            node(R.string.settings_default_home_page_desc).assertDoesNotExist()
            val picker = compose.onNodeWithContentDescription(text(R.string.settings_default_home_page_title))
            picker.performScrollTo().assertIsDisplayed()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, text(R.string.home_drawer_navigation_title)))
                .performClick()
            choice(R.string.home_classic_tab_bot).assertIsDisplayed().performClick()
            picker.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, text(R.string.home_classic_tab_bot)))
            compose.runOnIdle { assertEquals(1, defaultPage.value) }

            compose.runOnIdle {
                launch.value = HomeLaunchPreferences(HomeLayoutMode.MUSE_CLASSIC, 1)
            }
            picker.performClick()
            choice(R.string.home_tab_tasks).assertIsDisplayed()
            choice(R.string.home_tab_group_chat).performClick()
            picker.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, text(R.string.home_tab_agent)))
            compose.runOnIdle {
                assertEquals(1, defaultPage.value)
                assertEquals(text(R.string.settings_appearance_save_failed), MuseToast.message.value?.text)
                launch.value = HomeLaunchPreferences(HomeLayoutMode.DRAWER, 1)
            }
            picker.assertDoesNotExist()
            node(R.string.settings_default_home_page_title).assertDoesNotExist()
        } finally {
            services.close()
            MuseToast.clear()
        }
    }

    private fun choice(label: Int) = compose.onNode(hasText(text(label)) and hasClickAction())
    private fun node(label: Int) = compose.onNodeWithText(text(label))
    private fun text(label: Int) = compose.activity.getString(label)
}
