package io.zer0.muse.ui.settings

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntSize
import io.zer0.muse.R
import io.zer0.muse.data.ChatGradient
import io.zer0.muse.data.ChatPreferences
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.theme.BubbleColors
import io.zer0.muse.ui.theme.BubbleRole
import io.zer0.muse.ui.theme.BubbleRoleStyle
import io.zer0.muse.ui.theme.BubbleSkin
import io.zer0.muse.ui.theme.BubbleSkinResolver
import io.zer0.muse.ui.theme.ChatBodyTypography
import io.zer0.muse.ui.theme.ChatWallpaperImage
import io.zer0.muse.ui.theme.LocalIsDarkTheme
import io.zer0.muse.ui.theme.LocalMuseHighContrast
import io.zer0.muse.ui.theme.MuseAnimation
import io.zer0.muse.ui.theme.MuseAvatarSize
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseBubbleStyles
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.brush
import io.zer0.muse.ui.theme.bubbleOutline
import io.zer0.muse.ui.theme.bubblePadding
import io.zer0.muse.ui.theme.bubbleShape
import io.zer0.muse.ui.theme.isDark
import io.zer0.muse.ui.theme.rememberBubbleColors
import io.zer0.muse.ui.theme.rememberChatWallpaper
import io.zer0.muse.ui.theme.rememberChatWallpaperIsDark
import io.zer0.muse.ui.theme.resolveChatTextPaint
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import io.zer0.muse.data.primaryLocale

internal data class BubblePreviewEnvironment(
    val skin: BubbleSkin? = null,
    val wallpaper: String? = null,
    val gradient: ChatGradient? = null,
)

internal val LocalBubblePreviewEnvironment = compositionLocalOf { BubblePreviewEnvironment() }

@Composable
private fun previewSkinStyle(role: BubbleRole): BubbleRoleStyle? {
    val skin = LocalBubblePreviewEnvironment.current.skin ?: return null
    val dark = LocalIsDarkTheme.current
    return remember(skin, role, dark) { BubbleSkinResolver.resolve(skin, role, dark).style }
}

@Composable
internal fun previewBubbleColors(prefs: ChatPreferences, role: BubbleRole): BubbleColors =
    rememberBubbleColors(prefs, role, previewSkinStyle(role))

@Composable
internal fun BubblePreviewPanel(
    prefs: ChatPreferences,
    modifier: Modifier = Modifier,
    animateGeometry: Boolean = false,
    previewRole: BubbleRole? = null,
) {
    val environment = LocalBubblePreviewEnvironment.current
    val background = MaterialTheme.colorScheme.background
    val wallpaper = environment.wallpaper
    val gradient = environment.gradient
    val knownBackground = background.takeIf { wallpaper == null && gradient == null && it.alpha == 1f }
    val loadedWallpaper = rememberChatWallpaper(wallpaper)
    val backgroundIsDark = rememberChatWallpaperIsDark(loadedWallpaper, gradient, conversationId = null)
        ?: (gradient?.isDark() ?: (background.luminance() < 0.5f))
    val timePattern = if (prefs.use24Hour) "HH:mm" else "h:mm a"
    val locale = LocalConfiguration.current.primaryLocale()
    val animate = animateGeometry && !MuseMotion.isReducedMotion()
    val motion = MuseMotion.tween<IntSize>(MuseAnimation.FAST_NORMAL_MS)
    BoxWithConstraints(
        modifier.fillMaxWidth().then(if (animate) Modifier.animateContentSize(motion) else Modifier)
            .padding(MusePaddings.cardInner).clip(MuseShapes.medium).background(background),
    ) {
        if (loadedWallpaper != null) {
            ChatWallpaperImage(loadedWallpaper, contentDescription = null, modifier = Modifier.matchParentSize())
        } else if (gradient != null) {
            Box(Modifier.matchParentSize().background(gradient.brush()))
        }
        val compactWidth = maxWidth * MuseBubbleStyles.MAX_WIDTH_FRACTION
        Column(
            verticalArrangement = Arrangement.spacedBy(MusePaddings.auxGap),
            modifier = Modifier.fillMaxWidth().padding(MusePaddings.contentGap),
        ) {
            if (previewRole == null || previewRole == BubbleRole.USER) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.End,
                    verticalArrangement = Arrangement.spacedBy(MusePaddings.tinyGap),
                ) {
                    if (previewRole == null && prefs.showUserAvatar) {
                        Surface(
                            modifier = Modifier.size(MuseAvatarSize.inline),
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.primaryContainer,
                        ) {
                            Icon(
                                imageVector = MuseIcons.user,
                                contentDescription = stringResource(R.string.settings_chat_preview_avatar),
                                modifier = Modifier.padding(MusePaddings.tightGap).size(MuseIconSizes.iconSmall),
                                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            )
                        }
                    }
                    PreviewBubbleBody(
                        prefs = prefs,
                        role = BubbleRole.USER,
                        text = stringResource(R.string.settings_preview_user_bubble),
                        canvas = knownBackground,
                        backgroundIsDark = backgroundIsDark,
                        modifier = Modifier.widthIn(max = compactWidth),
                    )
                    if (previewRole == null && prefs.showTimestamp) {
                        Text(
                            text = LocalTime.of(14, 30).format(DateTimeFormatter.ofPattern(timePattern, locale)),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            if (previewRole != BubbleRole.USER) {
                PreviewBubbleBody(
                    prefs = prefs,
                    role = previewRole ?: BubbleRole.ASSISTANT,
                    text = stringResource(
                        if (previewRole == null) R.string.settings_preview_assistant_bubble else R.string.settings_theme_preview_reply,
                    ),
                    canvas = knownBackground,
                    backgroundIsDark = backgroundIsDark,
                    modifier = if (prefs.assistantBubbleless || prefs.bubbleFullWidth) {
                        Modifier.fillMaxWidth()
                    } else {
                        Modifier.widthIn(max = compactWidth)
                    },
                )
            }
        }
    }
}

@Composable
private fun PreviewBubbleBody(
    prefs: ChatPreferences,
    role: BubbleRole,
    text: String,
    canvas: Color?,
    backgroundIsDark: Boolean,
    modifier: Modifier,
) {
    val user = role == BubbleRole.USER
    val bubbleless = !user && prefs.assistantBubbleless
    val skin = previewSkinStyle(role)
    val colors = rememberBubbleColors(prefs, role, skin)
    val surface = when {
        bubbleless -> canvas
        colors.surface.alpha == 1f -> colors.surface
        else -> canvas?.let { colors.surface.compositeOver(it) }
    }
    val paint = resolveChatTextPaint(
        preferences = prefs,
        role = role,
        defaultColor = if (bubbleless) MaterialTheme.colorScheme.onSurface else colors.content,
        surface = surface,
        highContrast = LocalMuseHighContrast.current,
        backgroundIsDark = backgroundIsDark,
    )
    val body = ChatBodyTypography.style(MaterialTheme.typography.bodyMedium, prefs)
    val bubbleModifier = if (bubbleless) {
        Modifier
    } else {
        val radius = prefs.bubbleRadius.coerceIn(0, 28).toFloat()
        val shape = skin?.bubbleShape(role) ?: if (user) {
            MuseBubbleStyles.userBubbleShape(radius)
        } else {
            MuseBubbleStyles.assistantBubbleShape(radius)
        }
        val outline = if (skin == null) {
            val defaultBorder = if (user) MuseBubbleStyles.userBorderColor() else MuseBubbleStyles.assistantBorderColor()
            Modifier.border(MuseBorderWidth.thin, colors.customOutline ?: defaultBorder, shape)
        } else {
            skin.bubbleOutline()?.let { Modifier.border(it, shape) } ?: Modifier
        }
        Modifier.clip(shape).background(colors.surface).then(outline)
            .padding(skin?.bubblePadding() ?: MusePaddings.bubbleInner)
    }
    Text(
        text = text,
        style = body.copy(background = paint.backdrop ?: body.background),
        color = paint.foreground,
        modifier = modifier.then(bubbleModifier),
    )
}
