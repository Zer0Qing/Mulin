package io.zer0.muse.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.max
import kotlin.math.min

class HighContrastPaletteTest {
    @Test
    fun `neutral text and outlines remain readable across page and control surfaces`() {
        for (dark in listOf(false, true)) {
            for ((name, original) in palettes(dark)) {
                val scheme = original.forMuseAppearance(dark, highContrast = true)
                val surfaces = listOf(
                    scheme.background, scheme.surface, scheme.surfaceDim, scheme.surfaceBright,
                    scheme.surfaceContainerLowest, scheme.surfaceContainerLow, scheme.surfaceContainer,
                    scheme.surfaceContainerHigh, scheme.surfaceContainerHighest, scheme.surfaceVariant,
                )
                for (surface in surfaces) {
                    assertTrue("$name dark=$dark onSurface over $surface", contrast(scheme.onSurface, surface) >= 7f)
                    assertTrue("$name dark=$dark onSurfaceVariant over $surface", contrast(scheme.onSurfaceVariant, surface) >= 7f)
                    assertTrue("$name dark=$dark outline over $surface", contrast(scheme.outline, surface) >= 3f)
                    assertTrue("$name dark=$dark outlineVariant over $surface", contrast(scheme.outlineVariant, surface) >= 3f)
                }
                assertNotEquals(scheme.background, scheme.surface)
                assertNotEquals(scheme.surfaceContainerLow, scheme.surfaceContainerHigh)
                assertAccentAndErrorsPreserved(original, scheme)
            }
        }
    }

    @Test
    fun `standard themes keep readable neutral content and retain the palette accents`() {
        for (dark in listOf(false, true)) {
            for ((name, original) in palettes(dark)) {
                val scheme = original.forMuseAppearance(dark, highContrast = false)
                for (surface in listOf(scheme.background, scheme.surface)) {
                    assertTrue("$name dark=$dark onSurface over $surface", contrast(scheme.onSurface, surface) >= 4.5f)
                    assertTrue("$name dark=$dark onSurfaceVariant over $surface", contrast(scheme.onSurfaceVariant, surface) >= 4.5f)
                }
                assertAccentAndErrorsPreserved(original, scheme)
            }
        }
    }

    @Test
    fun `plum and terracotta accents remain legible in both appearances`() {
        listOf(
            Triple(LightPlumAccentColors, LightBg, LightSurface),
            Triple(DarkPlumAccentColors, DarkBg, DarkSurface),
            Triple(LightTerracottaAccentColors, LightBg, LightSurfaceHigh),
            Triple(DarkTerracottaAccentColors, DarkBg, DarkSurfaceHigh),
        ).forEach { (accent, background, surface) ->
            assertTrue(contrast(accent.accent, background) >= 3f)
            assertTrue(contrast(accent.accent, surface) >= 3f)
            assertTrue(contrast(accent.accent, accent.onAccent) >= 4.5f)
            assertTrue(contrast(accent.accentSoft, accent.onAccentSoft) >= 4.5f)
        }
    }

    @Test
    fun `emphasized labels and filled capsule labels remain readable across appearances`() {
        for (dark in listOf(false, true)) {
            for ((name, original) in palettes(dark)) {
                for (highContrast in listOf(false, true)) {
                    val scheme = original.forMuseAppearance(dark, highContrast)
                    val context = "$name dark=$dark highContrast=$highContrast"
                    assertReadable(context, scheme.primary, scheme.background)
                    assertReadable(context, scheme.primary, scheme.surface)
                    val pressedOverlay = scheme.onSurface.copy(alpha = MuseAlpha.pressedOverlay)
                    val fills = listOf(
                        scheme.onPrimary to scheme.primary,
                        scheme.onPrimaryContainer to scheme.primaryContainer,
                        scheme.onError to scheme.error,
                    )
                    for ((label, fill) in fills) {
                        assertReadable(context, label, fill)
                        assertReadable(context, label, pressedOverlay.compositeOver(fill))
                    }
                }
            }
        }
    }

    private fun assertReadable(context: String, label: Color, surface: Color) {
        val adjusted = readableTextColor(label, surface)
        assertTrue("$context $adjusted over $surface", contrast(adjusted, surface) >= 4.5f)
        if (contrast(label, surface) >= 4.5f) assertEquals(label, adjusted)
    }

    private fun assertAccentAndErrorsPreserved(original: ColorScheme, resolved: ColorScheme) {
        assertEquals(original.primary, resolved.primary)
        assertEquals(original.onPrimary, resolved.onPrimary)
        assertEquals(original.primaryContainer, resolved.primaryContainer)
        assertEquals(original.secondary, resolved.secondary)
        assertEquals(original.tertiary, resolved.tertiary)
        assertEquals(original.error, resolved.error)
        assertEquals(original.onError, resolved.onError)
        assertEquals(original.errorContainer, resolved.errorContainer)
    }

    private fun palettes(dark: Boolean): List<Pair<String, ColorScheme>> {
        val presets = PresetThemes.map { it.id to if (dark) it.darkScheme else it.lightScheme }
        val custom = CustomTheme(
            id = "test",
            primaryColorArgb = 0xFF8C2155,
            secondaryColorArgb = 0xFF227D64,
            tertiaryColorArgb = 0xFF334DB1,
        ).generateColorScheme(dark)
        return presets + ("custom" to custom)
    }

    private fun contrast(first: Color, second: Color): Float {
        val firstLuminance = first.luminance()
        val secondLuminance = second.luminance()
        return (max(firstLuminance, secondLuminance) + 0.05f) / (min(firstLuminance, secondLuminance) + 0.05f)
    }
}
