package io.zer0.muse.ui.onboarding

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.museSettingsDataStore
import io.zer0.muse.ui.theme.MuseTheme
import io.zer0.muse.ui.theme.findPresetTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext

@RunWith(AndroidJUnit4::class)
class OnboardingThemeDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val settings get() = GlobalContext.get().get<SettingsRepository>()

    @SdkSuppress(minSdkVersion = 31)
    @Test
    fun legacyThemeStepResumesAtLocalDownloadsAndKeepsAppearance() {
        val store = context.museSettingsDataStore
        val original = runBlocking { store.data.first() }
        val originalTheme = runBlocking { settings.themeIdFlow.first() }
        val originalDynamic = runBlocking { settings.dynamicColorFlow.first() }
        val previous = booleanPreferencesKey("onboarding_shown")
        val page = intPreferencesKey("onboarding_page_local")
        val skipped = booleanPreferencesKey("onboarding_provider_skipped_local")
        val verified = stringPreferencesKey("onboarding_verified_provider_local")
        val mono = findPresetTheme("mono")
        try {
            runBlocking {
                store.edit {
                    it[previous] = false
                    it.remove(verified)
                    it[page] = 7
                    it[skipped] = true
                }
                settings.appearance.saveThemeId(mono.id)
                settings.appearance.saveDynamicColor(true)
            }
            compose.setContent {
                val theme by settings.themeIdFlow.collectAsStateWithLifecycle(initialValue = mono.id)
                val dynamic by settings.dynamicColorFlow.collectAsStateWithLifecycle(initialValue = true)
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 2f)) {
                    MuseTheme(darkTheme = true, themeId = theme, dynamicColor = dynamic) {
                        OnboardingScreen(onComplete = {}, onRestoreBackup = {})
                    }
                }
            }
            awaitText(R.string.onboarding_local_title)
            assertTrue(runBlocking { settings.dynamicColorFlow.first() })
            assertEquals(mono.id, runBlocking { settings.themeIdFlow.first() })

            goBack()
            awaitText(R.string.onboarding_model_provider_title)
            goBack()
            awaitText(R.string.onboarding_paper_language)
            goBack()
            val continueLabel = label(R.string.onboarding_first_run_continue)
            compose.waitUntil(10_000) {
                compose.onAllNodes(hasContentDescription(continueLabel)).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithContentDescription(continueLabel).performClick()
            awaitText(R.string.onboarding_paper_preferences)
            click(R.string.onboarding_skip_setup)
            compose.waitUntil(5_000) { runBlocking { store.data.first()[previous] == true } }
        } finally {
            runBlocking {
                settings.appearance.saveThemeId(originalTheme)
                settings.appearance.saveDynamicColor(originalDynamic)
                store.edit { prefs ->
                    prefs.restore(original, previous)
                    prefs.restore(original, page)
                    prefs.restore(original, skipped)
                    prefs.restore(original, verified)
                }
            }
        }
    }

    private fun click(resource: Int) = compose.onNodeWithText(label(resource)).performClick()

    private fun goBack() = compose.onNodeWithContentDescription(label(R.string.action_back)).performClick()

    private fun awaitText(resource: Int) = compose.waitUntil(10_000) {
        compose.onAllNodes(hasText(label(resource))).fetchSemanticsNodes().isNotEmpty()
    }

    private fun label(resource: Int): String = compose.activity.getString(resource)

    private fun <T> MutablePreferences.restore(original: Preferences, key: Preferences.Key<T>) {
        val previous = original[key]
        if (previous == null) remove(key) else set(key, previous)
    }
}
