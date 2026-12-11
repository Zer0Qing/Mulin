package io.zer0.muse.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import io.zer0.muse.data.ChatPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BubbleColorOverrideTest {
    @Test
    fun eachRoleKeepsItsOwnChoiceAndBothAssistantViewsShareTheSamePreference() {
        val original = ChatPreferences(assistantBubbleless = true)
        val selections = original
            .withBubbleColor(BubbleRole.USER, 0xFF325984.toInt())
            .withBubbleColor(BubbleRole.ASSISTANT, 0xFFF0C8A4.toInt())
        assertEquals(selections.assistantBubbleColorArgb, selections.bubbleColorArgb(BubbleRole.GROUP_ASSISTANT))
        assertEquals(0xFF325984.toInt(), selections.bubbleColorArgb(BubbleRole.USER))
        assertEquals(null, selections.bubbleColorArgb(BubbleRole.TOOL))
        assertEquals(
            original.copy(assistantBubbleColorArgb = selections.assistantBubbleColorArgb),
            selections.withBubbleColor(BubbleRole.USER, null),
        )
    }

    @Test
    fun defaultUsesTheExistingThemeOrSkinAndHighContrastTemporarilyUsesTheTheme() {
        val skin = BubbleRoleStyle(surfaceArgb = 0xFF242446, contentArgb = 0xFFFFFFFF)
        for ((surface, foreground) in listOf(LightSurface to Ink, DarkSurface to DarkInk)) {
            assertEquals(BubbleColors(surface, foreground), resolveBubbleColors(null, surface, foreground, null, false))
            assertEquals(
                BubbleColors(Color(skin.surfaceArgb), Color(skin.contentArgb)),
                resolveBubbleColors(null, surface, foreground, skin, false),
            )
            assertEquals(
                BubbleColors(surface, foreground),
                resolveBubbleColors(0xFF326498.toInt(), surface, foreground, skin, true),
            )
        }
    }

    @Test
    fun chosenColorsRemainOpaqueAndKeepBodyLinksAndInlineCodeLegible() {
        listOf(0x10456ACE, 0xFF000000.toInt(), 0xFF757575.toInt(), 0xFFF0C8A4.toInt(), 0xFFFFFFFF.toInt()).forEach { argb ->
            val colors = resolveBubbleColors(argb, LightSurface, Ink, null, false)
            assertEquals(1f, colors.surface.alpha, 0f)
            assertEquals(colors.surface, colors.customSurface)
            val inlineCodeBackground = bubbleCodeBackground(colors.surface, colors.content)
            for (primary in listOf(Ink, DarkInk, colors.surface)) {
                val link = readableBubbleLink(primary, colors.surface, colors.content)
                assertTrue(contrast(link, colors.surface) >= 4.5f)
            }
            assertTrue(contrast(colors.content, colors.surface) >= 4.5f)
            assertTrue(contrast(colors.content, inlineCodeBackground) >= 4.5f)
        }
    }

    private fun contrast(first: Color, second: Color): Float {
        val luminance = listOf(first.luminance(), second.luminance()).sorted()
        return (luminance[1] + 0.05f) / (luminance[0] + 0.05f)
    }
}
