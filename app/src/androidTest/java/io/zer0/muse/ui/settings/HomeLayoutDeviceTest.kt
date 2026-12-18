package io.zer0.muse.ui.settings

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.muse.R
import io.zer0.muse.data.HomeLayoutMode
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.ui.screen.HomeScreen
import io.zer0.muse.ui.theme.CustomTheme
import io.zer0.muse.ui.theme.MuseTheme
import io.zer0.muse.ui.theme.rememberMusePreviewColorScheme
import io.zer0.muse.ui.theme.toHighContrast
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext

@RunWith(AndroidJUnit4::class)
class HomeLayoutDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val settings get() = GlobalContext.get().get<SettingsRepository>()

    @Test
    fun largeTextStacksCardsAndOnlyTheLayoutCardSavesAChoice() {
        val before = runBlocking { settings.appearance.homeLaunchPreferencesFlow.first() }
        val mode = runBlocking { settings.themeModeFlow.first() }
        try {
            runBlocking { settings.saveHomeLayoutMode(HomeLayoutMode.CLASSIC) }
            var showingSettings by mutableStateOf(true)
            compose.setContent {
                MuseTheme(darkTheme = false) {
                    if (showingSettings) {
                        CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 1.5f)) {
                            SettingsAppearanceSectionPage(
                                section = AppearanceSection.STARTUP,
                                onBack = {},
                                onOpenMaterials = {},
                            )
                        }
                    } else {
                        HomeScreen(onOpenSettings = {})
                    }
                }
            }
            val classic = label(R.string.settings_home_layout_classic)
            val drawer = label(R.string.settings_home_layout_drawer)
            val dark = label(R.string.settings_home_layout_preview_dark)
            awaitSelected(classic)
            compose.onAllNodesWithText(classic).assertCountEquals(1)
            compose.onAllNodesWithText(drawer).assertCountEquals(1)
            compose.onAllNodesWithText(label(R.string.settings_home_layout_muse_classic)).assertCountEquals(1)
            compose.onNodeWithText(classic).performScrollTo()
            val classicPosition = compose.onNodeWithText(classic).fetchSemanticsNode().positionInRoot
            val drawerPosition = compose.onNodeWithText(drawer).fetchSemanticsNode().positionInRoot
            assertTrue(drawerPosition.y > classicPosition.y)
            assertEquals(classicPosition.x, drawerPosition.x, 1f)

            compose.selectAppearanceOption(
                label(R.string.settings_home_layout_preview_light),
                dark,
                label(R.string.common_close),
            )
            compose.onNodeWithText(classic).assertIsSelected()
            assertEquals(HomeLayoutMode.CLASSIC, runBlocking { settings.homeLayoutModeFlow.first() })
            assertEquals(mode, runBlocking { settings.themeModeFlow.first() })

            compose.onNodeWithText(drawer).performScrollTo().performClick()
            awaitSelected(drawer)
            compose.runOnIdle { showingSettings = false }
            val openDrawer = (
                hasContentDescription(label(R.string.home_drawer_open_cd)) or
                    hasContentDescription(label(R.string.daily_briefing_open_drawer_unread))
                ) and hasClickAction()
            compose.waitUntil(15_000) { compose.onAllNodes(openDrawer).fetchSemanticsNodes().size == 1 }
            compose.onNode(openDrawer).assertIsDisplayed()
            assertEquals(HomeLayoutMode.DRAWER, runBlocking { settings.homeLayoutModeFlow.first() })
            assertEquals(before.defaultPage, runBlocking { settings.defaultHomePageFlow.first() })
            compose.runOnIdle { showingSettings = true }
            awaitSelected(drawer)
            compose.onNodeWithText(classic).assertIsNotSelected()
        } finally {
            runBlocking { settings.saveHomeLayoutMode(before.layout) }
        }
    }

    @Test
    fun previewUsesTheCustomThemeAndHighContrastInBothModes() {
        val theme = CustomTheme(id = "layout-preview", primaryColorArgb = 0xFFDE4300)
        val expectedLight = theme.generateColorScheme(false).toHighContrast(false)
        val expectedDark = theme.generateColorScheme(true).toHighContrast(true)
        var light: ColorScheme? = null
        var dark: ColorScheme? = null
        var current: ColorScheme? = null
        compose.setContent {
            MuseTheme(darkTheme = false, themeId = theme.id, customThemes = listOf(theme), highContrast = true) {
                val lightPreview = rememberMusePreviewColorScheme(false)
                val darkPreview = rememberMusePreviewColorScheme(true)
                val active = MaterialTheme.colorScheme
                SideEffect {
                    light = lightPreview
                    dark = darkPreview
                    current = active
                }
            }
        }
        compose.runOnIdle {
            assertTrue(light === current)
            assertEquals(expectedLight.primary, light?.primary)
            assertEquals(expectedDark.primary, dark?.primary)
            assertEquals(expectedDark.background, dark?.background)
            assertEquals(expectedDark.onSurface, dark?.onSurface)
        }
    }

    private fun awaitSelected(text: String) = compose.waitUntil(10_000) {
        compose.onAllNodes(hasText(text) and isSelected()).fetchSemanticsNodes().isNotEmpty()
    }

    private fun label(resource: Int): String = context.getString(resource)
}
