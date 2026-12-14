package io.zer0.muse.ui.agentbot

import io.zer0.muse.channel.ChannelConfig
import io.zer0.muse.channel.ChannelInbox
import io.zer0.muse.channel.ChannelPolicy
import io.zer0.muse.data.agentbot.BotRoutineEntity
import io.zer0.muse.data.agentbot.RoutineEventMatch
import io.zer0.muse.data.agentbot.RoutineTriggerType
import io.zer0.muse.data.agentbot.matchRoutineEvent
import io.zer0.muse.notification.MuseNotificationListenerService
import io.zer0.muse.notification.NotificationRecord

internal fun latestRoutineEvent(
    routine: BotRoutineEntity,
    notifications: List<NotificationRecord>,
    inbound: List<ChannelInbox.Inbound>,
    channels: List<ChannelConfig>,
    now: Long,
): RoutineEventMatch? = when (routine.triggerType) {
    RoutineTriggerType.NOTIFICATION -> notifications.asSequence()
        .filter { it.isActive && !it.isOngoing && !it.isGroupSummary && !MuseNotificationListenerService.shouldHideBody(it.packageName) }
        .mapNotNull { notice ->
            val label = notice.appLabel.ifBlank { notice.packageName }
            val key = notice.sourceKey.ifBlank { "${notice.packageName}:${notice.timestamp}" }
            routine.matchRoutineEvent(
                key,
                RoutineTriggerType.NOTIFICATION,
                label,
                "${notice.packageName} ${notice.title} ${notice.text}",
                notice.timestamp,
                now,
            )
        }.maxByOrNull(RoutineEventMatch::occurredAt)
    RoutineTriggerType.CHANNEL -> {
        val owned = channels.filter { it.enabled && it.assistantId == routine.botId && it.assistantId.isNotBlank() }
            .associateBy(ChannelConfig::id)
        inbound.asSequence().mapNotNull { message ->
            val channel = owned[message.sourceChannelId] ?: return@mapNotNull null
            if (!ChannelPolicy.allows(channel, message.from)) return@mapNotNull null
            val label = channel.name.ifBlank { channel.platform.name }
            val key = message.sourceEventId.ifBlank { message.dispatchId }
            if (key.isBlank()) return@mapNotNull null
            routine.matchRoutineEvent(
                "${channel.id}:$key",
                RoutineTriggerType.CHANNEL,
                label,
                "${channel.platform.name} ${message.summary}",
                message.timestamp,
                now,
            )
        }.maxByOrNull(RoutineEventMatch::occurredAt)
    }
    else -> null
}
