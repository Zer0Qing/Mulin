package io.zer0.muse.ui.groupchat

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.LayoutDirection
import io.zer0.muse.R
import io.zer0.muse.data.groupchat.GroupChatMessageEntity
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.theme.MuseDateFormats
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseQuoteTokens
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.quoteBody
import java.util.Date

@StringRes
internal fun ui106GroupDiscussionMode(mode: String): Int = when (mode) {
    "auto" -> R.string.groupchat_mode_auto
    "debate" -> R.string.groupchat_mode_debate
    "host" -> R.string.groupchat_mode_host
    else -> R.string.groupchat_mode_round_robin
}

@Composable
internal fun Ui106GroupHeading(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        modifier = modifier.semantics { heading() },
    )
}

@Composable
internal fun ui106GroupSender(message: GroupChatMessageEntity): String =
    message.senderName.ifBlank {
        stringResource(
            if (message.senderType == "user") R.string.groupchat_sender_user else R.string.ui106_group_unknown_sender,
        )
    }

@Composable
internal fun Ui106GroupMessageIdentity(message: GroupChatMessageEntity, modifier: Modifier = Modifier) {
    val date = remember(message.timestamp) { MuseDateFormats.dateTimeShort().format(Date(message.timestamp)) }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(MuseSpacing.xxs)) {
        Text(ui106GroupSender(message), style = MaterialTheme.typography.titleSmall)
        Text(date, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
internal fun Ui106GroupQuote(
    excerpt: String?,
    sender: String?,
    onOpenSource: (() -> Unit)?,
) {
    val openLabel = stringResource(R.string.quote_open_source)
    val scheme = MaterialTheme.colorScheme
    val interaction = if (onOpenSource == null) Modifier else Modifier
        .heightIn(min = MuseIconSizes.touchTarget)
        .clickable(role = Role.Button, onClickLabel = openLabel, onClick = onOpenSource)
        .testTag("ui106-group-open-quote")
    Row(
        modifier = Modifier
            .padding(bottom = MusePaddings.tightGap)
            .clip(MuseShapes.small)
            .background(scheme.surfaceContainer)
            .then(interaction)
            .drawBehind {
                val stroke = MuseQuoteTokens.barWidth.toPx()
                val start = if (layoutDirection == LayoutDirection.Rtl) size.width - stroke else 0f
                drawRect(scheme.outline, topLeft = Offset(start, 0f), size = Size(stroke, size.height))
            }
            .padding(
                start = MuseQuoteTokens.barWidth + MuseQuoteTokens.barGap,
                end = MuseQuoteTokens.paddingEnd,
                top = MuseQuoteTokens.paddingVertical,
                bottom = MuseQuoteTokens.paddingVertical,
            ),
        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(MuseSpacing.xxs)) {
            if (sender != null) {
                val senderStyle = MaterialTheme.typography.labelLarge.toSpanStyle().copy(color = scheme.onSurface)
                Text(
                    text = buildAnnotatedString {
                        withStyle(senderStyle) { append(sender) }
                        if (!excerpt.isNullOrBlank()) {
                            append('\n')
                            append(excerpt)
                        }
                    },
                    style = MaterialTheme.typography.quoteBody,
                    color = scheme.onSurface.copy(alpha = MuseQuoteTokens.contentAlpha),
                    maxLines = 4,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (onOpenSource != null || sender == null) {
                Text(openLabel, style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant)
            }
        }
        if (onOpenSource != null) {
            Icon(
                imageVector = MuseIcons.chevronRight,
                contentDescription = null,
                modifier = Modifier.size(MuseIconSizes.iconSmall),
                tint = scheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
internal fun Ui106GroupQuoteDialog(
    source: GroupChatMessageEntity,
    replyingSender: String?,
    onLocate: () -> Unit,
    onDismiss: () -> Unit,
) {
    MuseDialog(
        title = stringResource(R.string.quote_source_title),
        onDismissRequest = onDismiss,
        confirmText = stringResource(R.string.ui106_group_locate_source),
        onConfirm = onLocate,
        dismissText = stringResource(R.string.common_close),
        onDismiss = onDismiss,
        content = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
            ) {
                Ui106GroupMessageIdentity(source)
                SelectionContainer {
                    Text(
                        text = groupMessageText(source).ifBlank { stringResource(R.string.quote_no_text) },
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                if (!replyingSender.isNullOrBlank()) {
                    Text(
                        text = stringResource(R.string.ui106_group_quoted_by, replyingSender),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
    )
}
