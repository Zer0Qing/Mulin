package io.zer0.muse.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import io.zer0.muse.ui.common.chat.withChatTextBackdrop
import io.zer0.muse.ui.common.form.MuseTextAction
import io.zer0.muse.ui.theme.ChatTextPaint
import io.zer0.muse.ui.theme.LocalChatWallpaperLuminance
import io.zer0.muse.ui.theme.LocalMuseHighContrast
import io.zer0.muse.ui.theme.MuseAlpha
import io.zer0.muse.ui.theme.MuseButtonSizes
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.labelMediumStrong
import io.zer0.muse.ui.theme.pill
import io.zer0.muse.ui.theme.titleSmallStrong

@Composable
internal fun hasDisplayedChatWallpaper(): Boolean = LocalChatWallpaperLuminance.current != null

@Composable
private fun chatWallpaperActionPaint(preferred: Color): ChatTextPaint? {
    val wallpaper = LocalChatWallpaperLuminance.current ?: return null
    val highContrast = LocalMuseHighContrast.current
    return remember(wallpaper, preferred, highContrast) { wallpaper.paint(preferred, highContrast) }
}

@Composable
internal fun chatWallpaperActionColor(): Color {
    val preferred = MaterialTheme.colorScheme.onSurfaceVariant
    return chatWallpaperActionPaint(preferred)?.foreground ?: preferred
}

@Composable
internal fun Modifier.chatWallpaperActionBackdrop(): Modifier {
    val backdrop = chatWallpaperActionPaint(MaterialTheme.colorScheme.onSurfaceVariant)?.backdrop ?: return this
    return background(backdrop, MuseShapes.pill)
}

@Composable
internal fun ChatWallpaperLabel(
    text: String,
    style: TextStyle,
    modifier: Modifier = Modifier,
    textAlign: TextAlign = TextAlign.Unspecified,
    maxLines: Int = Int.MAX_VALUE,
    overflow: TextOverflow = TextOverflow.Clip,
) {
    val preferred = MaterialTheme.colorScheme.onSurfaceVariant
    val paint = chatWallpaperActionPaint(preferred)
    Text(
        text = text,
        modifier = modifier,
        color = paint?.foreground ?: preferred,
        style = style.withChatTextBackdrop(paint),
        textAlign = textAlign,
        maxLines = maxLines,
        overflow = overflow,
    )
}

@Composable
internal fun ChatWallpaperConversationTitle(title: String, modifier: Modifier = Modifier) {
    if (!hasDisplayedChatWallpaper()) {
        ConversationTitleText(title, modifier)
        return
    }
    val paint = chatWallpaperActionPaint(MaterialTheme.colorScheme.onSurface)
    Text(
        text = title,
        modifier = modifier,
        style = MaterialTheme.typography.titleSmallStrong.withChatTextBackdrop(paint),
        color = paint?.foreground ?: MaterialTheme.colorScheme.onSurface,
        maxLines = 2,
        textAlign = TextAlign.Center,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
internal fun ChatWallpaperTextAction(text: String, onClick: () -> Unit) {
    if (!hasDisplayedChatWallpaper()) {
        MuseTextAction(text = text, onClick = onClick)
        return
    }
    val ink = chatWallpaperActionColor()
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    Box(
        modifier = Modifier
            .heightIn(min = MuseIconSizes.touchTarget)
            .clip(MuseShapes.pill)
            .chatWallpaperActionBackdrop()
            .background(if (pressed) ink.copy(alpha = MuseAlpha.pressedOverlay) else Color.Transparent)
            .clickable(interactionSource, indication = null, role = Role.Button, onClick = onClick)
            .padding(horizontal = MuseSpacing.sm, vertical = MuseButtonSizes.compactPaddingV),
        contentAlignment = Alignment.Center,
    ) {
        Text(text = text, color = ink, style = MaterialTheme.typography.labelMediumStrong)
    }
}
