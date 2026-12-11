package io.zer0.muse.ui.settings

import io.zer0.muse.R
import io.zer0.muse.ui.theme.LiquidGlassConfig
import org.junit.Assert.assertEquals
import org.junit.Test

class GlassEffectiveStatusTest {
    @Test
    fun highContrastOverridesTheBadgeAndKeepsTheChosenMaterial() {
        for ((mode, label) in listOf(
            LiquidGlassConfig.MODE_WATER to R.string.settings_glass_clear,
            LiquidGlassConfig.MODE_FROST to R.string.settings_glass_soft,
        )) {
            val preference = LiquidGlassConfig(mode = mode)
            val paused = preference.copy(highContrast = true)

            assertEquals(label, glassEffectiveStatusLabel(preference))
            assertEquals(R.string.settings_glass_status_off, glassEffectiveStatusLabel(paused))
            assertEquals(mode, paused.mode)
            assertEquals(label, glassEffectiveStatusLabel(paused.copy(highContrast = false)))
        }
        assertEquals(R.string.settings_glass_status_off, glassEffectiveStatusLabel(LiquidGlassConfig()))
    }
}
