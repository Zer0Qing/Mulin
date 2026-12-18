package io.zer0.muse.ui.theme

import androidx.compose.ui.graphics.luminance
import io.zer0.muse.ui.theme.presets.MonoTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class DoublePlaneTest {

    @Test
    fun `默认墨白预设原生即具备双平面层级且外观管线不漂移`() {
        val light = MonoTheme.lightScheme.forMuseAppearance(dark = false, highContrast = false)
        assertEquals("浅色已校准预设不应被运行时篡改底色", MonoTheme.lightScheme.background, light.background)
        assertEquals("浅色已校准预设不应被运行时篡改卡面", MonoTheme.lightScheme.surface, light.surface)
        val lightGap = light.surface.luminance() - light.background.luminance()
        assertTrue(
            "浅色原生双平面失效：surface=${light.surface.luminance()} bg=${light.background.luminance()} gap=$lightGap",
            lightGap >= 0.07f,
        )

        val dark = MonoTheme.darkScheme.forMuseAppearance(dark = true, highContrast = false)
        assertEquals("深色已校准预设不应被运行时篡改底色", MonoTheme.darkScheme.background, dark.background)
        assertEquals("深色已校准预设不应被运行时篡改卡面", MonoTheme.darkScheme.surface, dark.surface)
        val darkGap = dark.surface.luminance() - dark.background.luminance()
        assertTrue(
            "深色原生双平面失效：surface=${dark.surface.luminance()} bg=${dark.background.luminance()} gap=$darkGap",
            darkGap > 0.004f,
        )
    }

    @Test
    fun `standard appearance preserves a saved palette with identical page and card colors`() {
        val custom = CustomTheme(id = "saved", primaryColorArgb = 0xFF8C2155)
        for (dark in listOf(false, true)) {
            val generated = custom.generateColorScheme(dark)
            val savedPalette = generated.copy(background = generated.surface)
            assertSame(savedPalette, savedPalette.forMuseAppearance(dark, highContrast = false))
        }
    }
}
