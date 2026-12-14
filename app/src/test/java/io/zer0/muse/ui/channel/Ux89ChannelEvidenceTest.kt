package io.zer0.muse.ui.channel

import io.zer0.muse.channel.ChannelConfig
import io.zer0.muse.channel.ChannelConnectionState
import io.zer0.muse.channel.ChannelInbox
import io.zer0.muse.channel.ChannelPlatform
import io.zer0.muse.channel.ChannelPolicy
import io.zer0.muse.channel.ChannelRuntimeStatus
import io.zer0.muse.channel.ChannelValidationResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class Ux89ChannelEvidenceTest {
    private val binding = ChannelConfig(
        id = "local-channel",
        assistantId = "local-assistant",
        platform = ChannelPlatform.TELEGRAM,
        replyRouteId = "route-current",
        replyRouteActivatedAt = 200L,
        autoReply = true,
        groupTriggerMode = ChannelConfig.GROUP_TRIGGER_MENTION,
    )

    @Test
    fun verifiedAccountAndListeningAreIndependentOfInbound() {
        val online = status(ChannelConnectionState.CONNECTED)
        assertEquals(Ux89ChannelAccountCheck.VERIFIED, ChannelValidationResult(ok = true).ux89AccountCheck())
        assertEquals(online, binding.ux89CurrentRuntime(online))
        assertNull(binding.ux89LatestInboundAt(emptyList()))
    }

    @Test
    fun explicitAccessDenialIsDistinctFromUnconfirmedTransport() {
        for (status in listOf("HTTP 401", "HTTP 403: denied")) {
            assertEquals(
                Ux89ChannelAccountCheck.ACCESS_REJECTED,
                ChannelValidationResult(ok = false, errorDetail = status).ux89AccountCheck(),
            )
        }
        for (uncertain in listOf("", "timed out", "HTTP 429", "HTTP 503", "request 403 timed out", "HTTP 4030")) {
            assertEquals(
                Ux89ChannelAccountCheck.UNCONFIRMED,
                ChannelValidationResult(ok = false, errorDetail = uncertain).ux89AccountCheck(),
            )
        }
    }

    @Test
    fun explicitReceiverFailureAndRetryRemainDistinct() {
        for (state in listOf(ChannelConnectionState.AUTH_ERROR, ChannelConnectionState.ERROR, ChannelConnectionState.RECONNECTING)) {
            assertEquals(state, binding.ux89CurrentRuntime(status(state))?.state)
        }
        assertNull(binding.ux89CurrentRuntime(null))
    }

    @Test
    fun rebindingDoesNotReuseListenerEvidenceFromOldConfiguration() {
        val online = status(ChannelConnectionState.CONNECTED)
        assertNull(binding.ux89CurrentRuntime(online.copy(lastConnectedAt = 199L)))
        assertNull(binding.ux89CurrentRuntime(status(ChannelConnectionState.AUTH_ERROR).copy(updatedAt = 199L)))
        assertNull(binding.ux89CurrentRuntime(online.copy(channelId = "other-channel")))
        assertNull(binding.ux89CurrentRuntime(online.copy(platform = ChannelPlatform.FEISHU)))
        assertEquals(online, binding.ux89CurrentRuntime(online))
    }

    @Test
    fun onlyCurrentRouteAndPlatformCanProveAnInboundMessage() {
        val valid = inbound(220L)
        val unrelated = listOf(
            inbound(500L).copy(replyRouteId = "route-old"),
            inbound(600L).copy(sourceChannelId = "other-channel"),
            inbound(700L).copy(platform = ChannelPlatform.QQ.name),
            inbound(199L),
        )
        assertNull(binding.ux89LatestInboundAt(unrelated))
        assertEquals(230L, binding.ux89LatestInboundAt(unrelated + valid + inbound(230L)))
        assertNull(binding.ux89LatestInboundAt(listOf(valid), since = 221L))
        assertEquals(220L, binding.ux89LatestInboundAt(listOf(valid), since = 220L))
    }

    @Test
    fun newPlatformPlansMatchDefaultAutoReplyTargets() {
        ChannelPlatform.entries.forEach { platform ->
            assertEquals(
                if (platform == ChannelPlatform.WECLAW) Ux89ChannelReplyScope.PRIVATE else Ux89ChannelReplyScope.MENTIONS,
                platform.ux89NewReplyScope(),
            )
        }
    }

    @Test
    fun draftScopeReflectsDisabledRepliesContactRulesAndGroupMode() {
        val all = binding.copy(groupTriggerMode = ChannelConfig.GROUP_TRIGGER_ALL)
        assertEquals(Ux89ChannelReplyScope.MENTIONS, binding.ux89ReplyScope())
        assertEquals(Ux89ChannelReplyScope.ALL_GROUP, all.ux89ReplyScope())
        assertEquals(Ux89ChannelReplyScope.MENTIONS, all.copy(platform = ChannelPlatform.QQ).ux89ReplyScope())
        assertEquals(Ux89ChannelReplyScope.PRIVATE, all.copy(platform = ChannelPlatform.WECLAW).ux89ReplyScope())
        assertEquals(Ux89ChannelReplyScope.OFF, all.copy(autoReply = false).ux89ReplyScope())
        assertEquals(Ux89ChannelReplyScope.NOBODY, all.copy(policyMode = ChannelPolicy.MODE_ALLOWLIST).ux89ReplyScope())
        assertEquals(
            Ux89ChannelReplyScope.GROUP_KEYWORDS,
            binding.copy(groupTriggerMode = ChannelConfig.GROUP_TRIGGER_KEYWORD, triggerKeywords = listOf("team")).ux89ReplyScope(),
        )
    }

    private fun status(state: ChannelConnectionState) = ChannelRuntimeStatus(
        channelId = binding.id,
        platform = binding.platform,
        state = state,
        lastConnectedAt = 210L,
        updatedAt = 211L,
    )

    private fun inbound(timestamp: Long) = ChannelInbox.Inbound(
        platform = binding.platform.name,
        sourceChannelId = binding.id,
        replyRouteId = binding.replyRouteId,
        timestamp = timestamp,
    )
}
