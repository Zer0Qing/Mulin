package io.zer0.muse.ui.groupchat

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import io.zer0.muse.R
import io.zer0.muse.asr.ASRStatus
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.groupchat.groupMemberLabel
import io.zer0.muse.data.groupchat.groupMention
import io.zer0.muse.ui.chat.ComposerDraftActions
import io.zer0.muse.ui.chat.ComposerHostOptions
import io.zer0.muse.ui.chat.ComposerVoiceInput
import io.zer0.muse.ui.chat.InputBar
import io.zer0.muse.ui.chat.InputBarCallbacks
import io.zer0.muse.ui.chat.MuseInputState
import io.zer0.muse.ui.common.form.MuseAnchoredMenu
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.surface.MuseListItem
import io.zer0.muse.ui.theme.LocalLiquidGlass
import io.zer0.muse.ui.theme.MuseHaptics
import io.zer0.muse.ui.theme.MuseIconSizes

@Composable
internal fun GroupChatInputBar(
    chatId: String,
    text: String,
    enabled: Boolean,
    sending: Boolean,
    generating: Boolean,
    stopping: Boolean,
    canSend: Boolean,
    hasAttachments: Boolean,
    canOpenTools: Boolean,
    meetingAvailable: Boolean,
    members: List<AssistantEntity>,
    onTextChange: (String) -> Unit,
    onSend: () -> Unit,
    onStop: () -> Unit,
    onOpenTools: () -> Unit,
    meetingSheet: @Composable (onDismiss: () -> Unit) -> Unit,
    draftActions: ComposerDraftActions? = null,
    voice: ComposerVoiceInput? = null,
    enterToSend: Boolean = false,
): Unit = key(chatId) {
    var showMeetingSheet by rememberSaveable { mutableStateOf(false) }
    val haptic = LocalHapticFeedback.current
    val onOpenMeetingSheet = {
        MuseHaptics.light(haptic)
        showMeetingSheet = true
    }
    var showMentionMenu by remember { mutableStateOf(false) }
    var caretTick by remember { mutableIntStateOf(0) }
    val mentionQuery = remember(text) {
        val index = text.lastIndexOf('@')
        if (index < 0) null else text.substring(index + 1).takeUnless { it.any(Char::isWhitespace) }
    }
    val matchingMembers = remember(mentionQuery, members) {
        when {
            mentionQuery == null -> emptyList()
            mentionQuery.isEmpty() -> members.sortedByDescending { it.name.length }
            else -> members.filter { it.name.contains(mentionQuery, ignoreCase = true) }
                .sortedByDescending { it.name.length }
        }.take(8)
    }
    LaunchedEffect(mentionQuery) {
        showMentionMenu = mentionQuery != null
    }
    val canUseTools = enabled && !sending
    val glassConfig = LocalLiquidGlass.current
    InputBar(
        voiceAmplitudes = voice?.amplitudes,
        state = MuseInputState(
            text = text,
            isStreaming = generating,
            isQueueSaving = sending,
            reasoningSessionId = chatId,
            enterToSend = enterToSend,
            showMic = voice != null,
            isRecording = voice?.recording == true,
            asrStatus = voice?.status ?: ASRStatus.Idle,
            asrErrorMessage = voice?.error,
            autoFocus = false,
            pasteAsFileEnabled = false,
            glassConfig = glassConfig,
            glassActive = glassConfig.enabled,
        ),
        callbacks = InputBarCallbacks(
            onTextChanged = onTextChange,
            onSend = onSend,
            onStop = onStop,
            draftActions = draftActions,
            onStartRecording = { voice?.start?.invoke() == true },
            onStopRecording = { voice?.stop?.invoke() },
            onCancelRecording = { voice?.cancel?.invoke() },
        ),
        host = ComposerHostOptions(
            onOpenTools = onOpenTools,
            toolsEnabled = canUseTools && canOpenTools,
            inputEnabled = enabled,
            sendEnabled = canSend,
            hasAttachments = hasAttachments,
            sendProgressLabel = if (sending) stringResource(R.string.groupchat_sending) else null,
            stopProgressLabel = if (stopping) stringResource(R.string.groupchat_stopping) else null,
            caretAtEndTick = caretTick,
            anchoredContent = {
                MuseAnchoredMenu(
                    expanded = canUseTools && showMentionMenu && matchingMembers.isNotEmpty(),
                    onDismissRequest = { showMentionMenu = false },
                    focusable = false,
                ) {
                    matchingMembers.forEach { member ->
                        MuseListItem(
                            onClick = {
                                onTextChange(text.substringBeforeLast('@') + groupMention(member, members) + " ")
                                caretTick++
                                showMentionMenu = false
                            },
                            headlineContent = { Text(groupMemberLabel(member, members)) },
                            leadingContent = { GroupMentionAvatar(member) },
                        )
                    }
                }
            },
            expandedLeadingAction = { expanded ->
                MuseTactileButton(
                    icon = MuseIcons.users,
                    contentDescription = stringResource(R.string.groupchat_meeting),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    enabled = expanded && canUseTools && meetingAvailable,
                    onClick = onOpenMeetingSheet,
                    iconSize = MuseIconSizes.iconMedium,
                )
            },
        ),
    )
    if (showMeetingSheet && meetingAvailable) {
        meetingSheet { showMeetingSheet = false }
    }
}
