package io.zer0.muse.ui.quicknotes

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import io.zer0.muse.R
import io.zer0.muse.ui.common.form.MuseActionSheetRow
import io.zer0.muse.ui.common.form.MuseBottomSheet
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.theme.MusePaddings

/**
 * 快速提问的旧稿恢复列表。
 *
 * 过期的旧稿不会自动填进输入框，只在这里按时间倒序列出，由用户显式找回或删除；
 * 锁屏时调用方不应传入正文（[QuickAskDraftStore.opening] 在锁屏下返回空列表）。
 */
@Composable
internal fun QuickAskDraftRecoverySheet(
    drafts: List<QuickAskDraftRecord>,
    onDismiss: () -> Unit,
    onRecover: (QuickAskDraftRecord) -> Unit,
    onDelete: (QuickAskDraftRecord) -> Unit,
) {
    MuseBottomSheet(
        onDismissRequest = onDismiss,
        headerContent = {
            Text(
                stringResource(R.string.finish_h_quick_ask_recovery_title),
                modifier = Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleLarge,
            )
        },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(MusePaddings.itemGap)) {
            if (drafts.isEmpty()) {
                Text(
                    stringResource(R.string.finish_h_quick_ask_recovery_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            drafts.forEach { draft ->
                Column(verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap)) {
                    Text(draft.text, style = MaterialTheme.typography.bodyMedium, maxLines = 4)
                    MuseActionSheetRow(
                        text = stringResource(R.string.finish_h_quick_ask_recovery_recover),
                        icon = MuseIcons.chat,
                        onClick = { onRecover(draft) },
                    )
                    MuseActionSheetRow(
                        text = stringResource(R.string.finish_h_quick_ask_recovery_delete),
                        icon = MuseIcons.trash,
                        contentColor = MaterialTheme.colorScheme.error,
                        onClick = { onDelete(draft) },
                    )
                }
            }
        }
    }
}
