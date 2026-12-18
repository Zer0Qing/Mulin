package io.zer0.muse.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import io.zer0.muse.data.ChatPreferences
import io.zer0.muse.data.ChatTextColorMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatTextPaintTest {
    private val automatic = ChatPreferences(
        userTextColorMode = ChatTextColorMode.AUTO,
        assistantTextColorMode = ChatTextColorMode.AUTO,
    )

    @Test
    fun themeAndNonMessageRolesPreserveTheOriginalPaint() {
        val default = Color(0x9974253F)
        val custom = ChatPreferences(
            userTextColorMode = ChatTextColorMode.CUSTOM,
            userTextColorArgb = Color.Magenta.toArgb(),
            assistantTextColorMode = ChatTextColorMode.CUSTOM,
            assistantTextColorArgb = Color.Cyan.toArgb(),
        )

        BubbleRole.entries.forEach { role ->
            assertEquals(ChatTextPaint(default), resolveChatTextPaint(ChatPreferences(), role, default, null, true))
        }
        listOf(BubbleRole.SYSTEM, BubbleRole.TOOL).forEach { role ->
            assertEquals(ChatTextPaint(default), resolveChatTextPaint(custom, role, default, LightSurface, true))
        }
    }

    @Test
    fun autoUsesTheActualLightOrDarkSurfaceInsteadOfTheBackgroundHint() {
        val onLight = resolveChatTextPaint(automatic, BubbleRole.USER, Color.White, LightBg, false, backgroundIsDark = true)
        val onDark = resolveChatTextPaint(automatic, BubbleRole.ASSISTANT, Color.Black, DarkSurface, false)

        assertTrue(onLight.foreground.luminance() < LightBg.luminance())
        assertTrue(onDark.foreground.luminance() > DarkSurface.luminance())
        assertNull(onLight.backdrop)
        assertNull(onDark.backdrop)
        assertContrast(4.5, onLight, LightBg)
        assertContrast(4.5, onDark, DarkSurface)
    }

    @Test
    fun autoRetainsReadableSkinInkAndUsesSkinSurfaceForCustomText() {
        val skin = BubbleRoleStyle(surfaceArgb = 0xFF204758, contentArgb = 0xFFFCE8C0)
        val surface = Color(skin.surfaceArgb)
        val ink = Color(skin.contentArgb)
        val custom = automatic.copy(
            assistantTextColorMode = ChatTextColorMode.CUSTOM,
            assistantTextColorArgb = surface.toArgb(),
        )

        assertEquals(ChatTextPaint(ink), resolveChatTextPaint(automatic, BubbleRole.GROUP_ASSISTANT, ink, surface, false))
        val adjusted = resolveChatTextPaint(custom, BubbleRole.GROUP_ASSISTANT, ink, surface, false)
        assertEquals(surface, adjusted.foreground)
        assertContrast(4.5, adjusted, surface)
    }

    @Test
    fun rolesUseIndependentPreferencesAndThemeRestoresOnlyItsSlot() {
        val user = Color(0xFF45226C)
        val assistant = Color(0xFF004441)
        val custom = ChatPreferences(
            userTextColorMode = ChatTextColorMode.CUSTOM,
            userTextColorArgb = user.toArgb(),
            assistantTextColorMode = ChatTextColorMode.CUSTOM,
            assistantTextColorArgb = assistant.toArgb(),
        )
        val restored = custom.copy(userTextColorMode = ChatTextColorMode.THEME, userTextColorArgb = null)

        assertEquals(ChatTextPaint(user), resolveChatTextPaint(custom, BubbleRole.USER, Ink, LightSurface, false))
        assertEquals(ChatTextPaint(Ink), resolveChatTextPaint(restored, BubbleRole.USER, Ink, LightSurface, false))
        listOf(BubbleRole.ASSISTANT, BubbleRole.GROUP_ASSISTANT).forEach { role ->
            assertEquals(ChatTextPaint(assistant), resolveChatTextPaint(restored, role, Ink, LightSurface, false))
        }
    }

    @Test
    fun customRetainsItsColorWithOnlyTheTintNeededForContrast() {
        val surface = Color(0xFFEEEEEE)
        val text = Color(0xFF818181)
        val preferences = automatic.copy(userTextColorMode = ChatTextColorMode.CUSTOM, userTextColorArgb = text.toArgb())
        val paint = resolveChatTextPaint(preferences, BubbleRole.USER, Ink, surface, false)
        val backdrop = requireNotNull(paint.backdrop)

        assertEquals(text, paint.foreground)
        assertTrue(backdrop.alpha > 0f && backdrop.alpha < 1f)
        assertContrast(4.5, paint, surface)
        val lesserTint = backdrop.copy(alpha = (backdrop.alpha - 1f / 255f).coerceAtLeast(0f))
        assertTrue(contrast(paint.copy(backdrop = lesserTint), surface) < 4.5)
    }

    @Test
    fun highContrastUsesReadableInkWhileRetainingTheStoredCustomColor() {
        val text = Color(0xFF767676)
        val preferences = automatic.copy(userTextColorMode = ChatTextColorMode.CUSTOM, userTextColorArgb = text.toArgb())
        val normal = resolveChatTextPaint(preferences, BubbleRole.USER, Ink, LightSurface, false)
        val high = resolveChatTextPaint(preferences, BubbleRole.USER, Ink, LightSurface, true)

        assertEquals(text, normal.foreground)
        assertEquals(ChatTextPaint(Ink), high)
        assertContrast(7.0, high, LightSurface)
        assertEquals(normal, resolveChatTextPaint(preferences, BubbleRole.USER, Ink, LightSurface, false))
        assertEquals(text.toArgb(), preferences.userTextColorArgb)
    }

    @Test
    fun autoHighContrastAlsoReachesSevenOnMidtoneSurfaces() {
        for (channel in 0..255) {
            val surface = Color(channel, channel, channel)
            val paint = resolveChatTextPaint(automatic, BubbleRole.ASSISTANT, surface, surface, true)
            assertContrast(7.0, paint, surface)
        }
    }

    @Test
    fun unknownWallpaperAndTranslucentSurfacesUseAnOpaqueTextBackdrop() {
        val text = Color(0xFF775B95)
        val custom = automatic.copy(assistantTextColorMode = ChatTextColorMode.CUSTOM, assistantTextColorArgb = text.toArgb())
        listOf(null, LightSurface.copy(alpha = 0.5f)).forEach { surface ->
            listOf(false, true).forEach { dark ->
                val auto = resolveChatTextPaint(automatic, BubbleRole.ASSISTANT, Color.White, surface, true, dark)
                val manual = resolveChatTextPaint(custom, BubbleRole.GROUP_ASSISTANT, Color.White, surface, false, dark)
                assertEquals(text, manual.foreground)
                listOf(auto to 7.0, manual to 4.5).forEach { (paint, minimum) ->
                    assertEquals(1f, requireNotNull(paint.backdrop).alpha, 0f)
                    assertContrast(minimum, paint, Color.White)
                    assertContrast(minimum, paint, Color.Black)
                }
            }
        }
    }

    @Test
    fun invalidCustomColorKeepsTheDefaultPaint() {
        val custom = automatic.copy(userTextColorMode = ChatTextColorMode.CUSTOM)
        listOf(null, 0x001A234D, 0x301A234D).forEach { invalid ->
            val preferences = custom.copy(userTextColorArgb = invalid)
            assertEquals(ChatTextPaint(Ink), resolveChatTextPaint(preferences, BubbleRole.USER, Ink, LightBg, false))
        }
    }

    private fun assertContrast(minimum: Double, paint: ChatTextPaint, surface: Color) {
        val ratio = contrast(paint, surface)
        assertTrue("Contrast $ratio is below $minimum on $surface with $paint", ratio >= minimum)
    }

    private fun contrast(paint: ChatTextPaint, surface: Color): Double {
        val background = paint.backdrop?.compositeOver(surface) ?: surface
        return BubbleSkinValidator.contrastRatio(paint.foreground.toArgb().toLong(), background.toArgb().toLong())
    }
}
