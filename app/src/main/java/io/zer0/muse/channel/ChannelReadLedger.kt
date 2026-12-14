package io.zer0.muse.channel

import kotlinx.serialization.Serializable
import java.util.UUID

@Serializable
data class ChannelReadLedger(
    val generation: String = "",
    val received: Long = 0,
    val readThrough: Long = 0,
    val readAt: Long = 0,
) {
    val unreadCount: Long get() = received - readThrough

    internal fun receive(count: Int): ChannelReadLedger = copy(
        generation = generation.ifBlank { UUID.randomUUID().toString() },
        received = received + count,
    )

    internal fun acknowledge(position: ChannelReadPosition, now: Long): ChannelReadLedger {
        if (position.generation != generation || position.received <= readThrough || position.received > received) return this
        return copy(readThrough = position.received, readAt = now)
    }

    internal fun unreadPosition(): ChannelReadPosition? =
        if (unreadCount > 0) ChannelReadPosition(generation, received) else null
}

internal data class ChannelReadPosition(val generation: String, val received: Long)
