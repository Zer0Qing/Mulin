package io.zer0.muse.ui.groupchat

import io.zer0.muse.ui.chat.withoutPendingReplyMarker
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import io.zer0.common.avatarInitial
import io.zer0.muse.R
import io.zer0.muse.data.ChatPreferences
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.schedule.GroupMeetingAction
import io.zer0.muse.schedule.GroupRoundPhase
import io.zer0.muse.transformer.InternalMarkupSanitizer
import io.zer0.muse.ui.common.chat.AssistantMessageSurface
import io.zer0.muse.ui.common.chat.ConversationReplyProcess
import io.zer0.muse.ui.common.chat.MuseMoodCard
import io.zer0.muse.ui.common.chat.MuseReplyWaiting
import io.zer0.muse.ui.common.chat.chatMessageBodyColors
import io.zer0.muse.ui.common.chat.rememberReplyElapsed
import io.zer0.muse.ui.markdown.MarkdownText
import io.zer0.muse.ui.theme.BubbleRole
import io.zer0.muse.ui.theme.ChatBodyTypography
import io.zer0.muse.ui.theme.LocalBubbleSurfaceColor
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseBubbleStyles
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.rememberBubbleColors

internal enum class GroupLiveReplyPhase { WAITING, REASONING, OPERATING, REPLYING }

internal data class GroupLiveReply(
    val speakerId: String?,
    val speaker: AssistantEntity?,
    val speakerName: String?,
    val turnStartedAt: Long?,
    val whisper: Boolean,
    val meetingAction: GroupMeetingAction?,
    val reasoning: GroupChatActivityHub.StreamingReasoning?,
    val content: String?,
    val mood: String? = null,
    val process: GroupLiveProcess? = null,
) {
    val phase: GroupLiveReplyPhase
        get() = when {
            process?.data?.operations?.any { it.status.isOpen } == true -> GroupLiveReplyPhase.OPERATING
            content != null -> GroupLiveReplyPhase.REPLYING
            reasoning != null -> GroupLiveReplyPhase.REASONING
            process?.data?.operations?.isNotEmpty() == true -> GroupLiveReplyPhase.OPERATING
            else -> GroupLiveReplyPhase.WAITING
        }
}

internal fun GroupChatUiState.liveReplyFor(chatId: String): GroupLiveReply? {
    if (historyChatId != chatId || !isAgentResponding || stoppingGeneration || roundPhase == GroupRoundPhase.PAUSED) return null

    val speakerId = currentSpeakerId ?: currentSpeaker?.id
    val turnStartedAt = currentTurnStartedAt
    val activity = activities.firstOrNull { it.assistantId == speakerId }
    if (activity != null && (turnStartedAt == null || activity.updatedAt >= turnStartedAt) &&
        (activity.status == AgentActivityStatus.ERROR || activity.status == AgentActivityStatus.NO_REPLY)
    ) {
        return null
    }

    val messageType = when (meetingAction) {
        GroupMeetingAction.VOTE -> "vote"
        GroupMeetingAction.SUMMARY -> "summary"
        null -> "normal"
    }
    if (speakerId != null && turnStartedAt != null && currentMessages.asReversed().any { message ->
            message.chatId == chatId && message.timestamp >= turnStartedAt && message.senderType == "assistant" &&
                message.senderId == speakerId && message.messageType == messageType &&
                (message.whisperTargetId != null) == isWhispering
        }
    ) {
        return null
    }

    val speakerActiveAt = activity?.takeIf {
        it.status == AgentActivityStatus.VIEWING || it.status == AgentActivityStatus.REPLYING
    }?.updatedAt ?: turnStartedAt
    val speakerReasoning = streamingReasoning?.takeIf {
        val startedAt = it.startedAtMs
        speakerId == null || startedAt == null || speakerActiveAt == null || startedAt >= speakerActiveAt
    }
    val rawContent = streamingContent.orEmpty()
    val visibleReasoning = speakerReasoning?.takeIf { InternalMarkupSanitizer.stripForDisplay(it.text).isNotBlank() }
    val process = streamingReasoning?.process?.takeIf {
        !isWhispering && meetingAction == null && speakerId == it.speakerId &&
            (speakerActiveAt == null || it.epochStartedAt >= speakerActiveAt) &&
            (chatPreferences.showToolCallDetails || chatPreferences.showReasoning)
    }?.let {
        if (chatPreferences.showToolCallDetails) it else it.copy(data = it.data.copy(operations = emptyList(), toolSpanMs = null))
    }
    return GroupLiveReply(
        speakerId = speakerId,
        speaker = currentSpeaker,
        speakerName = currentSpeaker?.name?.takeIf(String::isNotBlank) ?: activity?.assistantName?.takeIf(String::isNotBlank),
        turnStartedAt = turnStartedAt,
        whisper = isWhispering,
        meetingAction = meetingAction,
        reasoning = visibleReasoning.takeIf { chatPreferences.showReasoning },
        content = InternalMarkupSanitizer.stripForDisplay(rawContent).withoutPendingReplyMarker().takeIf(String::isNotBlank),
        process = process,
        mood = InternalMarkupSanitizer.extractMood(rawContent)
            ?: speakerReasoning?.text?.let(InternalMarkupSanitizer::extractMood),
    )
}

@Composable
internal fun GroupChatLiveReply(
    reply: GroupLiveReply,
    chatPrefs: ChatPreferences,
    isProcessExpanded: Boolean? = null,
    onToggleProcessExpanded: (() -> Unit)? = null,
) {
    val bubbleless = chatPrefs.assistantBubbleless
    val fullWidth = bubbleless || chatPrefs.bubbleFullWidth
    val name = reply.speakerName ?: stringResource(R.string.groupchat_speaker)
    val colors = rememberBubbleColors(chatPrefs, BubbleRole.GROUP_ASSISTANT)
    val bodyColor = if (bubbleless) MaterialTheme.colorScheme.onSurface else colors.content
    val bodyStyle = ChatBodyTypography.style(MaterialTheme.typography.bodyMedium, chatPrefs)
    val phase = stringResource(
        when (reply.phase) {
            GroupLiveReplyPhase.WAITING -> R.string.groupchat_preparing_reply
            GroupLiveReplyPhase.REASONING -> R.string.groupchat_reasoning_live
            GroupLiveReplyPhase.OPERATING -> R.string.ux91_traceui_operating
            GroupLiveReplyPhase.REPLYING -> R.string.groupchat_replying
        },
    )
    val meetingStatus = when (reply.meetingAction) {
        GroupMeetingAction.VOTE -> stringResource(R.string.groupchat_vote_running)
        GroupMeetingAction.SUMMARY -> stringResource(R.string.groupchat_summary_running)
        null -> null
    }
    val whisperStatus = if (reply.whisper) {
        stringResource(
            if (reply.phase == GroupLiveReplyPhase.WAITING) R.string.groupchat_whisper_running else R.string.groupchat_whisper_reply,
        )
    } else {
        null
    }
    val context = whisperStatus ?: meetingStatus
    val announcedPhase = when {
        reply.phase == GroupLiveReplyPhase.WAITING && context != null -> null
        reply.phase == GroupLiveReplyPhase.REPLYING && whisperStatus != null -> null
        else -> phase
    }
    val announcement = listOfNotNull(name, context, announcedPhase).joinToString(", ")
    GroupAssistantMessageLayout(
        assistant = reply.speaker,
        name = name,
        fullWidth = fullWidth,
        maxWidth = MuseBubbleStyles.maxBubbleWidth(),
        fallbackInitial = reply.speakerName?.avatarInitial()?.takeIf { it.isNotBlank() },
        nameModifier = Modifier.clearAndSetSemantics {
            contentDescription = announcement
            liveRegion = LiveRegionMode.Polite
        },
    ) {
        if (whisperStatus != null) {
            GroupWhisperLabel(whisperStatus, Modifier.clearAndSetSemantics {})
        } else if (meetingStatus != null) {
            Text(
                text = meetingStatus,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.clearAndSetSemantics {}.padding(start = MusePaddings.tightGap),
            )
        }
        if (chatPrefs.showMoodBlock && !reply.mood.isNullOrBlank()) {
            var expanded by remember(reply.speakerId, reply.turnStartedAt) {
                mutableStateOf(chatPrefs.moodExpandedByDefault)
            }
            MuseMoodCard(
                mood = reply.mood,
                expanded = expanded,
                onToggle = { expanded = !expanded },
                translucentBackground = chatPrefs.translucentMoodBackground,
                modifier = Modifier.padding(bottom = MusePaddings.tightGap),
                isStreaming = reply.content == null,
                allowSelection = false,
            )
        }
        if (reply.phase == GroupLiveReplyPhase.WAITING) {
            MuseReplyWaiting(
                R.string.reply_waiting_response,
                modifier = Modifier.padding(MusePaddings.cardInner),
                turnKey = reply.turnStartedAt,
                announce = false,
            )
        }
        val reasoning = reply.reasoning
        val active = reasoning?.isThinkingActive == true
        val duration = rememberReplyElapsed(active, reasoning?.elapsedOriginMs, reasoning?.durationMs)
        val process = remember(reply.process, reasoning?.text, chatPrefs.showToolCallDetails, duration, active) {
            groupReplyProcess(
                data = reply.process?.data,
                reasoning = reasoning?.text,
                showOperations = chatPrefs.showToolCallDetails,
                reasoningDurationMs = duration,
                thinking = active,
                live = reply.process,
            )
        }
        if (process.entries.isNotEmpty()) {
            var locallyExpanded by rememberSaveable(reply.turnStartedAt, reply.speakerId) {
                mutableStateOf(chatPrefs.reasoningExpandedByDefault)
            }
            key(reply.speakerId, reply.turnStartedAt) {
                ConversationReplyProcess(
                    process = process,
                    combineThinkingAndOperations = chatPrefs.combineThinkingAndOperations,
                    expanded = isProcessExpanded ?: locallyExpanded,
                    onToggle = onToggleProcessExpanded ?: { locallyExpanded = !locallyExpanded },
                    translucentBackground = chatPrefs.translucentMoodBackground,
                    modifier = Modifier.fillMaxWidth().padding(bottom = MusePaddings.tightGap),
                )
            }
        }
        reply.content?.let { body ->
            val parts = io.zer0.muse.ui.chat.rememberAssistantReplyParts(
                chatPrefs.showAssistantReplyBubbles && reply.meetingAction == null, body, streaming = true,
            )
            if (parts.isNotEmpty()) {
                io.zer0.muse.ui.chat.AssistantReplyBubbles(
                    parts = parts,
                    reveal = null,
                    streaming = true,
                    bubbleless = bubbleless,
                    fullWidth = fullWidth,
                    shape = MuseBubbleStyles.assistantBubbleShape(chatPrefs.bubbleRadius.coerceIn(0, 28).toFloat()),
                    surface = colors.surface,
                    color = bodyColor,
                    chatPreferences = chatPrefs,
                    role = BubbleRole.GROUP_ASSISTANT,
                    customSurface = colors.customSurface.takeUnless { bubbleless },
                    border = colors.customOutline?.let { BorderStroke(MuseBorderWidth.hairline, it) },
                    padding = MusePaddings.cardInner,
                    style = bodyStyle,
                )
                return@let
            }
            AssistantMessageSurface(
                bubbleless = bubbleless,
                shape = MuseBubbleStyles.assistantBubbleShape(chatPrefs.bubbleRadius.coerceIn(0, 28).toFloat()),
                color = colors.surface,
                contentColor = bodyColor,
                border = colors.customOutline?.let { BorderStroke(MuseBorderWidth.hairline, it) },
                modifier = if (fullWidth) Modifier.fillMaxWidth() else Modifier,
            ) {
                CompositionLocalProvider(
                    LocalBubbleSurfaceColor provides colors.customSurface.takeUnless { bubbleless },
                ) {
                    MarkdownText(
                        text = body,
                        style = bodyStyle,
                        color = bodyColor,
                        modifier = if (bubbleless) Modifier.fillMaxWidth() else Modifier.padding(MusePaddings.cardInner),
                        isStreaming = true,
                        hideHeadingRule = true,
                        messageColors = chatMessageBodyColors(
                            preferences = chatPrefs,
                            role = if (reply.meetingAction == null) BubbleRole.GROUP_ASSISTANT else BubbleRole.SYSTEM,
                            bubbleSurface = colors.surface.takeUnless { bubbleless },
                        ),
                    )
                }
            }
        }
    }
}
