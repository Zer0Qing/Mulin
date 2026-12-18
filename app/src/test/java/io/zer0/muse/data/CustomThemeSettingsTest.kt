package io.zer0.muse.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.test.core.app.ApplicationProvider
import io.zer0.muse.ui.theme.CustomTheme
import io.zer0.muse.ui.theme.LiquidGlassConfig
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = SettingsRepositoryTestApplication::class)
class CustomThemeSettingsTest {
    @Test
    fun corruptThemeListBlocksAllWritesAndKeepsTheActivePalette() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dataStore = context.museSettingsDataStore
        val store = AppearanceSettingsStore(context)
        val key = stringPreferencesKey("custom_themes_json")
        val previous = dataStore.data.first()[key]
        val selected = store.themeIdFlow.first()
        val dynamic = store.dynamicColorFlow.first()
        val incoming = CustomTheme(id = "incoming", name = "New")
        val broken = "[{"
        try {
            dataStore.edit { it[key] = broken }
            val writes = listOf<suspend () -> Unit>(
                { store.upsertCustomTheme(incoming) },
                { store.importCustomTheme(incoming, apply = true) },
                { store.importCustomTheme(incoming, apply = false) },
                { store.deleteCustomTheme(selected) },
                { store.saveCustomThemes(listOf(incoming)) },
            )
            for (write in writes) {
                assertTrue(runCatching { write() }.exceptionOrNull() is java.io.IOException)
                assertEquals(broken, dataStore.data.first()[key])
                assertEquals(selected, store.themeIdFlow.first())
                assertEquals(dynamic, store.dynamicColorFlow.first())
            }
        } finally {
            dataStore.edit { if (previous == null) it.remove(key) else it[key] = previous }
        }
    }

    @Test
    fun savedGlassChoicesOverrideLegacyValues() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dataStore = context.museSettingsDataStore
        val appearance = AppearanceSettingsStore(context)
        val legacyEnabled = booleanPreferencesKey("liquid_glass_enabled")
        val legacyLevel = intPreferencesKey("liquid_glass_level")
        val mode = stringPreferencesKey("liquid_glass_mode")
        val strength = intPreferencesKey("liquid_glass_strength")
        dataStore.edit {
            it.remove(mode)
            it.remove(strength)
            it[legacyEnabled] = true
            it[legacyLevel] = 2
        }
        assertEquals(LiquidGlassConfig.MODE_FROST, appearance.liquidGlassModeFlow.first())
        assertEquals(85, appearance.liquidGlassStrengthFlow.first())
        assertEquals(LiquidGlassConfig.DEFAULT_BLUR, appearance.liquidGlassFlow.first().blurStrength)
        assertTrue(appearance.liquidGlassFlow.first().highlightsEnabled)

        appearance.saveLiquidGlassMode(LiquidGlassConfig.MODE_WATER)
        appearance.saveLiquidGlassStrength(37)
        appearance.saveLiquidGlassRefraction(false)
        appearance.saveLiquidGlassHighlights(false)
        dataStore.edit {
            it[legacyEnabled] = false
            it[legacyLevel] = 0
        }
        assertEquals(LiquidGlassConfig.MODE_WATER, appearance.liquidGlassModeFlow.first())
        assertEquals(37, appearance.liquidGlassStrengthFlow.first())
        assertFalse(appearance.liquidGlassRefractionFlow.first())
        assertFalse(appearance.liquidGlassFlow.first().highlightsEnabled)
        appearance.saveLiquidGlassBlur(130)
        assertEquals(100, appearance.liquidGlassFlow.first().blurStrength)

        appearance.resetLiquidGlassTuning()
        val reset = appearance.liquidGlassFlow.first()
        assertEquals(LiquidGlassConfig.MODE_WATER, reset.mode)
        assertEquals(LiquidGlassConfig.DEFAULT_STRENGTH, reset.opacityPercent)
        assertEquals(LiquidGlassConfig.DEFAULT_BLUR, reset.blurStrength)
        assertTrue(reset.refractionEnabled)
        assertTrue(reset.highlightsEnabled)
    }

    @Test
    fun importOnlyPreservesThePaletteAndApplyWinsOverDynamicColor() = runBlocking {
        val store = AppearanceSettingsStore(ApplicationProvider.getApplicationContext<Context>())
        val source = CustomTheme(id = "local-theme", name = "Original")
        val changed = source.copy(name = "Imported", primaryColorArgb = 0xFFCF3421)
        val originalThemes = store.customThemesFlow.first()
        val originalTheme = store.themeIdFlow.first()
        val originalDarkTheme = store.darkThemeIdFlow.first()
        val originalDynamic = store.dynamicColorFlow.first()
        try {
            store.upsertCustomTheme(source)
            store.saveThemeId(source.id)
            store.saveDarkThemeId(source.id)
            store.saveDynamicColor(true)
            val saved = store.importCustomTheme(changed, apply = false)
            assertNotEquals(source.id, saved.id)
            assertTrue(store.customThemesFlow.first().containsAll(listOf(source, saved)))
            assertEquals(source.id, store.themeIdFlow.first())
            assertTrue(store.dynamicColorFlow.first())

            assertEquals(saved, store.importCustomTheme(changed, apply = true))
            assertEquals(1, store.customThemesFlow.first().count { it == saved })
            assertEquals(saved.id, store.themeIdFlow.first())
            assertFalse(store.dynamicColorFlow.first())

            store.selectManualTheme(source.id)
            assertEquals(source.id, store.themeIdFlow.first())
            store.deleteCustomTheme(source.id)
            assertEquals(AppearanceSettingsStore.DEFAULT_THEME_ID, store.themeIdFlow.first())
            assertEquals("", store.darkThemeIdFlow.first())
            assertTrue(store.customThemesFlow.first().contains(saved))
        } finally {
            store.saveCustomThemes(originalThemes)
            store.saveThemeId(originalTheme)
            store.saveDarkThemeId(originalDarkTheme)
            store.saveDynamicColor(originalDynamic)
        }
    }
}
