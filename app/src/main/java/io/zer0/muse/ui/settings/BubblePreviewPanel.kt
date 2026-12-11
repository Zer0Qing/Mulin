package io.zer0.muse.ui.settings

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntSize
import io.zer0.muse.R
import io.zer0.muse.data.ChatPreferences
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.theme.ChatBodyTypography
import io.zer0.muse.ui.theme.BubbleRole
import io.zer0.muse.ui.theme.MuseAnimation
import io.zer0.muse.ui.theme.MuseAvatarSize
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseBubbleStyles
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.rememberBubbleColors
import java.time.LocalTime
import java.time.format.DateTimeFormatter

@Composable
internal fun BubblePreviewPanel(
    prefs: ChatPreferences,
    modifier: Modifier = Modifier,
    animateGeometry: Boolean = false,
) {
    val body = ChatBodyTypography.style(MaterialTheme.typography.bodyMedium, prefs)
    val radius = prefs.bubbleRadius.coerceIn(0, 28).toFloat()
    val userShape = MuseBubbleStyles.userBubbleShape(radius)
    val assistantShape = MuseBubbleStyles.assistantBubbleShape(radius)
    val userColors = rememberBubbleColors(prefs, BubbleRole.USER)
    val assistantColors = rememberBubbleColors(prefs, BubbleRole.ASSISTANT)
    val timePattern = if (prefs.use24Hour) "HH:mm" else "h:mm a"
    val locale = LocalConfiguration.current.locales[0]
    val animate = animateGeometry && !MuseMotion.isReducedMotion()
    val motion = MuseMotion.tween<IntSize>(MuseAnimation.FAST_NORMAL_MS)
    BoxWithConstraints(
        modifier.fillMaxWidth().then(if (animate) Modifier.animateContentSize(motion) else Modifier)
            .padding(MusePaddings.cardInner),
    ) {
        val compactWidth = maxWidth * MuseBubbleStyles.MAX_WIDTH_FRACTION
        Column(verticalArrangement = Arrangement.spacedBy(MusePaddings.auxGap), modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(MusePaddings.tinyGap),
            ) {
                if (prefs.showUserAvatar) {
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
                Text(
                    text = stringResource(R.string.settings_preview_user_bubble),
                    style = body,
                    color = userColors.content,
                    modifier = Modifier.widthIn(max = compactWidth).clip(userShape)
                        .background(userColors.surface)
                        .border(MuseBorderWidth.thin, userColors.customOutline ?: MuseBubbleStyles.userBorderColor(), userShape)
                        .padding(MusePaddings.bubbleInner),
                )
                if (prefs.showTimestamp) {
                    Text(
                        text = LocalTime.of(14, 30).format(DateTimeFormatter.ofPattern(timePattern, locale)),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Text(
                text = stringResource(R.string.settings_preview_assistant_bubble),
                style = body,
                color = if (prefs.assistantBubbleless) MaterialTheme.colorScheme.onSurface else assistantColors.content,
                modifier = if (prefs.assistantBubbleless) Modifier.fillMaxWidth() else {
                    (if (prefs.bubbleFullWidth) Modifier.fillMaxWidth() else Modifier.widthIn(max = compactWidth))
                        .clip(assistantShape)
                        .background(assistantColors.surface)
                        .border(
                            MuseBorderWidth.thin,
                            assistantColors.customOutline ?: MuseBubbleStyles.assistantBorderColor(),
                            assistantShape,
                        )
                        .padding(MusePaddings.bubbleInner)
                },
            )
        }
    }
}
