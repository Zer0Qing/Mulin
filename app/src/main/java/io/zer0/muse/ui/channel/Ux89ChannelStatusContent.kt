package io.zer0.muse.ui.channel

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import io.zer0.muse.R
import io.zer0.muse.channel.ChannelConnectionState
import io.zer0.muse.channel.ChannelRuntimeStatus
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.theme.MuseAnimation
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.pill
import io.zer0.muse.ui.theme.statusColors

internal val Ux89ChannelAccountCheck.messageRes: Int
    get() = when (this) {
        Ux89ChannelAccountCheck.VERIFIED -> R.string.ux89_channel_account_verified
        Ux89ChannelAccountCheck.ACCESS_REJECTED -> R.string.ux89_channel_access_rejected
        Ux89ChannelAccountCheck.UNCONFIRMED -> R.string.ux89_channel_account_unconfirmed
    }

internal fun ux89ChannelListenerMessage(state: ChannelConnectionState?): Int = when (state) {
    ChannelConnectionState.CONNECTED -> R.string.ux89_channel_listening
    ChannelConnectionState.CONNECTING -> R.string.channel_status_connecting
    ChannelConnectionState.RECONNECTING -> R.string.channel_status_reconnecting
    ChannelConnectionState.AUTH_ERROR -> R.string.ux89_channel_listener_access_error
    ChannelConnectionState.ERROR -> R.string.ux89_channel_listener_error
    ChannelConnectionState.STOPPED -> R.string.ux89_channel_listener_stopped
    ChannelConnectionState.IDLE, null -> R.string.ux89_channel_listener_unconfirmed
}

@Composable
internal fun Ux89ChannelListenerStatus(enabled: Boolean, disconnected: Boolean, status: ChannelRuntimeStatus?) {
    val state = status?.state
    val colors = MaterialTheme.statusColors
    val message = when {
        disconnected -> R.string.channel_account_disconnected
        !enabled -> R.string.channel_status_stopped
        else -> ux89ChannelListenerMessage(state)
    }
    val (container, foreground, icon) = when (message) {
        R.string.ux89_channel_listening -> Triple(colors.successContainer, colors.success, MuseIcons.circleCheck)
        R.string.ux89_channel_listener_access_error, R.string.ux89_channel_listener_error ->
            Triple(colors.errorContainer, colors.error, MuseIcons.alertCircle)
        R.string.channel_status_connecting -> Triple(colors.infoContainer, colors.info, MuseIcons.clock)
        R.string.channel_status_reconnecting -> Triple(colors.warningContainer, colors.warning, MuseIcons.clock)
        else -> Triple(colors.neutralContainer, colors.neutral, MuseIcons.circle)
    }
    val hasOutcome = message == R.string.ux89_channel_listening ||
        message == R.string.ux89_channel_listener_access_error || message == R.string.ux89_channel_listener_error
    val scale = rememberChannelStatusScale(hasOutcome)

    Surface(shape = MuseShapes.pill, color = container) {
        Row(
            modifier = Modifier.padding(MusePaddings.chipInnerLoose),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = foreground,
                modifier = Modifier.size(MuseIconSizes.iconTiny).graphicsLayer {
                    scaleX = scale.value
                    scaleY = scaleX
                },
            )
            Text(
                text = stringResource(message),
                style = MaterialTheme.typography.labelSmall,
                color = foreground,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
    }
}

@Composable
internal fun rememberChannelStatusScale(hasOutcome: Boolean): State<Float> {
    val target = if (hasOutcome) 1f else 0.78f
    if (MuseMotion.isReducedMotion()) return rememberUpdatedState(target)
    return animateFloatAsState(
        target,
        MuseMotion.tween(MuseAnimation.FAST_MS),
        label = "channel-status-icon",
    )
}

@Composable
internal fun Ux89ChannelInboundStatus(latestInboundAt: Long?) {
    val resources = LocalResources.current
    Text(
        text = if (latestInboundAt == null) {
            stringResource(R.string.ux89_channel_no_inbound)
        } else {
            stringResource(R.string.channel_hub_hero_sub_active, formatChannelRelativeTime(latestInboundAt, resources))
        },
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
internal fun Ux89ChannelReplyPlan(assistantName: String, scope: Ux89ChannelReplyScope, scopeNoteRes: Int? = null) {
    val scopeRes = when (scope) {
        Ux89ChannelReplyScope.OFF -> R.string.channel_auto_reply_off
        Ux89ChannelReplyScope.PRIVATE -> R.string.ux89_channel_reply_private
        Ux89ChannelReplyScope.MENTIONS -> R.string.ux89_channel_reply_mentions
        Ux89ChannelReplyScope.ALL_GROUP -> R.string.ux89_channel_reply_all_group
        Ux89ChannelReplyScope.GROUP_KEYWORDS -> R.string.ux89_channel_reply_group_keywords
        Ux89ChannelReplyScope.NOBODY -> R.string.ux89_channel_reply_nobody
    }
    Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
        Text(
            text = stringResource(R.string.ux89_channel_reply_assistant, assistantName),
            style = MaterialTheme.typography.titleSmall,
        )
        Text(
            text = stringResource(scopeRes),
            style = MaterialTheme.typography.bodySmall,
        )
        if (scope != Ux89ChannelReplyScope.OFF && scope != Ux89ChannelReplyScope.NOBODY) {
            if (scopeNoteRes != null) {
                Text(
                    text = stringResource(scopeNoteRes),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                text = stringResource(R.string.ux89_channel_reply_usage),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
