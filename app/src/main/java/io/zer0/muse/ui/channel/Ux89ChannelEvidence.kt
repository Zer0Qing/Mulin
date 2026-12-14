package io.zer0.muse.ui.channel

import io.zer0.muse.channel.ChannelConfig
import io.zer0.muse.channel.ChannelConnectionState
import io.zer0.muse.channel.ChannelInbox
import io.zer0.muse.channel.ChannelPlatform
import io.zer0.muse.channel.ChannelPolicy
import io.zer0.muse.channel.ChannelRuntimeStatus
import io.zer0.muse.channel.ChannelValidationResult
import io.zer0.muse.channel.matchesInboundRoute

internal enum class Ux89ChannelAccountCheck { VERIFIED, ACCESS_REJECTED, UNCONFIRMED }

private val accessRejection = Regex("^HTTP (401|403)(?::|$)")

internal fun ChannelValidationResult.ux89AccountCheck(): Ux89ChannelAccountCheck = when {
    ok -> Ux89ChannelAccountCheck.VERIFIED
    accessRejection.containsMatchIn(errorDetail) -> Ux89ChannelAccountCheck.ACCESS_REJECTED
    else -> Ux89ChannelAccountCheck.UNCONFIRMED
}

internal fun ChannelConfig.ux89CurrentRuntime(status: ChannelRuntimeStatus?): ChannelRuntimeStatus? = status?.takeIf {
    it.channelId == id && it.platform == platform && it.updatedAt >= replyRouteActivatedAt &&
        (it.state != ChannelConnectionState.CONNECTED || it.lastConnectedAt >= replyRouteActivatedAt)
}

internal fun ChannelConfig.ux89LatestInboundAt(inbox: Iterable<ChannelInbox.Inbound>, since: Long = 0L): Long? {
    val cutoff = maxOf(since, replyRouteActivatedAt)
    return inbox.asSequence()
        .filter { it.timestamp > 0L && it.timestamp >= cutoff && matchesInboundRoute(it) }
        .maxOfOrNull { it.timestamp }
}

internal enum class Ux89ChannelReplyScope { OFF, PRIVATE, MENTIONS, ALL_GROUP, GROUP_KEYWORDS, NOBODY }

internal fun ChannelPlatform.ux89NewReplyScope(): Ux89ChannelReplyScope = when (this) {
    ChannelPlatform.WECLAW -> Ux89ChannelReplyScope.PRIVATE
    ChannelPlatform.FEISHU, ChannelPlatform.QQ, ChannelPlatform.TELEGRAM, ChannelPlatform.DINGTALK ->
        Ux89ChannelReplyScope.MENTIONS
}

internal fun ChannelConfig.ux89ReplyScope(): Ux89ChannelReplyScope = when {
    !autoReply -> Ux89ChannelReplyScope.OFF
    policyMode !in setOf(ChannelPolicy.MODE_OPEN, ChannelPolicy.MODE_ALLOWLIST, ChannelPolicy.MODE_DENYLIST) ||
        (policyMode == ChannelPolicy.MODE_ALLOWLIST && policyTargets.isEmpty()) -> Ux89ChannelReplyScope.NOBODY
    platform == ChannelPlatform.WECLAW -> Ux89ChannelReplyScope.PRIVATE
    groupTriggerMode == ChannelConfig.GROUP_TRIGGER_MENTION -> Ux89ChannelReplyScope.MENTIONS
    groupTriggerMode == ChannelConfig.GROUP_TRIGGER_KEYWORD -> Ux89ChannelReplyScope.GROUP_KEYWORDS
    platform == ChannelPlatform.QQ -> Ux89ChannelReplyScope.MENTIONS
    else -> Ux89ChannelReplyScope.ALL_GROUP
}
