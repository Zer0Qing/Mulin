package io.zer0.muse.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.graphics.luminance
import kotlin.math.pow

internal data class ChatWallpaperLuminance(val darkest: Float, val lightest: Float) {
    fun darkness(): Boolean? {
        val lightInkReadable = meetsContrast(1f, 4.5f)
        val darkInkReadable = meetsContrast(0f, 4.5f)
        return when {
            lightInkReadable && darkInkReadable -> (darkest + lightest) / 2f < 0.179f
            lightInkReadable -> true
            darkInkReadable -> false
            else -> null // Mixed wallpaper needs local contrast protection instead of a light/dark guess.
        }
    }

    fun paint(preferred: Color, highContrast: Boolean, keepCustomInk: Boolean = false): ChatTextPaint {
        val minimum = if (highContrast) 7f else 4.5f
        if (isReadable(preferred, highContrast)) return ChatTextPaint(preferred)
        if (keepCustomInk && !highContrast && preferred.isSpecified && preferred.alpha == 1f) {
            return ChatTextPaint(preferred, requireNotNull(leastWallpaperTint(preferred, minimum)))
        }

        val preferLight = preferred.isSpecified && preferred.luminance() > 0.5f
        val ordered = if (preferLight) {
            listOf(DarkInk, Ink, LightSurface, Color.Black)
        } else {
            listOf(Ink, DarkInk, Color.Black, LightSurface)
        }
        ordered.firstOrNull { isReadable(it, highContrast) }?.let { return ChatTextPaint(it) }

        // A narrow tint behind each label or text line is enough even over black and white adjacent pixels.
        val endpoint = if (preferLight) LightSurface else Color.Black
        return ChatTextPaint(endpoint, leastWallpaperTint(endpoint, minimum))
    }

    fun isReadable(ink: Color, highContrast: Boolean): Boolean = ink.isSpecified && ink.alpha == 1f &&
        meetsContrast(ink.luminance(), if (highContrast) 7f else 4.5f)

    private fun meetsContrast(ink: Float, minimum: Float): Boolean = when {
        ink < darkest -> wallpaperContrast(ink, darkest) >= minimum
        ink > lightest -> wallpaperContrast(ink, lightest) >= minimum
        else -> false
    }

    companion object {
        val Unknown = ChatWallpaperLuminance(0f, 1f)
    }
}

private fun wallpaperContrast(first: Float, second: Float): Float = (maxOf(first, second) + 0.05f) / (minOf(first, second) + 0.05f)

private fun leastWallpaperTint(ink: Color, minimum: Float): Color? {
    val dark = readableWallpaperTint(Color.Black, LightSurface, ink, minimum)
    val light = readableWallpaperTint(LightSurface, Color.Black, ink, minimum)
    return listOfNotNull(dark, light).minByOrNull { it.alpha }
}

private fun readableWallpaperTint(tint: Color, worstBackdrop: Color, ink: Color, minimum: Float): Color? {
    val inkLuminance = ink.luminance()
    val tintLuminance = tint.luminance()
    if (wallpaperContrast(inkLuminance, tintLuminance) < minimum) return null
    val lightTint = tintLuminance > inkLuminance
    var high = 255
    var lowAlpha = 0
    while (high - lowAlpha > 1) {
        val alpha = (lowAlpha + high) / 2
        val background = tint.copy(alpha = alpha / 255f).compositeOver(worstBackdrop).luminance()
        if ((background > inkLuminance) == lightTint && wallpaperContrast(background, inkLuminance) >= minimum) {
            high = alpha
        } else {
            lowAlpha = alpha
        }
    }
    return tint.copy(alpha = high / 255f)
}

internal class ChatWallpaperLuminanceScan(private val base: Color) {
    private var darkest = 1f
    private var lightest = 0f

    fun add(scanline: IntArray): Boolean {
        for (pixel in scanline) {
            val luminance = if (pixel ushr 24 == 0xFF) {
                linearChannel[(pixel ushr 16) and 0xFF] * 0.2126f +
                    linearChannel[(pixel ushr 8) and 0xFF] * 0.7152f +
                    linearChannel[pixel and 0xFF] * 0.0722f
            } else {
                Color(pixel).compositeOver(base).luminance()
            }
            darkest = minOf(darkest, luminance)
            lightest = maxOf(lightest, luminance)
        }
        return darkest == 0f && lightest == 1f
    }

    fun result(): ChatWallpaperLuminance = ChatWallpaperLuminance(darkest, lightest)
}

private val linearChannel = FloatArray(256) { channel ->
    val srgb = channel / 255f
    if (srgb <= 0.04045f) srgb / 12.92f else ((srgb + 0.055f) / 1.055f).pow(2.4f)
}
