package io.zer0.muse.ui.theme

import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.sp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * R-TEST-21: MuseTypography fontSizeScale 枚举解析。
 */
class MuseTypographyScaleTest {

    private val baseBodySize = MuseTypography.bodyLarge.fontSize.value

    @Test
    fun `known scales map to expected factors`() {
        assertEquals(0.85f, MuseTypography.scaled("small").bodyLarge.fontSize.value / baseBodySize, 0.0001f)
        assertEquals(1.0f, MuseTypography.scaled("medium").bodyLarge.fontSize.value / baseBodySize, 0.0001f)
        assertEquals(1.15f, MuseTypography.scaled("large").bodyLarge.fontSize.value / baseBodySize, 0.0001f)
        assertEquals(1.3f, MuseTypography.scaled("xlarge").bodyLarge.fontSize.value / baseBodySize, 0.0001f)
    }

    @Test
    fun `unknown scale falls back to medium`() {
        assertEquals(1.0f, MuseTypography.scaled("huge").bodyLarge.fontSize.value / baseBodySize, 0.0001f)
        assertEquals(1.0f, MuseTypography.scaled("SMALL").bodyLarge.fontSize.value / baseBodySize, 0.0001f)
    }

    @Test
    fun `stored plugin sizes use their numeric factors within the supported range`() {
        listOf("0.8" to 0.8f, "1.15" to 1.15f, "1.27" to 1.27f, "1.6" to 1.6f).forEach { (value, factor) ->
            assertEquals(factor, MuseTypography.scaled(value).bodyLarge.fontSize.value / baseBodySize, 0.0001f)
        }
        listOf("0.79", "1.61", "NaN", "Infinity").forEach { value ->
            assertEquals(MuseTypography, MuseTypography.scaled(value))
        }
    }

    @Test
    fun `greeting uses unified sans family and follows app font scaling`() {
        assertEquals(FontFamily.Default, MuseTypography.museDisplayGreeting.fontFamily)

        val typography = MuseTypography.scaled("1.6").withFontFamily(FontFamily.Monospace)
        val greeting = typography.museDisplayGreeting

        assertEquals(FontFamily.Monospace, greeting.fontFamily)
        assertTrue(greeting.fontSize.isSp)
        assertTrue(greeting.lineHeight.isSp)
        assertEquals(30.sp.value * 1.6f, greeting.fontSize.value, 0.0001f)
        assertEquals(37.sp.value * 1.6f, greeting.lineHeight.value, 0.0001f)
        assertEquals(FontFamily.Monospace, typography.titleLarge.fontFamily)
        assertEquals(FontFamily.Monospace, typography.bodyLarge.fontFamily)
        assertEquals(20.sp.value * 1.6f, typography.titleLarge.fontSize.value, 0.0001f)
        assertEquals(16.sp.value * 1.6f, typography.bodyLarge.fontSize.value, 0.0001f)
    }
}
