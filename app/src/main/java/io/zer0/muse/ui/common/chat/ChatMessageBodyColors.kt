package io.zer0.muse.ui.common.chat

import androidx.compose.material3.LocalAbsoluteTonalElevation
import androidx.compose.material3.LocalTonalElevationEnabled
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.surfaceColorAtElevation
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.TextStyle
import io.zer0.muse.data.ChatPreferences
import io.zer0.muse.data.ChatTextColorMode
import io.zer0.muse.data.isOpaqueChatTextArgb
import io.zer0.muse.ui.theme.BubbleRole
import io.zer0.muse.ui.theme.ChatTextPaint
import io.zer0.muse.ui.theme.ChatWallpaperLuminance
import io.zer0.muse.ui.theme.LocalChatWallpaperIsDark
import io.zer0.muse.ui.theme.LocalChatWallpaperLuminance
import io.zer0.muse.ui.theme.LocalIsDarkTheme
import io.zer0.muse.ui.theme.LocalMuseHighContrast
import io.zer0.muse.ui.theme.resolveChatTextPaint
import kotlin.math.max
import kotlin.math.min

internal val LocalChatMessageCanvas = compositionLocalOf<Color?> { null }

internal class ChatMessageBodyColors(
    private val preferences: ChatPreferences,
    private val role: BubbleRole,
    val surface: Color?,
    private val highContrast: Boolean,
    private val backgroundIsDark: Boolean,
    private val wallpaper: ChatWallpaperLuminance? = null,
) {
    fun paint(defaultColor: Color, surface: Color? = this.surface): ChatTextPaint {
        val wallpaper = wallpaper
        if (surface == null && wallpaper != null) {
            val custom = preferences.assistantTextColorArgb?.takeIf(Int::isOpaqueChatTextArgb)
                ?.takeIf { preferences.assistantTextColorMode == ChatTextColorMode.CUSTOM }
                ?.let { Color(it) }
            return wallpaper.paint(custom ?: defaultColor, highContrast, keepCustomInk = custom != null)
        }
        return resolveChatTextPaint(preferences, role, defaultColor, surface, highContrast, backgroundIsDark)
    }

    fun readableForeground(preferred: Color, paint: ChatTextPaint, surface: Color? = this.surface): Color {
        val wallpaper = wallpaper
        if (surface == null && wallpaper != null) {
            return if (paint.backdrop == null && wallpaper.isReadable(preferred, highContrast)) preferred else paint.foreground
        }
        val background = paint.backdrop?.let { tint ->
            if (surface == null) tint else tint.compositeOver(surface)
        } ?: surface ?: return paint.foreground
        val foregroundLuminance = preferred.compositeOver(background).luminance()
        val backgroundLuminance = background.luminance()
        val contrast = (max(foregroundLuminance, backgroundLuminance) + 0.05f) /
            (min(foregroundLuminance, backgroundLuminance) + 0.05f)
        val minimumContrast = if (highContrast) 7f else 4.5f
        return if (contrast >= minimumContrast) preferred else paint.foreground
    }
}

@Composable
internal fun chatMessageBodyColors(
    preferences: ChatPreferences,
    role: BubbleRole,
    bubbleSurface: Color?,
    materialSurface: Boolean = true,
    canvas: Color? = LocalChatMessageCanvas.current,
    backgroundIsDark: Boolean = LocalIsDarkTheme.current,
): ChatMessageBodyColors? {
    val mode = when (role) {
        BubbleRole.USER -> preferences.userTextColorMode
        BubbleRole.ASSISTANT, BubbleRole.GROUP_ASSISTANT -> preferences.assistantTextColorMode
        BubbleRole.SYSTEM, BubbleRole.TOOL -> ChatTextColorMode.THEME
    }
    val surface = if (materialSurface) {
        materialChatMessageSurface(bubbleSurface, canvas)
    } else {
        chatMessageSurface(bubbleSurface, canvas)
    }
    val wallpaper = if (
        surface == null && (bubbleSurface == null || bubbleSurface == Color.Unspecified || bubbleSurface.alpha == 0f) &&
        (role == BubbleRole.ASSISTANT || role == BubbleRole.GROUP_ASSISTANT)
    ) {
        LocalChatWallpaperLuminance.current
    } else {
        null
    }
    if (mode == ChatTextColorMode.THEME && wallpaper == null) return null
    val highContrast = LocalMuseHighContrast.current
    val dark = if (surface == null) LocalChatWallpaperIsDark.current ?: backgroundIsDark else backgroundIsDark
    return remember(preferences, role, surface, highContrast, dark, wallpaper) {
        ChatMessageBodyColors(preferences, role, surface, highContrast, dark, wallpaper)
    }
}

@Composable
internal fun materialChatMessageSurface(layer: Color?, canvas: Color? = LocalChatMessageCanvas.current): Color? {
    val scheme = MaterialTheme.colorScheme
    val paintedLayer = if (layer == scheme.surface && LocalTonalElevationEnabled.current) {
        scheme.surfaceColorAtElevation(LocalAbsoluteTonalElevation.current)
    } else {
        layer
    }
    return chatMessageSurface(paintedLayer, canvas)
}

internal fun chatMessageSurface(layer: Color?, canvas: Color?): Color? {
    val opaqueCanvas = canvas?.takeIf { it != Color.Unspecified && it.alpha == 1f }
    return when {
        layer == null || layer == Color.Unspecified || layer.alpha == 0f -> opaqueCanvas
        layer.alpha == 1f -> layer
        opaqueCanvas != null -> layer.compositeOver(opaqueCanvas)
        else -> null // An unresolved translucent surface must use the local contrast fallback.
    }
}

internal fun TextStyle.withChatTextBackdrop(paint: ChatTextPaint?): TextStyle = paint?.backdrop?.let { copy(background = it) } ?: this
