package io.zer0.muse.ui.settings

import androidx.compose.runtime.saveable.SaverScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ThemePickerHslTest {
    @Test
    fun `black and white keep the chosen hue and saturation until lightness changes`() {
        listOf(0xFF000000.toInt(), 0xFFFFFFFF.toInt()).forEach { argb ->
            val initial = ThemePickerHsl.fromArgb(argb)
            val hueDraft = initial.copy(hue = 120f)
            assertSame(hueDraft, hueDraft.retainedFor(argb))

            val saturationDraft = hueDraft.copy(saturation = 1f)
            assertSame(saturationDraft, saturationDraft.retainedFor(argb))
            assertEquals(0xFF00FF00.toInt(), saturationDraft.copy(lightness = 0.5f).toArgb())
        }
    }

    @Test
    fun `a hue chosen on gray becomes visible when saturation increases`() {
        val gray = 0xFF808080.toInt()
        val hueDraft = ThemePickerHsl.fromArgb(gray).copy(hue = 238.125f)
        assertSame(hueDraft, hueDraft.retainedFor(gray))

        val saturated = hueDraft.copy(saturation = 0.80625f)
        val argb = saturated.toArgb()
        assertNotEquals(gray, argb)
        assertSame(saturated, saturated.retainedFor(argb))
        assertEquals(238.125f, ThemePickerHsl.fromArgb(argb).hue, 0.3f)
        assertNull(saturated.retainedFor(gray))
    }

    @Test
    fun `input and the rotation saver keep unquantized channels`() {
        val typed = ThemePickerHsl.fromInput("hsl(244.125 83.375% 0%)")
        val expected = ThemePickerHsl(244.125f, 0.83375f, 0f)
        assertEquals(expected, typed)
        assertNull(ThemePickerHsl.fromInput("hsl(244.125 83.375%"))

        val scope = object : SaverScope {
            override fun canBeSaved(value: Any): Boolean = value is Float
        }
        val saved = with(ThemePickerHslSaver) { scope.save(typed) }
        val restored = saved?.let(ThemePickerHslSaver::restore)
        assertEquals(typed, restored)
        assertEquals(expected, restored?.retainedFor(0xFF000000.toInt()))
    }
}
