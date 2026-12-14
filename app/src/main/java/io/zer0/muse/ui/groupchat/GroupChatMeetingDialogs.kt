package io.zer0.muse.ui.groupchat

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import io.zer0.muse.R
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.groupchat.groupMemberLabel
import io.zer0.muse.schedule.GroupMeetingIssue
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.media.AssistantAvatar
import io.zer0.muse.ui.common.surface.MuseListItem
import io.zer0.muse.ui.theme.MuseAvatarSize
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.accentColors
import io.zer0.muse.ui.theme.MusePaddings

@StringRes
internal fun GroupMeetingIssue.messageRes(): Int = when (this) {
    GroupMeetingIssue.BUSY -> R.string.groupchat_meeting_busy
    GroupMeetingIssue.UNAVAILABLE -> R.string.groupchat_meeting_unavailable
    GroupMeetingIssue.RESTORING -> R.string.groupchat_meeting_restoring
    GroupMeetingIssue.NO_MEMBERS -> R.string.groupchat_meeting_no_assistants
    GroupMeetingIssue.NO_PUBLIC_MESSAGES -> R.string.groupchat_summary_no_public_messages
    GroupMeetingIssue.VOTE_FAILED -> R.string.groupchat_vote_failed
    GroupMeetingIssue.SUMMARY_FAILED -> R.string.groupchat_summary_failed
}

@Composable
internal fun GroupVoteDialog(chatId: String, hasParticipants: Boolean, onDismiss: () -> Unit, onStart: (String) -> GroupMeetingIssue?) {
    var topic by rememberSaveable(chatId) { mutableStateOf("") }
    var issue by rememberSaveable(chatId) { mutableStateOf<GroupMeetingIssue?>(null) }
    MuseDialog(
        title = stringResource(R.string.groupchat_vote_title),
        onDismissRequest = onDismiss,
        confirmText = stringResource(R.string.groupchat_vote),
        confirmEnabled = topic.isNotBlank() && hasParticipants,
        onConfirm = {
            val rejection = onStart(topic.trim())
            if (rejection == null) onDismiss() else issue = rejection
        },
        content = {
            Column(verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap)) {
                MuseTextField(
                    value = topic,
                    onValueChange = { topic = it },
                    label = { Text(stringResource(R.string.groupchat_vote_topic)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                MeetingIssueText(if (hasParticipants) issue else GroupMeetingIssue.NO_MEMBERS)
            }
        },
    )
}

@Composable
internal fun GroupSummaryDialog(
    chatId: String,
    candidates: List<AssistantEntity>,
    onDismiss: () -> Unit,
    onStart: (String) -> GroupMeetingIssue?,
) {
    var chosenId by rememberSaveable(chatId) { mutableStateOf<String?>(null) }
    var issue by rememberSaveable(chatId) { mutableStateOf<GroupMeetingIssue?>(null) }
    val selectedId = chosenId ?: candidates.firstOrNull()?.id
    val canStart = candidates.any { it.id == selectedId }
    MuseDialog(
        title = stringResource(R.string.groupchat_summary_title),
        onDismissRequest = onDismiss,
        confirmText = stringResource(R.string.groupchat_summary_start),
        confirmEnabled = canStart,
        onConfirm = {
            if (selectedId != null && canStart) {
                val rejection = onStart(selectedId)
                if (rejection == null) onDismiss() else issue = rejection
            }
        },
        content = {
            Column(verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap)) {
                if (candidates.isNotEmpty()) {
                    Text(
                        text = stringResource(R.string.groupchat_summary_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        shape = MuseShapes.medium,
                    ) {
                        Column(Modifier.selectableGroup()) {
                            candidates.forEachIndexed { index, assistant ->
                                if (index > 0) HorizontalDivider(thickness = MuseBorderWidth.hairline)
                                val selected = selectedId == assistant.id
                                MuseListItem(
                                    modifier = Modifier
                                        .testTag("ui106-group-summary-member-${assistant.id}")
                                        .selectable(selected = selected, role = Role.RadioButton) {
                                            chosenId = assistant.id
                                            issue = null
                                        },
                                    headlineContent = { Text(groupMemberLabel(assistant, candidates)) },
                                    leadingContent = { GroupMentionAvatar(assistant) },
                                    trailingContent = if (selected) {
                                        {
                                            Icon(
                                                imageVector = MuseIcons.check,
                                                contentDescription = null,
                                                tint = MaterialTheme.accentColors.accent,
                                                modifier = Modifier.size(MuseIconSizes.iconSmall),
                                            )
                                        }
                                    } else {
                                        null
                                    },
                                )
                            }
                        }
                    }
                }
                MeetingIssueText(if (canStart) issue else GroupMeetingIssue.NO_MEMBERS)
            }
        },
    )
}

@Composable
internal fun GroupMemberPickerDialog(
    @StringRes title: Int,
    members: List<AssistantEntity>,
    onDismiss: () -> Unit,
    showMentionAvatars: Boolean = false,
    onPick: (AssistantEntity) -> Unit,
) {
    MuseDialog(
        title = stringResource(title),
        onDismissRequest = onDismiss,
        dismissText = stringResource(R.string.common_cancel),
        content = {
            if (members.isEmpty()) {
                Text(stringResource(R.string.groupchat_no_members), style = MaterialTheme.typography.bodyMedium)
            } else {
                members.forEach { member ->
                    MuseListItem(
                        modifier = Modifier.testTag("ui106-group-pick-member-${member.id}"),
                        onClick = {
                            onPick(member)
                            onDismiss()
                        },
                        headlineContent = { Text(groupMemberLabel(member, members)) },
                        leadingContent = if (showMentionAvatars) {
                            { GroupMentionAvatar(member) }
                        } else {
                            null
                        },
                    )
                }
            }
        },
    )
}

@Composable
internal fun GroupMentionAvatar(member: AssistantEntity) {
    AssistantAvatar(
        assistant = member,
        avatarSize = MuseAvatarSize.inline,
        showBuiltInBotPortrait = true,
        modifier = Modifier.clearAndSetSemantics {},
    )
}

@Composable
private fun MeetingIssueText(issue: GroupMeetingIssue?) {
    if (issue != null) {
        Text(
            stringResource(issue.messageRes()),
            color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
        )
    }
}
