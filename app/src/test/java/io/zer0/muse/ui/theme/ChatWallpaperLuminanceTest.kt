package io.zer0.muse.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import io.zer0.muse.data.ChatPreferences
import io.zer0.muse.data.ChatTextColorMode
import io.zer0.muse.ui.common.chat.ChatMessageBodyColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatWallpaperLuminanceTest {
    @Test
    fun plainNavyAndPaleWallpapersUseTheirOwnContrastAcrossThemeInk() {
        for (wallpaper in listOf(Color(0xFF1B2A3B), Color(0xFFF2E9D8))) {
            for (themeInk in listOf(Ink, DarkInk)) {
                val paint = measure(wallpaper).paint(themeInk, highContrast = false)
                assertNull(paint.backdrop)
                assertTrue(contrast(paint.foreground, wallpaper) >= 4.5f)
            }
        }
    }

    @Test
    fun finePatternKeepsExtremesAndUsesOnlyLocalTint() {
        val scan = ChatWallpaperLuminanceScan(LightSurface)
        assertTrue(scan.add(IntArray(256) { if (it % 2 == 0) Color.Black.toArgb() else LightSurface.toArgb() }))
        assertNull(scan.result().darkness())
        for (ink in listOf(Ink, DarkInk)) {
            val paint = scan.result().paint(ink, highContrast = false)
            val tint = requireNotNull(paint.backdrop)
            assertTrue(tint.alpha < 1f)
            assertTintContrast(paint, 4.5f)
        }
    }

    @Test
    fun customInkStaysWhenReadableAndGetsLocalProtectionOtherwise() {
        val custom = Color(0xFFCF4E0A)
        val alreadyReadable = measure(Color.Black).paint(custom, highContrast = false, keepCustomInk = true)
        assertEquals(custom, alreadyReadable.foreground)
        assertNull(alreadyReadable.backdrop)

        val protected = measure(custom).paint(custom, highContrast = false, keepCustomInk = true)
        assertEquals(custom, protected.foreground)
        assertNotNull(protected.backdrop)
        assertTintContrast(protected, 4.5f)
    }

    @Test
    fun highContrastProtectsEvenUnknownAndMiddleGreyBackgrounds() {
        val grey = Color(0xFF777777)
        val unknownOrGrey = listOf(ChatWallpaperLuminance.Unknown, measure(grey))
        for (range in unknownOrGrey) {
            assertFalse(range.isReadable(grey, highContrast = true))
            val paint = range.paint(grey, highContrast = true, keepCustomInk = true)
            assertTrue(paint.foreground != grey)
            assertTintContrast(paint, 7f)
        }
    }

    @Test
    fun transparentPixelsAreMeasuredAgainstTheDisplayedBase() {
        val navy = Color(0xFF101C3D)
        val scan = ChatWallpaperLuminanceScan(navy)
        assertFalse(scan.add(intArrayOf(Color.Transparent.toArgb(), navy.toArgb())))
        assertEquals(navy.luminance(), scan.result().darkest, 0.0001f)
        assertEquals(navy.luminance(), scan.result().lightest, 0.0001f)
        assertEquals(true, scan.result().darkness())
    }

    @Test
    fun messageBodyUsesCustomWallpaperInkAndKeepsOpaqueSurfacePaint() {
        val preferences = ChatPreferences(
            assistantTextColorMode = ChatTextColorMode.CUSTOM,
            assistantTextColorArgb = 0xFFCF4E0A.toInt(),
        )
        val custom = Color(requireNotNull(preferences.assistantTextColorArgb))
        val wallpaper = ChatWallpaperLuminance.Unknown
        val body = ChatMessageBodyColors(preferences, BubbleRole.ASSISTANT, null, false, false, wallpaper)
        val bare = body.paint(Ink)
        assertEquals(custom, bare.foreground)
        assertTintContrast(bare, 4.5f)
        assertEquals(custom, body.readableForeground(LightSurface, bare))
        val opaque = body.paint(Ink, Color.Black)
        assertEquals(custom, opaque.foreground)
        assertNull(opaque.backdrop)
    }

    private fun measure(color: Color): ChatWallpaperLuminance =
        ChatWallpaperLuminanceScan(LightSurface).apply { add(intArrayOf(color.toArgb())) }.result()

    private fun assertTintContrast(paint: ChatTextPaint, minimum: Float) {
        val tint = requireNotNull(paint.backdrop)
        assertTrue(contrast(paint.foreground, tint.compositeOver(Color.Black)) >= minimum)
        assertTrue(contrast(paint.foreground, tint.compositeOver(LightSurface)) >= minimum)
    }

    private fun contrast(ink: Color, surface: Color): Float {
        val a = ink.luminance()
        val b = surface.luminance()
        return (maxOf(a, b) + 0.05f) / (minOf(a, b) + 0.05f)
    }
}
