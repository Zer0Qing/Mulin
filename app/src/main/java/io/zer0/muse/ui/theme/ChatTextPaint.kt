package io.zer0.muse.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.graphics.luminance
import io.zer0.muse.data.ChatPreferences
import io.zer0.muse.data.ChatTextColorMode
import io.zer0.muse.data.isOpaqueChatTextArgb

internal data class ChatTextPaint(val foreground: Color, val backdrop: Color? = null)

internal fun resolveChatTextPaint(
    preferences: ChatPreferences,
    role: BubbleRole,
    defaultColor: Color,
    surface: Color?,
    highContrast: Boolean,
    backgroundIsDark: Boolean = false,
): ChatTextPaint {
    val mode = when (role) {
        BubbleRole.USER -> preferences.userTextColorMode
        BubbleRole.ASSISTANT, BubbleRole.GROUP_ASSISTANT -> preferences.assistantTextColorMode
        BubbleRole.SYSTEM, BubbleRole.TOOL -> return ChatTextPaint(defaultColor)
    }
    val knownSurface = surface?.takeIf { it.isSpecified && it.alpha == 1f }
    val canvas = knownSurface ?: if (backgroundIsDark) DarkBg else LightBg
    val minimum = if (highContrast) HIGH_CONTRAST_RATIO else BubbleSkinValidator.MIN_CONTRAST_RATIO
    val preferred = when {
        knownSurface != null -> defaultColor
        backgroundIsDark -> DarkInk
        else -> Ink
    }
    return when (mode) {
        ChatTextColorMode.THEME -> ChatTextPaint(defaultColor)
        ChatTextColorMode.AUTO -> automaticTextPaint(preferred, canvas, minimum).over(canvas, knownSurface)
        ChatTextColorMode.CUSTOM -> {
            val argb = if (role == BubbleRole.USER) preferences.userTextColorArgb else preferences.assistantTextColorArgb
            if (argb == null || !argb.isOpaqueChatTextArgb()) return ChatTextPaint(defaultColor)
            val custom = Color(argb)
            val paint = when {
                contrastOn(custom, canvas) >= minimum -> ChatTextPaint(custom)
                highContrast -> automaticTextPaint(preferred, canvas, minimum)
                else -> ChatTextPaint(custom, minimumBackdrop(custom, canvas, minimum))
            }
            paint.over(canvas, knownSurface)
        }
    }
}

private const val HIGH_CONTRAST_RATIO = 7.0
private const val BACKDROP_ALPHA_STEPS = 8

private fun automaticTextPaint(preferred: Color, surface: Color, minimum: Double): ChatTextPaint {
    if (preferred.isSpecified && contrastOn(preferred, surface) >= minimum) return ChatTextPaint(preferred)

    // Keep the theme's neutral ink where it is readable, using the endpoints for difficult midtones.
    val neutral = higherContrast(Ink, DarkInk, surface)
    if (contrastOn(neutral, surface) >= minimum) return ChatTextPaint(neutral)
    val endpoint = higherContrast(Color.Black, LightSurface, surface)
    if (contrastOn(endpoint, surface) >= minimum) return ChatTextPaint(endpoint)
    return ChatTextPaint(endpoint, minimumBackdrop(endpoint, surface, minimum))
}

private fun higherContrast(dark: Color, light: Color, surface: Color): Color =
    if (contrastOn(dark, surface) >= contrastOn(light, surface)) dark else light

// Over an unknown background the local fill has to be opaque so wallpaper pixels cannot lower contrast.
private fun ChatTextPaint.over(canvas: Color, knownSurface: Color?): ChatTextPaint =
    if (knownSurface == null) copy(backdrop = backdrop?.compositeOver(canvas) ?: canvas) else this

private fun minimumBackdrop(foreground: Color, surface: Color, minimum: Double): Color {
    val dark = if (contrastOn(foreground, DarkBg) >= minimum) DarkBg else Color.Black
    val darkTint = readableTint(dark, foreground, surface, minimum)
    val lightTint = readableTint(LightSurface, foreground, surface, minimum)
    // Every opaque custom color reaches the normal target against an endpoint. The higher target uses endpoint ink.
    return when {
        darkTint == null -> requireNotNull(lightTint)
        lightTint == null -> darkTint
        darkTint.alpha <= lightTint.alpha -> darkTint
        else -> lightTint
    }
}

private fun readableTint(tint: Color, foreground: Color, surface: Color, minimum: Double): Color? {
    if (contrastOn(foreground, tint) < minimum) return null
    // Find the least neutral tint that makes the composite readable at sRGB alpha precision.
    var low = 0f
    var high = 1f
    repeat(BACKDROP_ALPHA_STEPS) {
        val alpha = (low + high) / 2f
        if (contrastOn(foreground, tint.copy(alpha = alpha).compositeOver(surface)) >= minimum) {
            high = alpha
        } else {
            low = alpha
        }
    }
    return tint.copy(alpha = high)
}

private fun contrastOn(foreground: Color, background: Color): Float {
    val text = if (foreground.alpha == 1f) foreground else foreground.compositeOver(background)
    val first = text.luminance()
    val second = background.luminance()
    return (maxOf(first, second) + 0.05f) / (minOf(first, second) + 0.05f)
}
