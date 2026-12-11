package io.zer0.muse.ui.settings

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.ThemeScheduleConfig
import io.zer0.muse.data.museSettingsDataStore
import io.zer0.muse.ui.theme.BaseThemeMode
import io.zer0.muse.ui.theme.MuseTheme
import io.zer0.muse.ui.theme.ThemeAutoPolicy
import io.zer0.muse.ui.theme.rememberEffectiveThemeDecision
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext

@RunWith(AndroidJUnit4::class)
class ThemeDisplayDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val settings get() = GlobalContext.get().get<SettingsRepository>()

    @Test
    fun modeLabelsFitLargeTextAndTheSavedChoiceTakesEffectWhenAutomationStops() {
        val previous = runBlocking { settings.appearance.themeSettingsFlow.first() }
        var effectiveDark = false
        try {
            runBlocking {
                settings.saveThemeMode(BaseThemeMode.SYSTEM.wireValue)
                settings.saveThemeSchedule(ThemeScheduleConfig())
            }
            compose.setContent {
                val snapshot by settings.appearance.themeSettingsFlow.collectAsStateWithLifecycle(initialValue = previous)
                val decision = rememberEffectiveThemeDecision(settings, systemIsDark = true)
                SideEffect { effectiveDark = decision.isDark }
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 2f)) {
                    MuseTheme(darkTheme = decision.isDark) {
                        Column(Modifier.width(240.dp).verticalScroll(rememberScrollState())) {
                            ThemeDisplaySection(
                                baseMode = snapshot.baseMode,
                                autoSwitching = snapshot.schedule.autoPolicy != ThemeAutoPolicy.OFF,
                                saveBaseMode = { settings.saveThemeMode(it.wireValue) },
                            )
                        }
                    }
                }
            }
            awaitText(label(R.string.settings_theme_follow_system))
            val dark = label(R.string.settings_theme_dark)
            val currentDark = context.getString(R.string.settings_theme_current_appearance, dark)
            awaitText(currentDark)

            runBlocking {
                settings.saveThemeSchedule(
                    ThemeScheduleConfig(autoPolicy = ThemeAutoPolicy.CUSTOM_TIME, wakeUpHour = 20, sleepHour = 20),
                )
            }
            awaitText(label(R.string.settings_theme_base_mode_explanation))
            compose.onNodeWithText(currentDark).assertDoesNotExist()
            openModeChooser(R.string.settings_theme_follow_system)
            listOf(R.string.settings_theme_follow_system, R.string.settings_theme_light, R.string.settings_theme_dark).forEach {
                assertModeLabelFits(it)
            }
            compose.onNode(hasText(label(R.string.settings_theme_light)) and hasAnyAncestor(isDialog()))
                .performScrollTo().performClick()
            awaitText(label(R.string.settings_theme_light))
            assertEquals(BaseThemeMode.LIGHT, runBlocking { settings.baseThemeModeFlow.first() })
            compose.runOnIdle { assertTrue(effectiveDark) }

            runBlocking { settings.saveThemeSchedule(ThemeScheduleConfig()) }
            compose.waitUntil(10_000) { compose.runOnIdle { !effectiveDark } }
            openModeChooser(R.string.settings_theme_light)
        } finally {
            runBlocking {
                settings.saveThemeMode(previous.baseMode.wireValue)
                settings.saveThemeSchedule(previous.schedule)
            }
        }
    }

    @Test
    fun highContrastWriteCompletesAfterLeavingThePage() = runBlocking {
        val previous = settings.highContrastFlow.first()
        val writeLocked = CompletableDeferred<Unit>()
        val allowSave = CompletableDeferred<Unit>()
        var show by mutableStateOf(true)
        try {
            settings.saveHighContrast(false)
            compose.setContent {
                MuseTheme {
                    if (show) {
                        Column(Modifier.verticalScroll(rememberScrollState())) {
                            SettingsAccentAndMaterials(settings, onOpenMaterials = {})
                        }
                    }
                }
            }
            val row = compose.onNodeWithText(label(R.string.settings_theme_high_contrast))
            row.performScrollTo()
            // Keep the real DataStore write pending until the settings group has left composition.
            launch(Dispatchers.IO) {
                context.museSettingsDataStore.withExclusiveWrites {
                    writeLocked.complete(Unit)
                    allowSave.await()
                }
            }
            withTimeout(10_000) { writeLocked.await() }
            row.performClick()
            compose.runOnIdle { show = false }
            row.assertDoesNotExist()
            assertFalse(settings.highContrastFlow.first())
            allowSave.complete(Unit)
            compose.waitUntil(10_000) { readHighContrast() }
        } finally {
            allowSave.complete(Unit)
            settings.saveHighContrast(previous)
        }
    }

    private fun openModeChooser(resource: Int) {
        compose.onNodeWithText(label(resource)).performScrollTo().performClick()
        val selected = hasText(label(resource)) and SemanticsMatcher.expectValue(SemanticsProperties.Selected, true)
        compose.waitUntil(10_000) { compose.onAllNodes(selected).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun assertModeLabelFits(resource: Int) {
        val layout = mutableListOf<TextLayoutResult>()
        val textInSheet = hasText(label(resource)) and hasAnyAncestor(isDialog())
        compose.onNode(textInSheet, useUnmergedTree = true).performScrollTo()
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { readLayout -> assertTrue(readLayout(layout)) }
        val text = layout.single()
        assertFalse(
            "${label(resource)} overflows ${text.size}: paragraph ${text.multiParagraph.width}×${text.multiParagraph.height}",
            text.hasVisualOverflow,
        )
    }

    private fun awaitText(text: String) = compose.waitUntil(10_000) { compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty() }

    private fun readHighContrast() = runBlocking { settings.highContrastFlow.first() }

    private fun label(resource: Int) = context.getString(resource)
}
