package io.zer0.muse.ui.chat

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.zer0.muse.R
import io.zer0.muse.ui.common.MuseTooltip
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.form.MuseTextAction
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.theme.MuseCornerRadius
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings

internal sealed interface ChatFindResult {
    data object Empty : ChatFindResult
    data object Searching : ChatFindResult
    data object Failed : ChatFindResult
    data class Ready(val messageIds: List<String>) : ChatFindResult
}

@Suppress("LongParameterList")
@Composable
internal fun InChatFindBar(
    query: String,
    onQueryChange: (String) -> Unit,
    result: ChatFindResult,
    currentIndex: Int,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onOpenMatch: () -> Unit,
    onClose: () -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val hasMatches = result is ChatFindResult.Ready && result.messageIds.isNotEmpty()
    Surface(
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 3.dp,
        shape = RoundedCornerShape(MuseCornerRadius.SEMI_LARGE.dp),
        modifier = modifier,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = MusePaddings.itemGap, vertical = MusePaddings.tinyGap),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                FindQueryField(query, onQueryChange, Modifier.weight(1f))
                MuseTooltip(text = stringResource(R.string.chat_find_close)) {
                    FindNavIconButton(
                        icon = MuseIcons.x,
                        description = stringResource(R.string.chat_find_close),
                        enabled = true,
                        onClick = onClose,
                    )
                }
            }
            if (result != ChatFindResult.Empty) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) {
                        FindStatusLabel(result, currentIndex, onRetry, onOpenMatch)
                    }
                    MuseTooltip(text = stringResource(R.string.chat_find_prev)) {
                        FindNavIconButton(
                            icon = MuseIcons.chevronUp,
                            description = stringResource(R.string.chat_find_prev),
                            enabled = hasMatches,
                            onClick = onPrev,
                        )
                    }
                    MuseTooltip(text = stringResource(R.string.chat_find_next)) {
                        FindNavIconButton(
                            icon = MuseIcons.chevronDown,
                            description = stringResource(R.string.chat_find_next),
                            enabled = hasMatches,
                            onClick = onNext,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun FindQueryField(query: String, onQueryChange: (String) -> Unit, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    val textStyle = MaterialTheme.typography.bodyMedium
    val placeholder = stringResource(R.string.chat_find_placeholder)
    BasicTextField(
        value = query,
        onValueChange = onQueryChange,
        singleLine = true,
        textStyle = textStyle.copy(color = colors.onSurface),
        cursorBrush = SolidColor(colors.primary),
        modifier = modifier.semantics { contentDescription = placeholder },
        decorationBox = { innerTextField ->
            Row(
                modifier = Modifier.heightIn(min = MusePaddings.touchTarget),
                horizontalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = MuseIcons.search,
                    contentDescription = null,
                    tint = colors.onSurfaceVariant,
                    modifier = Modifier.size(MuseIconSizes.iconMedium),
                )
                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                    if (query.isEmpty()) {
                        Text(
                            text = placeholder,
                            style = textStyle,
                            color = colors.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    innerTextField()
                }
            }
        },
    )
}

// A1: 查找状态标签 — 无命中显示"无匹配"(红色),有命中显示"第 x / y 条"
@Composable
private fun FindStatusLabel(result: ChatFindResult, currentIndex: Int, onRetry: () -> Unit, onOpenMatch: () -> Unit) {
    val label = when (result) {
        ChatFindResult.Empty -> return
        ChatFindResult.Searching -> stringResource(R.string.search_searching)
        ChatFindResult.Failed -> {
            MuseTextAction(text = stringResource(R.string.common_retry), onClick = onRetry)
            return
        }
        is ChatFindResult.Ready -> {
            if (result.messageIds.isNotEmpty()) {
                Box(
                    modifier = Modifier.defaultMinSize(minHeight = MuseIconSizes.touchTarget).clickable(
                        role = Role.Button,
                        onClickLabel = stringResource(R.string.quote_open_source),
                        onClick = onOpenMatch,
                    ),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        stringResource(R.string.chat_find_count, currentIndex, result.messageIds.size),
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
                return
            }
            stringResource(R.string.chat_find_no_match)
        }
    }
    Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

// A1: 查找条导航按钮 — 上一条/下一条/关闭共用样式;disabled 时半透明且点击无效
@Composable
private fun FindNavIconButton(icon: ImageVector, description: String, enabled: Boolean, onClick: () -> Unit) {
    MuseTactileButton(
        icon = icon,
        onClick = onClick,
        contentDescription = description,
        enabled = enabled,
    )
}
