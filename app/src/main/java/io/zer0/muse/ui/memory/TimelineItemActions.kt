@file:Suppress("FunctionNaming") // Compose 组件名按惯例大写开头（与项目内其它 UI 文件一致）

package io.zer0.muse.ui.memory

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import io.zer0.muse.R
import io.zer0.muse.ui.common.form.MuseBottomSheet
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.settings.ConfirmDeleteDialog
import io.zer0.muse.ui.common.surface.MuseDivider
import io.zer0.muse.ui.theme.MuseSpacing

@Composable
internal fun TimelineItemActions(
    target: TimelineItem,
    onDelete: (MemoryItem) -> Unit,
    onDismiss: () -> Unit,
    onSelectMultiple: ((MemoryItem) -> Unit)? = null,
    onInspect: (() -> Unit)? = null,
) {
    var confirming by remember(target.id) { mutableStateOf(false) }
    // 同一次长按里的删除目标固定不变,确认框与面板共用同一份还原结果
    val routable = remember(target) { target.toMemoryItem() }
    if (confirming) {
        // 2026-11-20(P3-5):经验条目的确认框标题此前一律写「删除记忆」,
        // 删的是经验库里的条目,标题对不上,用户会以为删错了东西。
        val deleteTitle =
            if (target.source == "Experience") {
                stringResource(R.string.memory_delete_experience_title)
            } else {
                stringResource(R.string.memory_delete_confirm_title)
            }
        ConfirmDeleteDialog(
            title = deleteTitle,
            itemName = routable.title.ifBlank { routable.content },
            consequence = stringResource(R.string.memory_delete_consequence),
            onConfirm = {
                confirming = false
                onDelete(routable)
            },
            onDismiss = onDismiss,
        )
        return
    }
    MuseBottomSheet(
        onDismissRequest = onDismiss,
        headerContent = {
            Text(
                text = memoryItemNameHint(target.content),
                style = MaterialTheme.typography.titleMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(bottom = MuseSpacing.sm),
            )
        },
    ) {
        Ui106MemoryPanel {
            Column(verticalArrangement = Arrangement.Top) {
                onInspect?.let { inspect ->
                    Ui106MemoryRow(
                        icon = MuseIcons.fileText,
                        title = stringResource(R.string.memory_audit_title),
                        onClick = inspect,
                    )
                    MuseDivider(startIndent = MuseSpacing.md)
                }
                onSelectMultiple?.let { select ->
                    Ui106MemoryRow(
                        icon = MuseIcons.circleCheck,
                        title = stringResource(R.string.memory_menu_multi_select),
                        onClick = { select(routable) },
                    )
                    MuseDivider(startIndent = MuseSpacing.md)
                }
                Ui106MemoryRow(
                    icon = MuseIcons.trash,
                    title = stringResource(R.string.common_delete),
                    destructive = true,
                    onClick = { confirming = true },
                )
            }
        }
    }
}

/**
 * 时间轴卡片 → 可被记忆条目动作分派消费的条目。
 *
 * 卡片为了布局只留了展示字段,删除要回到 [TimelineItem.itemId] + [TimelineItem.scope];
 * 摘要条目的 itemId 就是会话 id,所以删的是长按的那一条而不是别的会话。
 * 卡片不展示标题,确认框点名用正文首行截断后的短名。
 */
internal fun TimelineItem.toMemoryItem(): MemoryItem = MemoryItem(
    id = itemId,
    title = memoryItemNameHint(content),
    content = content,
    tags = tags,
    time = createdAt,
    source = source,
    importance = importance,
    sessionId = sessionId,
    createdAt = createdAt,
    scope = scope,
)

/** 长记忆的正文首行截断成一句可读的名字(面板标题 / 确认框点名共用)。 */
internal fun memoryItemNameHint(content: String): String =
    content.lineSequence().firstOrNull { it.isNotBlank() }?.take(TIMELINE_ACTION_NAME_MAX).orEmpty()

private const val TIMELINE_ACTION_NAME_MAX = 40
