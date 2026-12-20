package io.zer0.muse.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import io.zer0.muse.ui.common.chat.ghostCardBackdrop
import io.zer0.muse.ui.common.chat.resolveMoodCardColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MoodCardColorsTest {
    @Test
    fun normalLightAndDarkThemesKeepTheirInkAndLetTheWallpaperShowThrough() {
        val schemes = listOf(Color(0xFFF4ECE6) to Color(0xFF201B18), Color(0xFF222126) to Color(0xFFF6F2FF))
        for ((base, ink) in schemes) {
            val colors = resolveMoodCardColors(base, ink, translucent = true, hasCustomBackdrop = true)
            assertEquals(ink, colors.foreground)
            assertEquals(Color.Unspecified, colors.contentBackdrop)
            assertEquals(MuseAlpha.glassSurface, colors.surface.alpha, 0.01f)
            assertContrastAcrossWallpapers(colors.surface, colors.foreground)
        }
    }

    @Test
    fun lowContrastOrTranslucentCustomThemeColorsAreCorrectedInBothModes() {
        val schemes = listOf(
            Color(0x30FFF4DD) to Color.White,
            Color(0x301F2125) to Color.Black,
            Color(0xFF858080) to Color(0xFF7F7777),
        )
        for ((base, ink) in schemes) {
            for (translucent in listOf(true, false)) {
                val colors = resolveMoodCardColors(base, ink, translucent, hasCustomBackdrop = true)
                assertTrue(colors.foreground != ink)
                assertEquals(1f, colors.foreground.alpha, 0f)
                assertContrastAcrossWallpapers(
                    if (translucent) colors.surface else colors.contentBackdrop,
                    colors.foreground,
                )
                if (!translucent) assertEquals(Color.Transparent, colors.surface)
            }
        }
    }

    @Test
    fun turningOffThePanelLeavesPlainCanvasesBareAndProtectsOnlyContentOnWallpaper() {
        val schemes = listOf(Color(0xFFF5EEE9) to Color(0xFF141414), Color(0xFF1B2026) to Color.White)
        for ((base, ink) in schemes) {
            val plain = resolveMoodCardColors(base, ink, translucent = false, hasCustomBackdrop = false)
            assertEquals(Color.Transparent, plain.surface)
            assertEquals(Color.Unspecified, plain.contentBackdrop)
            assertEquals(ink, plain.foreground)

            val wallpaper = resolveMoodCardColors(base, ink, translucent = false, hasCustomBackdrop = true)
            assertEquals(Color.Transparent, wallpaper.surface)
            assertContrastAcrossWallpapers(wallpaper.contentBackdrop, wallpaper.foreground)
        }
    }

    @Test
    fun highContrastThemePairsRetainAtLeastSevenToOneAgainstEitherWallpaperExtreme() {
        val schemes = listOf(Color.White to Color.Black, Color(0xFF141414) to Color.White)
        for ((base, ink) in schemes) {
            for (translucent in listOf(true, false)) {
                val colors = resolveMoodCardColors(base, ink, translucent, hasCustomBackdrop = true)
                assertEquals(ink, colors.foreground)
                val backing = if (translucent) colors.surface else colors.contentBackdrop
                assertContrastAcrossWallpapers(backing, colors.foreground, minimum = 7f)
            }
        }
    }

    @Test
    fun markdownUsesTheLeastReadableCompositeOfTheSameSurfaceOrContentBacking() {
        val schemes = listOf(
            Color(0xFFF5EEE9) to Color(0xFF141414),
            Color(0xFF1B2026) to Color.White,
            Color(0xFF858080) to Color(0xFF7F7777),
        )
        for ((base, ink) in schemes) {
            val plain = resolveMoodCardColors(base, ink, translucent = false, hasCustomBackdrop = false)
            assertEquals(base, plain.textSurface)
            for (translucent in listOf(true, false)) {
                val colors = resolveMoodCardColors(base, ink, translucent, hasCustomBackdrop = true)
                val backing = if (translucent) colors.surface else colors.contentBackdrop
                val endpoints = listOf(Color.Black, Color.White).map { backing.compositeOver(it) }
                assertEquals(endpoints.minBy { contrast(it, colors.foreground) }, colors.textSurface)
                assertTrue(contrast(colors.textSurface, colors.foreground) >= 4.5f)
            }
        }
    }

    @Test
    fun ghostProcessCardPaintsAMaskOnlyWhenTranslucentBackgroundIsOn() {
        val schemes = listOf(Color(0xFFF5EEE9) to Color(0xFF141414), Color(0xFF1B2026) to Color.White)
        for ((base, ink) in schemes) {
            val translucent = resolveMoodCardColors(base, ink, translucent = true, hasCustomBackdrop = true)
            val masked = ghostCardBackdrop(translucent, translucentBackground = true)
            assertEquals(translucent.surface, masked)
            assertTrue(masked != null && masked.alpha > 0f && masked.alpha < 1f)

            assertNull(ghostCardBackdrop(resolveMoodCardColors(base, ink, translucent = false, hasCustomBackdrop = true), false))
            assertNull(ghostCardBackdrop(resolveMoodCardColors(base, ink, translucent = false, hasCustomBackdrop = false), false))
        }
    }

    private fun assertContrastAcrossWallpapers(surface: Color, foreground: Color, minimum: Float = 4.5f) {
        val backdrops = listOf(Color.Black, Color.White, Color(0xFFF7DDAC), Color(0xFF1D2344), Color(0xFF787A7F))
        for (backdrop in backdrops) {
            val contrast = contrast(surface.compositeOver(backdrop), foreground)
            assertTrue("Contrast $contrast over $backdrop for $foreground on $surface", contrast >= minimum)
        }
    }

    private fun contrast(surface: Color, foreground: Color): Float {
        val fill = surface.luminance()
        val ink = foreground.luminance()
        return (maxOf(fill, ink) + 0.05f) / (minOf(fill, ink) + 0.05f)
    }
}
