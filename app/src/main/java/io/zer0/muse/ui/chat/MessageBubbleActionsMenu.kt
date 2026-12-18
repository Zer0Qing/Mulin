package io.zer0.muse.ui.chat

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import io.zer0.muse.R
import io.zer0.muse.ui.common.icons.MuseIcons

@Composable
internal fun Ui106MessageActionsMenu(
    rows: List<ChatMoreRow.Action>,
    showLanguages: Boolean,
    onDismiss: () -> Unit,
) {
    val primaryIcons = listOf(
        MuseIcons.reply,
        MuseIcons.chevronRight,
        MuseIcons.stack,
        MuseIcons.square,
        MuseIcons.copy,
        MuseIcons.refresh,
    )
    val primary = if (showLanguages) rows else primaryIcons.flatMap { icon -> rows.filter { it.icon == icon } }
    ChatMoreActionSheet(
        quickActions = emptyList(),
        sessionRows = primary,
        toolRows = if (showLanguages) emptyList() else rows - primary.toSet(),
        sessionTitle = if (showLanguages) null else stringResource(R.string.chat_message_menu_actions),
        toolTitle = stringResource(R.string.chat_message_menu_content),
        onDismiss = onDismiss,
    )
}
