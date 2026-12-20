package io.zer0.muse.ui.groupchat

import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import io.zer0.muse.R
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.groupchat.GROUP_ASSIGNMENT_LIMIT
import io.zer0.muse.data.groupchat.GroupChatMessageEntity
import io.zer0.muse.data.groupchat.GroupMemberParticipation
import io.zer0.muse.data.groupchat.GroupParticipation
import io.zer0.muse.data.groupchat.groupMemberLabel
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.settings.SettingsSwitchRow
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.surface.MuseListItem
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseDateFormats
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import java.util.Date
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun Ui106GroupMembers(
    memberIds: List<String>,
    assistantsById: Map<String, AssistantEntity>,
    observerIds: Set<String>,
    hostId: String?,
    chatName: String?,
    discussionMode: String?,
    recentByMember: Map<String, GroupChatMessageEntity>,
    mentionableMembers: Set<String>,
    onMention: ((AssistantEntity) -> Unit)?,
    onOpenRecent: ((String) -> Unit)?,
    participation: GroupParticipation,
    onSaveParticipation: (suspend (AssistantEntity, String?, Boolean?) -> Boolean)?,
    onDismiss: () -> Unit,
    onEdit: () -> Unit,
) {
    var selectedId by rememberSaveable { mutableStateOf<String?>(null) }
    val roster = remember(memberIds, assistantsById) { memberIds.mapNotNull(assistantsById::get) }
    val selected = selectedId?.takeIf { it in memberIds }?.let(assistantsById::get)
    val rosterScroll = rememberScrollState()
    val detailScroll = key(selected?.id) { rememberScrollState() }
    var restoreMember by remember { mutableStateOf<String?>(null) }
    val keyboard = androidx.compose.ui.platform.LocalInputModeManager.current
    androidx.compose.runtime.LaunchedEffect(selectedId, selected) {
        if (selected == null) selectedId = null
    }
    val close: () -> Unit = {
        if (selected == null) {
            onDismiss()
        } else {
            if (keyboard.inputMode == androidx.compose.ui.input.InputMode.Keyboard) restoreMember = selected.id
            selectedId = null
        }
    }
    val mention = onMention?.takeIf { selected != null && selected.id in mentionableMembers }

    MuseDialog(
        title = selected?.let { groupMemberLabel(it, roster) } ?: stringResource(R.string.groupchat_tool_members),
        onDismissRequest = close,
        confirmText = stringResource(
            if (selected == null) R.string.groupchat_edit_members else R.string.groupchat_tool_mention,
        ),
        onConfirm = if (selected == null) onEdit else mention?.let { action -> { action(selected) } },
        dismissText = stringResource(if (selected == null) R.string.common_close else R.string.action_back),
        onDismiss = close,
        scrollContent = false,
        content = {
            Column(
                modifier = Modifier.fillMaxWidth().verticalScroll(if (selected == null) rosterScroll else detailScroll),
                verticalArrangement = Arrangement.spacedBy(MusePaddings.itemGap),
            ) {
                if (selected == null) {
                    if (!chatName.isNullOrBlank()) {
                        Column(verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap)) {
                            Ui106GroupHeading(chatName)
                            if (discussionMode != null) {
                                val mode = stringResource(ui106GroupDiscussionMode(discussionMode))
                                Text(
                                    text = stringResource(R.string.ui106_group_mode_summary, mode),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                        }
                    }
                    if (memberIds.isEmpty()) {
                        Text(
                            text = stringResource(R.string.groupchat_no_members),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    } else {
                        val multipleMissing = memberIds.count { it !in assistantsById } > 1
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            color = MaterialTheme.colorScheme.surfaceContainer,
                            shape = MuseShapes.medium,
                        ) {
                            Column {
                                memberIds.forEachIndexed { index, id ->
                                    if (index > 0) HorizontalDivider(thickness = MuseBorderWidth.hairline)
                                    val assistant = assistantsById[id]
                                    val label = assistant?.let { groupMemberLabel(it, roster) } ?: if (multipleMissing) {
                                        stringResource(R.string.groupchat_missing_member_id, id)
                                    } else {
                                        stringResource(R.string.groupchat_member_missing)
                                    }
                                    key(id) {
                                        val trigger = remember { androidx.compose.ui.focus.FocusRequester() }
                                        if (restoreMember == id && assistant != null) {
                                            androidx.compose.runtime.LaunchedEffect(id) {
                                                androidx.compose.runtime.withFrameNanos { }
                                                trigger.requestFocus()
                                                restoreMember = null
                                            }
                                        }
                                        MuseListItem(
                                            modifier = Modifier.focusRequester(trigger).testTag("ui106-group-member-$id"),
                                            onClick = assistant?.let { { selectedId = id } },
                                            headlineContent = { Text(label) },
                                            supportingContent = if (assistant != null) {
                                                {
                                                    val policy = participation.member(id, assistant.createdAt)
                                                    Text(
                                                        if (assistant.enabled && assistant.allowGroupChat && policy.paused && id !in observerIds) {
                                                            stringResource(R.string.ui107_group_paused)
                                                        } else {
                                                            policy.assignment.ifBlank {
                                                                stringResource(ui106GroupMemberRole(assistant, observerIds, hostId))
                                                            }
                                                        },
                                                        maxLines = 2,
                                                        overflow = TextOverflow.Ellipsis,
                                                    )
                                                }
                                            } else {
                                                null
                                            },
                                            leadingContent = { Ui106GroupMemberAvatar(assistant) },
                                            trailingContent = if (assistant != null) {
                                                { Ui106GroupMemberChevron() }
                                            } else {
                                                null
                                            },
                                        )
                                    }
                                }
                            }
                        }
                    }
                } else {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(MusePaddings.itemGap),
                    ) {
                        Ui106GroupMemberAvatar(selected)
                        Text(
                            text = stringResource(ui106GroupMemberRole(selected, observerIds, hostId)),
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                    val policy = participation.member(selected.id, selected.createdAt)
                    key(selected.id, selected.createdAt) {
                        GroupMemberParticipationControls(
                            member = selected,
                            policy = policy,
                            isObserver = selected.id in observerIds,
                            save = onSaveParticipation,
                        )
                    }
                    val recent = recentByMember[selected.id]
                    if (recent != null && onOpenRecent != null) {
                        Ui106GroupHeading(stringResource(R.string.ui106_group_recent_message))
                        Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = MuseShapes.medium) {
                            MuseListItem(
                                onClick = { onOpenRecent(recent.id) },
                                headlineContent = {
                                    Text(
                                        text = groupMessageText(recent).ifBlank { stringResource(R.string.quote_no_text) },
                                        maxLines = 3,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                },
                                supportingContent = {
                                    Text(MuseDateFormats.dateTimeShort().format(Date(recent.timestamp)))
                                },
                                trailingContent = { Ui106GroupMemberChevron() },
                            )
                        }
                    }
                }
            }
        },
    )
}

private fun ui106GroupMemberRole(member: AssistantEntity, observerIds: Set<String>, hostId: String?): Int = when {
    !member.enabled || !member.allowGroupChat -> R.string.groupchat_member_unavailable
    member.id in observerIds -> R.string.groupchat_member_observer
    member.id == hostId -> R.string.groupchat_member_host
    else -> R.string.groupchat_member_speaker
}

@Composable
private fun Ui106GroupMemberAvatar(member: AssistantEntity?) {
    if (member != null) {
        GroupMentionAvatar(member)
    } else {
        Icon(
            imageVector = MuseIcons.user,
            contentDescription = null,
            modifier = Modifier.padding(MusePaddings.tightGap).size(MuseIconSizes.icon),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun Ui106GroupMemberChevron() {
    Icon(
        imageVector = MuseIcons.chevronRight,
        contentDescription = null,
        modifier = Modifier.size(MuseIconSizes.iconSmall),
        tint = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun GroupMemberParticipationControls(
    member: AssistantEntity,
    policy: GroupMemberParticipation,
    isObserver: Boolean,
    save: (suspend (AssistantEntity, String?, Boolean?) -> Boolean)?,
) {
    val scope = rememberCoroutineScope()
    var editing by rememberSaveable { mutableStateOf(false) }
    var assignment by rememberSaveable { mutableStateOf(policy.assignment) }
    var saving by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val editAllowed = save != null && member.enabled && member.allowGroupChat
    fun commit(nextAssignment: String? = null, paused: Boolean? = null) {
        if (save == null || saving) return
        failed = false
        saving = true
        scope.launch {
            try {
                failed = !save(member, nextAssignment, paused)
                if (!failed && nextAssignment != null) editing = false
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                io.zer0.common.Logger.w("GroupParticipation", "Could not save member participation", error)
                failed = true
            } finally {
                saving = false
            }
        }
    }

    MuseListItem(
        headlineContent = { Text(stringResource(R.string.ui107_group_assignment)) },
        supportingContent = policy.assignment.takeIf(String::isNotBlank)?.let { text -> { Text(text) } },
        onClick = if (editAllowed) {
            {
                assignment = policy.assignment
                failed = false
                editing = true
            }
        } else null,
        trailingContent = if (editAllowed) { { Ui106GroupMemberChevron() } } else null,
    )
    if (!isObserver) {
        SettingsSwitchRow(
            title = stringResource(R.string.ui107_group_participate),
            subtitle = if (policy.paused) stringResource(R.string.ui107_group_pause_hint) else null,
            checked = !policy.paused,
            enabled = editAllowed && !saving,
            onCheckedChange = { commit(paused = !it) },
            titleMaxLines = 2,
        )
    }
    if (failed && !editing) Text(stringResource(R.string.common_save_failed), color = MaterialTheme.colorScheme.error)
    if (editing && editAllowed) {
        MuseDialog(
            title = stringResource(R.string.ui107_group_assignment),
            onDismissRequest = { if (!saving) editing = false },
            confirmText = stringResource(R.string.common_save),
            confirmEnabled = !saving && assignment.trim().length <= GROUP_ASSIGNMENT_LIMIT,
            onConfirm = { commit(nextAssignment = assignment) },
            content = {
                MuseTextField(
                    value = assignment,
                    onValueChange = { assignment = it },
                    enabled = !saving,
                    label = { Text(stringResource(R.string.ui107_group_assignment)) },
                    minLines = 3,
                    isError = failed || assignment.trim().length > GROUP_ASSIGNMENT_LIMIT,
                    supportingText = {
                        Text(
                            if (failed) stringResource(R.string.common_save_failed)
                            else stringResource(R.string.ui107_group_assignment_limit, GROUP_ASSIGNMENT_LIMIT),
                        )
                    },
                )
            },
        )
    }
}
