package io.zer0.muse.ui.theme

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp
import io.zer0.muse.data.ChatPreferences
import kotlin.math.max
import kotlin.math.min

@Immutable
internal data class BubbleColors(val surface: Color, val content: Color, val customSurface: Color? = null) {
    val customOutline: Color? get() = customSurface?.let { content.copy(alpha = MuseAlpha.subtleBorder) }
}

internal val LocalBubbleSurfaceColor = compositionLocalOf<Color?> { null }

internal fun ChatPreferences.bubbleColorArgb(role: BubbleRole): Int? = when (role) {
    BubbleRole.USER -> userBubbleColorArgb
    BubbleRole.ASSISTANT, BubbleRole.GROUP_ASSISTANT -> assistantBubbleColorArgb
    BubbleRole.SYSTEM, BubbleRole.TOOL -> null
}

internal fun ChatPreferences.withBubbleColor(role: BubbleRole, argb: Int?): ChatPreferences = when (role) {
    BubbleRole.USER -> copy(userBubbleColorArgb = argb)
    BubbleRole.ASSISTANT, BubbleRole.GROUP_ASSISTANT -> copy(assistantBubbleColorArgb = argb)
    BubbleRole.SYSTEM, BubbleRole.TOOL -> this
}

@Composable
internal fun rememberBubbleColors(preferences: ChatPreferences, role: BubbleRole, skin: BubbleRoleStyle? = null): BubbleColors {
    val scheme = MaterialTheme.colorScheme
    val user = role == BubbleRole.USER
    val themeSurface = if (user) scheme.primary else scheme.surface
    val themeContent = if (user) scheme.onPrimary else scheme.onSurface
    val highContrast = LocalMuseHighContrast.current
    val argb = preferences.bubbleColorArgb(role)
    return remember(argb, themeSurface, themeContent, skin, highContrast) {
        resolveBubbleColors(argb, themeSurface, themeContent, skin, highContrast)
    }
}

internal fun resolveBubbleColors(
    argb: Int?,
    themeSurface: Color,
    themeContent: Color,
    skin: BubbleRoleStyle?,
    highContrast: Boolean,
): BubbleColors {
    if (argb == null) {
        return if (skin == null) {
            BubbleColors(themeSurface, themeContent)
        } else {
            BubbleColors(Color(skin.surfaceArgb), Color(skin.contentArgb))
        }
    }
    if (highContrast) return BubbleColors(themeSurface, themeContent)
    val surface = Color(argb).copy(alpha = 1f)
    val content = if (bubbleContrast(Color.Black, surface) >= bubbleContrast(Color.White, surface)) Color.Black else Color.White
    return BubbleColors(surface, content, customSurface = surface)
}

internal fun readableBubbleLink(preferred: Color, surface: Color, content: Color): Color =
    if (bubbleContrast(preferred, surface) >= 4.5f) preferred else content

internal fun bubbleCodeBackground(surface: Color, content: Color): Color {
    val tint = content.copy(alpha = MuseAlpha.subtleBorder).compositeOver(surface)
    return if (bubbleContrast(content, tint) >= 4.5f) tint else surface
}

private fun bubbleContrast(first: Color, second: Color): Float {
    val a = first.luminance()
    val b = second.luminance()
    return (max(a, b) + 0.05f) / (min(a, b) + 0.05f)
}

internal fun BubbleRoleStyle.bubbleShape(role: BubbleRole): RoundedCornerShape = when (tail) {
    BubbleTailMode.NONE -> RoundedCornerShape(radiusDp.dp)
    BubbleTailMode.ASYMMETRIC -> if (role == BubbleRole.USER) {
        MuseBubbleStyles.userBubbleShape(radiusDp)
    } else {
        MuseBubbleStyles.assistantBubbleShape(radiusDp)
    }
}

internal fun BubbleRoleStyle.bubbleOutline(): BorderStroke? {
    val color = Color(outlineArgb)
    return if (outlineWidthDp > 0f && color.alpha > 0f) BorderStroke(outlineWidthDp.dp, color) else null
}

internal fun BubbleRoleStyle.bubblePadding(): PaddingValues =
    PaddingValues(horizontal = paddingHorizontalDp.dp, vertical = paddingVerticalDp.dp)
