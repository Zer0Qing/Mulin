package io.zer0.muse.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.toArgb
import io.zer0.muse.ui.theme.presets.MonoTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * B1-09: 校验每套预设主题的浅色/深色色板都显式覆盖了关键 surface 字段，
 * 防止拆分后某套主题回落 Material 默认紫色导致暗色白块。
 */
class PresetThemeTest {

    private val defaultLight = lightColorScheme()
    private val defaultDark = darkColorScheme()

    @Test
    fun `preset themes are unique and complete`() {
        assertEquals(listOf("mono", "forest", "slate", "amber", "mulin.v4.plum", "mulin.v4.terracotta"), PresetThemes.map { it.id })
        assertEquals(6, PresetThemes.map { it.lightAccent.accent }.toSet().size)
        assertEquals(6, PresetThemes.map { it.darkAccent.accent }.toSet().size)
    }

    @Test
    fun `every theme overrides key surface fields in both schemes`() {
        PresetThemes.forEach { theme ->
            listOf(
                theme.lightScheme to defaultLight,
                theme.darkScheme to defaultDark,
            ).forEach { (scheme, defaultScheme) ->
                assertNotEquals("${theme.id} surfaceContainer", defaultScheme.surfaceContainer, scheme.surfaceContainer)
                assertNotEquals("${theme.id} surface", defaultScheme.surface, scheme.surface)
                assertNotEquals("${theme.id} surfaceVariant", defaultScheme.surfaceVariant, scheme.surfaceVariant)
                assertNotEquals("${theme.id} background", defaultScheme.background, scheme.background)
                assertTrue("${theme.id} onBackground", scheme.onBackground != defaultScheme.onBackground)
            }
        }
    }

    @Test
    fun `presets share the mono scheme and keep accent colors outside primary roles`() {
        PresetThemes.forEach { theme ->
            assertEquals(theme.id, neutralRoles(MonoTheme.lightScheme), neutralRoles(theme.lightScheme))
            assertEquals(theme.id, neutralRoles(MonoTheme.darkScheme), neutralRoles(theme.darkScheme))
            assertEquals(theme.id, 0x1418181B, theme.lightScheme.outlineVariant.toArgb())
            assertEquals(theme.id, 0x16FFFFFF, theme.darkScheme.outlineVariant.toArgb())
            assertEquals(theme.id, 0xFF18181B.toInt(), theme.lightScheme.primary.toArgb())
            assertEquals(theme.id, 0xFFF4F4F6.toInt(), theme.darkScheme.primary.toArgb())
            if (theme.id != "mono") {
                assertNotEquals(theme.lightScheme.primary, theme.lightAccent.accent)
                assertNotEquals(theme.darkScheme.primary, theme.darkAccent.accent)
            }
        }
    }

    private fun neutralRoles(colors: ColorScheme) = with(colors) {
        listOf(
            primary, onPrimary, primaryContainer, onPrimaryContainer, inversePrimary,
            secondary, onSecondary, secondaryContainer, onSecondaryContainer,
            tertiary, onTertiary, tertiaryContainer, onTertiaryContainer,
            background, onBackground, surface, onSurface, surfaceVariant, onSurfaceVariant,
            surfaceDim, surfaceBright, surfaceContainerLowest, surfaceContainerLow, surfaceContainer,
            surfaceContainerHigh, surfaceContainerHighest, surfaceTint, inverseSurface, inverseOnSurface,
            outline, outlineVariant, scrim,
        )
    }

    @Test
    fun `findPresetTheme resolves official and legacy preset ids`() {
        assertEquals("mono", findPresetTheme("missing").id)
        assertEquals("mono", findPresetTheme("mono").id)
        assertEquals("forest", findPresetTheme("forest").id)
        assertEquals("slate", findPresetTheme("slate").id)
        assertEquals("amber", findPresetTheme("amber").id)
        assertEquals("mulin.v4.plum", findPresetTheme("mulin.v4.plum").id)
        assertEquals("mulin.v4.terracotta", findPresetTheme("mulin.v4.terracotta").id)
        // 旧版 12 套预设静默映射到最接近的墨白点缀预设
        assertEquals("forest", findPresetTheme("warm_paper").id)
        assertEquals("slate", findPresetTheme("ocean").id)
        assertEquals("slate", findPresetTheme("aizome").id)
        assertEquals("amber", findPresetTheme("amber_gold").id)
        assertEquals("amber", findPresetTheme("autumn").id)
        assertEquals("amber", findPresetTheme("washi").id)
        assertEquals("mono", findPresetTheme("sakura").id)
        assertEquals("mono", findPresetTheme("sumi").id)
        assertEquals("mono", findPresetTheme("twilight_purple").id)
        assertEquals("mono", findPresetTheme("dusk_rose").id)
        assertEquals("forest", findPresetTheme("spring").id)
    }
}
