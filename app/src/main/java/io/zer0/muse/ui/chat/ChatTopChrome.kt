package io.zer0.muse.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.key.key
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import io.zer0.common.avatarInitial
import io.zer0.muse.R
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseChip
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.navigation.MuseTopBarIconButton
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes

@Composable
internal fun PinnedMessageBanner(content: String, onDismiss: () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.6f),
        shape = MuseShapes.medium,
        modifier =
        Modifier
            .fillMaxWidth()
            .padding(horizontal = MusePaddings.contentGap),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = MusePaddings.contentGap, vertical = MusePaddings.tightGap),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = MuseIcons.pin,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(MuseIconSizes.iconSmall),
            )
            Text(
                text = io.zer0.muse.transformer.InternalMarkupSanitizer.plainTextPreview(content),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier =
                Modifier
                    .weight(1f, fill = false)
                    .padding(start = MusePaddings.tightGap),
            )
            MuseCapsuleButton(
                text = stringResource(R.string.common_close),
                onClick = onDismiss,
                variant = IosCapsuleButtonVariant.Text,
                fillWidth = false,
            )
        }
    }
}

/** v2.x: 委员会对话框 — 从主对话召唤一组助手开临时群聊讨论,结论回灌本条会话。 */
@Composable
fun CommitteeDialog(
    assistants: List<io.zer0.muse.data.assistant.AssistantEntity>,
    onDismiss: () -> Unit,
    onConfirm: (memberIds: List<String>, topic: String) -> Unit,
) {
    var selectedIds by rememberSaveable { mutableStateOf(setOf<String>()) }
    var topic by rememberSaveable { mutableStateOf("") }
    val canConfirm = selectedIds.size >= 2 && topic.isNotBlank()
    MuseDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.chat_committee),
        content = {
            Text(
                text = stringResource(R.string.chat_committee_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(12.dp))
            MuseTextField(
                value = topic,
                onValueChange = { topic = it },
                label = { Text(stringResource(R.string.chat_committee_topic)) },
                singleLine = false,
                maxLines = 3,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(12.dp))
            Text(
                text = stringResource(R.string.chat_committee_members),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))
            LazyRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                contentPadding = PaddingValues(horizontal = 2.dp),
            ) {
                items(assistants, key = { it.id }) { assistant ->
                    val selected = assistant.id in selectedIds
                    MuseChip(
                        selected = selected,
                        onClick = {
                            selectedIds = if (selected) selectedIds - assistant.id else selectedIds + assistant.id
                        },
                        label = assistant.name,
                    )
                }
            }
        },
        confirmText = stringResource(R.string.chat_committee_start),
        onConfirm = { if (canConfirm) onConfirm(selectedIds.toList(), topic.trim()) },
        dismissText = stringResource(R.string.common_cancel),
        onDismiss = onDismiss,
    )
}

// 小手机聊天使用自己的顶栏，返回时回到小手机。

/**
 * 小手机内嵌聊天页顶栏。
 *
 * 与完整页面/Agent Tab 的玻璃岛顶栏刻意分开：角色扮演用户在小手机里期待的是
 * "我在用手机跟这个人聊天"，所以这里用 IM 风格的实色栏 + 头像 + 名称，
 * 返回回到小手机，而不是主 App 的会话列表。
 *
 * 不显示模型名、token、工具状态等调试信息——那些属于完整页面。
 */
@Composable
internal fun MiniPhoneChatTopBar(title: String, subtitle: String?, avatarUrl: String?, onBack: (() -> Unit)?) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (onBack != null) {
                MuseTopBarIconButton(
                    icon = MuseIcons.arrowLeft,
                    contentDescription = stringResource(R.string.action_back),
                    onClick = onBack,
                )
            } else {
                Spacer(Modifier.width(MuseIconSizes.touchTarget))
            }
            Spacer(Modifier.width(4.dp))
            // 头像：有图用图，无图用名字首字占位
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                if (!avatarUrl.isNullOrBlank()) {
                    coil.compose.AsyncImage(
                        model = avatarUrl,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    Text(
                        text = title.avatarInitial(),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                }
            }
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!subtitle.isNullOrBlank()) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Spacer(Modifier.width(MuseIconSizes.touchTarget))
        }
    }
}

/** 顶栏（玻璃岛）的视觉高度。 */
