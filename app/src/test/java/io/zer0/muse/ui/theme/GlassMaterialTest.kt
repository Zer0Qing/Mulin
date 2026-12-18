package io.zer0.muse.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp
import io.zer0.muse.ui.theme.presets.MonoTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GlassMaterialTest {
    private val clear = LiquidGlassConfig(mode = LiquidGlassConfig.MODE_WATER)
    private val soft = LiquidGlassConfig(mode = LiquidGlassConfig.MODE_FROST)

    @Test
    fun stylesAndRolesGiveTextMoreCoverageThanShortControls() {
        val control = light(clear, GlassRole.CONTROL)
        val composer = light(clear, GlassRole.COMPOSER)
        val frosted = light(soft, GlassRole.COMPOSER)
        assertTrue(control.tintAlpha < composer.tintAlpha)
        assertTrue(composer.tintAlpha < frosted.tintAlpha)
        assertTrue(control.blur < composer.blur)
        assertTrue(composer.blur < frosted.blur)
        assertTrue(frosted.refraction < composer.refraction)
    }

    @Test
    fun textRetainsContrastAcrossLightAndDarkBackdrops() {
        val colors = listOf(
            Color(0xFFF4F4F4) to Color(0xFF1B1B1B),
            Color(0xFF323238) to Color(0xFFE1E1E1),
        )
        for ((tint, foreground) in colors) {
            for (profile in listOf(clear, soft)) {
                for (role in GlassRole.entries) {
                    val material = resolveGlass(profile.copy(strength = 0f), role, tint, foreground)
                    val reflection = Color.White.copy(alpha = material.faceLight * (1f - material.tintAlpha))
                    for (backdrop in listOf(Color.Black, Color.White, Color.Magenta, Color.Yellow)) {
                        val fill = material.tint.copy(alpha = material.tintAlpha).compositeOver(backdrop)
                        assertTrue("Expected readable $role over $backdrop", contrastRatio(fill, foreground) >= 4.5f)
                        assertTrue(
                            "Expected readable $role under the reflection",
                            contrastRatio(reflection.compositeOver(fill), foreground) >= 4.5f,
                        )
                    }
                    assertTrue(contrastRatio(reflection.compositeOver(material.fallbackTint), foreground) >= 4.5f)
                }
            }
        }
    }

    @Test
    fun opacityAndBlurAdjustDifferentPartsOfTheMaterial() {
        val none = light(clear.copy(blurStrength = -10))
        val high = light(clear.copy(blurStrength = 100))
        val dense = light(clear.copy(strength = 0.90f))
        val standard = light(clear)
        assertEquals(0.dp, none.blur)
        assertTrue(high.blur > standard.blur)
        assertEquals(none.tintAlpha, high.tintAlpha)
        assertEquals(standard.blur, dense.blur)
        assertTrue(dense.tintAlpha > standard.tintAlpha)
        assertTrue(dense.refraction < standard.refraction)
    }

    @Test
    fun onlyLiveFloatingControlsSampleTheBackdrop() {
        assertEquals(GlassTreatment.BACKDROP, clear.treatment(supportsBackdrop = true, hasSource = true, recording = false))
        assertEquals(GlassTreatment.TONAL, clear.treatment(supportsBackdrop = false, hasSource = true, recording = false))
        assertEquals(GlassTreatment.TONAL, clear.treatment(supportsBackdrop = true, hasSource = false, recording = false))
        assertEquals(GlassTreatment.TONAL, clear.treatment(supportsBackdrop = true, hasSource = true, recording = true))
        for (config in listOf(LiquidGlassConfig(), clear.copy(highContrast = true), clear.copy(strength = 1f))) {
            assertEquals(GlassTreatment.SOLID, config.treatment(supportsBackdrop = true, hasSource = true, recording = false))
        }
    }

    @Test
    fun fullOpacityHasNoOpticalEdgesAndInputIsClamped() {
        val material = light(clear.copy(strength = 1f))
        assertEquals(1f, material.tintAlpha)
        assertEquals(0.dp, material.refraction)
        assertEquals(0f, material.edgeLight)
        assertEquals(0f, material.edgeDark)
        assertEquals(100, LiquidGlassConfig(strength = 8f).opacityPercent)
        assertEquals(LiquidGlassConfig.DEFAULT_STRENGTH, LiquidGlassConfig(strength = Float.NaN).opacityPercent)
    }

    @Test
    fun disablingRefractionKeepsBlurAndTint() {
        val standard = light(clear)
        val stable = light(clear.copy(refractionEnabled = false))
        assertTrue(standard.refraction > 0.dp)
        assertEquals(0.dp, stable.refraction)
        assertEquals(standard.blur, stable.blur)
        assertEquals(standard.tintAlpha, stable.tintAlpha)
    }

    @Test
    fun highlightsCanBeDisabledWithoutTurningOffBackdropOptics() {
        val standard = light(clear)
        val plain = light(clear.copy(highlightsEnabled = false))
        assertTrue(standard.faceLight > 0f)
        assertEquals(0f, plain.faceLight)
        assertEquals(0f, plain.edgeLight)
        assertEquals(0f, plain.edgeDark)
        assertEquals(standard.blur, plain.blur)
        assertEquals(standard.refraction, plain.refraction)
        assertEquals(standard.elevation, plain.elevation)
    }

    @Test
    fun customMidTonePaletteStillHasAReadableGlassFill() {
        val foreground = Color(0xFF777777)
        val material = resolveGlass(clear.copy(strength = 0f), GlassRole.COMPOSER, Color(0xFF888888), foreground)
        for (backdrop in listOf(Color.Black, Color.White)) {
            val fill = material.tint.copy(alpha = material.tintAlpha).compositeOver(backdrop)
            val reflection = Color.White.copy(alpha = material.faceLight * (1f - material.tintAlpha))
            assertTrue(contrastRatio(reflection.compositeOver(fill), foreground) >= 4.5f)
        }
    }

    @Test
    fun contentCardsNeverReceiveLiquidGlassEvenWhenModeIsEnabled() {
        for (config in listOf(clear, soft)) {
            assertEquals(false, config.allowsGlassFor(GlassRole.SURFACE))
            assertTrue(config.allowsGlassFor(GlassRole.CONTROL))
            assertTrue(config.allowsGlassFor(GlassRole.COMPOSER))
            assertTrue(config.allowsGlassFor(GlassRole.NAVIGATION))
        }
        val off = LiquidGlassConfig()
        for (role in GlassRole.entries) {
            assertEquals(false, off.allowsGlassFor(role))
        }
    }

    @Test
    fun monoSecondaryTextAndErrorPairRemainReadableInEveryRole() {
        for ((isDark, colors) in listOf(false to MonoTheme.lightScheme, true to MonoTheme.darkScheme)) {
            val badge = readableTextColor(colors.onSurfaceVariant, colors.surfaceContainerHigh)
            val danger = readableTextColor(colors.onErrorContainer, colors.errorContainer)
            assertTrue(contrastRatio(colors.surfaceContainerHigh, badge) >= 4.5f)
            assertTrue(contrastRatio(colors.errorContainer, danger) >= 4.5f)
            assertTrue(contrastRatio(colors.errorContainer, colors.onErrorContainer) >= 4.5f)
            for (mode in listOf(clear, soft)) {
                for (role in GlassRole.entries) {
                    val material = resolveGlass(
                        mode.copy(strength = 0f),
                        role,
                        colors.surfaceContainer,
                        colors.onSurface,
                        colors.onSurfaceVariant,
                    )
                    val reflection = Color.White.copy(alpha = material.faceLight * (1f - material.tintAlpha))
                    assertTrue("$role $isDark has opaque glass", material.tintAlpha < 1f)
                    for (wallpaper in listOf(Color.Black, Color.White)) {
                        val glass = material.tint.copy(alpha = material.tintAlpha).compositeOver(wallpaper)
                        assertTrue(contrastRatio(colors.errorContainer.compositeOver(glass), danger) >= 4.5f)
                        for (foreground in listOf(colors.onSurface, colors.onSurfaceVariant)) {
                            assertTrue(contrastRatio(glass, foreground) >= 4.5f)
                            assertTrue(contrastRatio(reflection.compositeOver(glass), foreground) >= 4.5f)
                            assertTrue(contrastRatio(reflection.compositeOver(material.fallbackTint), foreground) >= 4.5f)
                        }
                    }
                }
            }
        }
    }

    private fun light(config: LiquidGlassConfig, role: GlassRole = GlassRole.CONTROL): GlassMaterial =
        resolveGlass(config, role, Color(0xFFF4F4F4), Color(0xFF1B1B1B))

    private fun contrastRatio(first: Color, second: Color): Float {
        val light = maxOf(first.luminance(), second.luminance())
        val dark = minOf(first.luminance(), second.luminance())
        return (light + 0.05f) / (dark + 0.05f)
    }
}
