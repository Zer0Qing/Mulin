package io.zer0.muse.ui.common

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import io.zer0.muse.R
import io.zer0.muse.data.BriefingConversations
import io.zer0.muse.data.BriefingPlacement
import io.zer0.muse.data.DailyBriefingRecord
import io.zer0.muse.ui.chat.ChatMoreActionSheet
import io.zer0.muse.ui.chat.ChatMoreRow
import io.zer0.muse.ui.common.icons.MuseIcons

internal class BriefingRecordActions(
    val onMenu: () -> Unit,
    val onPreview: (() -> Unit) -> Unit,
    val onOpenSource: () -> Unit,
    val onContinue: (() -> Unit)? = null,
    val onOpenReason: (() -> Unit)? = null,
)

internal enum class BriefingMenuAction {
    SOURCE, CONTINUE, TODOS, OBSERVATION, REASON, HIDE, REDUCE,
}

internal class BriefingMenuState(
    val canContinue: Boolean,
    val interestsReady: Boolean,
    val reduced: Boolean,
)

@Composable
internal fun BriefingRecordMenu(
    entry: DailyBriefingRecord,
    conversations: BriefingConversations,
    state: BriefingMenuState,
    onDismiss: () -> Unit,
    onAction: (BriefingMenuAction) -> Unit,
) {
    val live = rememberBriefingContent(entry, conversations, includeImage = false)
    val available = live as? BriefingConversations.Content.Available
    val readable = entry.source == null || available != null
    val hasTopic = entry.assistantId != null && entry.topicId != null
    val rows = buildList {
        if (available != null) {
            add(BriefingMenuRow(BriefingMenuAction.SOURCE, MuseIcons.externalLink, R.string.user_inbox_open_original))
            if (entry.isFollowUp) {
                add(BriefingMenuRow(BriefingMenuAction.TODOS, MuseIcons.calendar, R.string.ui106_daily_view_session_todos))
            }
            if (available.canRecordObservation) {
                add(BriefingMenuRow(BriefingMenuAction.OBSERVATION, MuseIcons.eye, R.string.ui107_observation_title))
            }
        }
        if (readable && state.canContinue) {
            add(BriefingMenuRow(
                BriefingMenuAction.CONTINUE,
                MuseIcons.arrowRight,
                if (entry.source == null) R.string.daily_briefing_continue else R.string.mu316_dailyui_continue,
            ))
        }
        if (readable) add(BriefingMenuRow(BriefingMenuAction.REASON, MuseIcons.info, R.string.ux91_daily_why))
        if (readable && entry.assistantId != null) {
            if (hasTopic && state.interestsReady) {
                add(BriefingMenuRow(
                    BriefingMenuAction.REDUCE,
                    MuseIcons.circleMinus,
                    if (state.reduced) R.string.ui107_interests_undo_reduce else R.string.ui107_interests_reduce,
                ))
            } else if (!hasTopic && entry.source != null) {
                add(BriefingMenuRow(BriefingMenuAction.REDUCE, MuseIcons.circleMinus, R.string.ux91_daily_reduce))
            }
        }
        if (entry.placement == BriefingPlacement.FEED) {
            add(BriefingMenuRow(BriefingMenuAction.HIDE, MuseIcons.eyeOff, R.string.ux91_daily_hide_action, destructive = true))
        }
    }
    ChatMoreActionSheet(
        quickActions = emptyList(),
        sessionRows = rows.map { row ->
            ChatMoreRow.Action(
                key = row.action.name,
                icon = row.icon,
                label = stringResource(row.label),
                destructive = row.destructive,
                onClick = { onAction(row.action) },
            )
        },
        toolRows = emptyList(),
        onDismiss = onDismiss,
    )
}

private class BriefingMenuRow(
    val action: BriefingMenuAction,
    val icon: ImageVector,
    @StringRes val label: Int,
    val destructive: Boolean = false,
)
