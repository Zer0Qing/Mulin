package io.zer0.muse.ui.theme

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GlassRenderingPolicyTest {
    @Test
    fun normalAppearanceUsesConfiguredMaterial() {
        assertFalse(usesSolidGlassFallback(highContrast = false, reducedMotion = false))
    }

    @Test
    fun reducedMotionUsesSolidMaterial() {
        assertTrue(usesSolidGlassFallback(highContrast = false, reducedMotion = true))
    }

    @Test
    fun highContrastUsesSolidMaterial() {
        assertTrue(usesSolidGlassFallback(highContrast = true, reducedMotion = false))
    }

    @Test
    fun bothAccessibilitySettingsUseSolidMaterial() {
        assertTrue(usesSolidGlassFallback(highContrast = true, reducedMotion = true))
    }
}
