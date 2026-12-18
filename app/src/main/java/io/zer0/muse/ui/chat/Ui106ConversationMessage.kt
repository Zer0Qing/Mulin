package io.zer0.muse.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.TextOverflow
import io.zer0.muse.R
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository.Companion.BUILT_IN_ASSISTANT_NAME
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.media.AssistantAvatar
import io.zer0.muse.ui.theme.MuseAvatarSize
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseQuoteTokens
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.pill
import io.zer0.muse.ui.theme.quoteBody

@Composable
internal fun Ui106MessageQuote(
    text: String,
    contentColor: Color,
    onOpen: (() -> Unit)?,
    maxLines: Int = 3,
    onTextLayout: (TextLayoutResult) -> Unit = {},
) {
    val openLabel = stringResource(R.string.quote_open_source)
    val quoteColor = contentColor.copy(alpha = MuseQuoteTokens.contentAlpha)
    val action = if (onOpen == null) {
        Modifier
    } else {
        Modifier.heightIn(min = MuseIconSizes.touchTarget)
            .clip(MuseShapes.small)
            .clickable(role = Role.Button, onClickLabel = openLabel, onClick = onOpen)
    }
    Row(
        modifier = Modifier.fillMaxWidth().then(action).height(IntrinsicSize.Min),
        horizontalArrangement = Arrangement.spacedBy(MuseQuoteTokens.barGap),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.width(MuseQuoteTokens.barWidth).fillMaxHeight()
                .background(quoteColor, MuseShapes.pill),
        )
        Column(
            modifier = Modifier.weight(1f).padding(vertical = MuseQuoteTokens.paddingVertical),
            verticalArrangement = Arrangement.spacedBy(MuseSpacing.xxs),
        ) {
            if (onOpen != null) {
                Text(
                    text = openLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = quoteColor,
                )
            }
            Text(
                text = text,
                style = MaterialTheme.typography.quoteBody,
                color = quoteColor,
                maxLines = maxLines,
                overflow = TextOverflow.Ellipsis,
                onTextLayout = onTextLayout,
            )
        }
        if (onOpen != null) {
            Icon(
                imageVector = MuseIcons.chevronRight,
                contentDescription = null,
                tint = quoteColor,
                modifier = Modifier.padding(end = MuseQuoteTokens.paddingEnd).size(MuseIconSizes.iconSmall),
            )
        }
    }
}


@Composable
internal fun Ui106AssistantMessageIdentity(
    assistant: AssistantEntity?,
    showName: Boolean,
    timestamp: String?,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
    ) {
        val name = assistant?.name?.takeIf(String::isNotBlank) ?: BUILT_IN_ASSISTANT_NAME
        AssistantAvatar(
            assistant = assistant ?: AssistantEntity(id = "default", name = name),
            avatarSize = MuseAvatarSize.inline,
        )
        if (showName || timestamp != null) {
            Column {
                if (showName) {
                    ChatWallpaperLabel(text = name, style = MaterialTheme.typography.labelLarge)
                }
                if (timestamp != null) {
                    ChatWallpaperLabel(text = timestamp, style = MaterialTheme.typography.labelSmall)
                }
            }
        }
    }
}
