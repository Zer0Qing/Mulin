package io.zer0.muse.ui.groupchat

import androidx.compose.foundation.BorderStroke
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import io.zer0.muse.ui.common.chat.AssistantMessageSurface
import io.zer0.muse.ui.markdown.MarkdownText
import io.zer0.muse.ui.theme.MuseBubbleStyles
import io.zer0.muse.ui.theme.BubbleRole
import io.zer0.muse.ui.theme.LocalBubbleSurfaceColor
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.rememberBubbleColors
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import io.zer0.muse.R
import io.zer0.muse.data.ChatPreferences
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.schedule.GroupMeetingAction
import io.zer0.muse.schedule.GroupRoundPhase
import io.zer0.muse.transformer.InternalMarkupSanitizer
import io.zer0.muse.ui.common.chat.MuseMoodCard
import io.zer0.muse.ui.common.chat.MuseReplyWaiting
import io.zer0.muse.ui.common.chat.MuseThinkingPanel
import io.zer0.muse.ui.theme.ChatBodyTypography
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.assistantBubble

internal enum class GroupLiveReplyPhase { WAITING, REASONING, REPLYING }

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
) {
    val phase: GroupLiveReplyPhase
        get() = when {
            content != null -> GroupLiveReplyPhase.REPLYING
            reasoning != null -> GroupLiveReplyPhase.REASONING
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
    ) return null

    val messageType = when (meetingAction) {
        GroupMeetingAction.VOTE -> "vote"
        GroupMeetingAction.SUMMARY -> "summary"
        null -> "normal"
    }
    if (speakerId != null && turnStartedAt != null && currentMessages.asReversed().any { message ->
        message.chatId == chatId && message.timestamp >= turnStartedAt && message.senderType == "assistant" &&
            message.senderId == speakerId && message.messageType == messageType &&
            (message.whisperTargetId != null) == isWhispering
    }) return null

    val speakerActiveAt = activity?.takeIf {
        it.status == AgentActivityStatus.VIEWING || it.status == AgentActivityStatus.REPLYING
    }?.updatedAt ?: turnStartedAt
    val speakerReasoning = streamingReasoning?.takeIf {
        val startedAt = it.startedAtMs
        speakerId == null || startedAt == null || speakerActiveAt == null || startedAt >= speakerActiveAt
    }
    val rawContent = streamingContent.orEmpty()
    val visibleReasoning = speakerReasoning?.let { draft ->
        InternalMarkupSanitizer.stripForDisplay(draft.text).takeIf(String::isNotBlank)?.let { draft.copy(text = it) }
    }
    return GroupLiveReply(
        speakerId = speakerId,
        speaker = currentSpeaker,
        speakerName = currentSpeaker?.name?.takeIf(String::isNotBlank) ?: activity?.assistantName?.takeIf(String::isNotBlank),
        turnStartedAt = turnStartedAt,
        whisper = isWhispering,
        meetingAction = meetingAction,
        reasoning = visibleReasoning.takeIf { chatPreferences.showReasoning },
        content = InternalMarkupSanitizer.stripForDisplay(rawContent).takeIf(String::isNotBlank),
        mood = InternalMarkupSanitizer.extractMood(rawContent)
            ?: speakerReasoning?.text?.let(InternalMarkupSanitizer::extractMood),
    )
}

@Composable
internal fun GroupChatLiveReply(reply: GroupLiveReply, chatPrefs: ChatPreferences) {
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
        fallbackInitial = reply.speakerName?.firstOrNull()?.toString(),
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
                modifier = Modifier.padding(bottom = MusePaddings.tightGap),
                isStreaming = reply.content == null,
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
        reply.reasoning?.let { reasoning ->
            var expanded by remember(reply.turnStartedAt, reply.speakerId, reasoning.startedAtMs) {
                mutableStateOf(chatPrefs.reasoningExpandedByDefault)
            }
            MuseThinkingPanel(
                reasoning = reasoning.text,
                expanded = expanded,
                onToggle = { expanded = !expanded },
                isThinkingActive = reply.content == null && reasoning.isThinkingActive,
                reasoningStartedAtMs = reasoning.elapsedOriginMs,
                reasoningDurationMs = reasoning.durationMs,
                cacheKey = "group-live-${reply.speakerId}-${reasoning.startedAtMs}",
                modifier = Modifier.fillMaxWidth().padding(bottom = MusePaddings.tightGap),
            )
        }
        reply.content?.let { body ->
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
                    )
                }
            }
        }
    }
}
